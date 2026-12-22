package dev.jpm.mcpublish;

import java.io.FileNotFoundException;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * GitHub releases: attaches the jar to the release of a tag, and creates that release (with the changelog as its
 * notes) when there is none yet.
 */
final class GitHub extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS = Set.of("repository", "tag", "draft", "prerelease", "additionalFiles");

    private static final String REPOSITORY = "[\\w.-]+/[\\w.-]+";

    GitHub(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        String repo = config.string("repository", null);
        if (repo != null && !repo.matches(REPOSITORY))
            config.fail(config.error(
                    "repository",
                    "\"repository\" must be owner/name, such as \"repository\": \"me/my-plugin\", not \"" + repo
                            + "\""));
        config.template("tag", null);
        config.bool("draft", false);
        config.bool("prerelease", false);
        config.templates("additionalFiles");
    }

    private String repository() {
        String repo = config.string("repository", env("GITHUB_REPOSITORY"));
        if (repo == null || !repo.matches(REPOSITORY))
            throw config.error(
                    "repository",
                    "\"repository\" is required outside GitHub Actions, such as \"repository\": \"me/my-plugin\"");
        return repo;
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("GITHUB_TOKEN", "GH_TOKEN");
    }

    @Override
    public String describe() {
        String repo = config.string("repository", env("GITHUB_REPOSITORY"));
        return "GitHub releases of " + (repo == null ? "the repository" : repo);
    }

    private Map<String, Object> release(Release release) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tag_name", release.expand(config.string("tag", release.tag())));
        String sha = env("GITHUB_SHA");
        if (sha != null && !sha.isBlank()) body.put("target_commitish", sha);
        body.put("name", title(release));
        body.put("body", changelog(release));
        body.put("draft", config.bool("draft", false));
        body.put("prerelease", config.bool("prerelease", !release.channel().equals("release")));
        return body;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("repository", config.string("repository", env("GITHUB_REPOSITORY")));
        p.putAll(release(release));
        List<String> assets = new ArrayList<>(List.of(release.file().getFileName().toString()));
        for (Path f : files(release, "additionalFiles")) assets.add(f.getFileName().toString());
        p.put("assets", assets);
        return p;
    }

    @Override
    public String publish(Release release) {
        String token = token();
        String repo = repository();
        List<Path> assets = new ArrayList<>(List.of(release.file()));
        assets.addAll(files(release, "additionalFiles"));
        String api = api("https://api.github.com") + "/repos/" + repo + "/releases";
        Map<String, Object> wanted = release(release);
        String tag = (String) wanted.get("tag_name");
        Http.Response found = context.http()
                .send(github(api + "/tags/" + URLEncoder.encode(tag, StandardCharsets.UTF_8), token).GET().build());
        Map<String, Object> existing;
        if (found.status() == 404) {
            existing = context.http()
                    .send(github(api, token).header("Content-Type", "application/json").POST(Http.json(wanted)).build())
                    .expect("GitHub refused to create the release " + tag)
                    .json();
        } else {
            existing = found.expect("GitHub: the release " + tag).json();
        }
        if (!(existing.get("upload_url") instanceof String uploadTemplate))
            throw new McPublishException("GitHub sent no upload URL for the release " + tag);
        for (Path asset : assets) {
            String name = asset.getFileName().toString();
            String upload = uploadTemplate.replaceAll("\\{.*}$", "")
                    + "?name=" + URLEncoder.encode(name, StandardCharsets.UTF_8);
            Http.Response r = context.http().send(github(upload, token)
                    .header("Content-Type", "application/java-archive")
                    .POST(fileBody(asset))
                    .build());
            if (r.status() == 422)
                throw new McPublishException("the release " + tag + " already has an asset named " + name);
            r.expect("GitHub refused the asset " + name);
        }
        return existing.get("html_url") instanceof String url
                ? url
                : "https://github.com/" + repo + "/releases/tag/" + tag;
    }

    private static HttpRequest.Builder github(String url, String token) {
        return Http.request(url)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
    }

    private static HttpRequest.BodyPublisher fileBody(Path file) {
        try {
            return HttpRequest.BodyPublishers.ofFile(file);
        } catch (FileNotFoundException e) {
            throw new McPublishException(file + " does not exist");
        }
    }
}
