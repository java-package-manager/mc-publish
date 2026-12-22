package dev.jpm.mcpublish;

import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://hangar.papermc.io">Hangar</a>, PaperMC's plugin repository, as hangar-publish-plugin uses it: trades
 * the API key for a JWT ({@code POST /authenticate}), uploads a version with a file (or a download URL) for each
 * platform ({@code POST /projects/<project>/upload}), and syncs project pages ({@code PATCH /pages/edit/<project>}).
 */
final class Hangar extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS =
            Set.of("project", "channel", "platforms", "platform", "gameVersions", "dependencies", "page", "pages");

    /**
     * The keys of a platform's object.
     */
    static final Set<String> PLATFORM_KEYS = Set.of("versions", "file", "module", "url", "dependencies");

    private static final List<String> PLATFORMS = List.of("paper", "waterfall", "velocity");

    /**
     * A platform, with where its jar comes from: one of file, module and url, or none for the module's own jar.
     * {@code config} is its object, or null when it is given as its versions alone.
     */
    private record Platform(
            String name,
            List<String> versions,
            String file,
            String module,
            String url,
            List<Map<String, Object>> dependencies,
            Config.StoreConfig config) {}

    private final String project;
    private final Map<String, List<String>> hangarVersions = new LinkedHashMap<>();
    private final List<Platform> platforms = new ArrayList<>();

    Hangar(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        project = config.required("project", "\"MyPlugin\" (the project's slug)");
        config.string("channel", null);
        Map<String, Object> given = config.object("platforms");
        if (given != null) {
            if (config.settings().containsKey("platform") || config.settings().containsKey("gameVersions"))
                config.fail(config.error(
                        "platforms", "give \"platforms\", or \"platform\" with \"gameVersions\", not both"));
            if (given.isEmpty()) config.fail(config.error("platforms", "\"platforms\" is empty"));
            for (Map.Entry<String, Object> e : given.entrySet()) {
                Platform p = platform(e.getKey(), e.getValue());
                if (p != null) platforms.add(p);
            }
        } else if (config.settings().containsKey("platform") || config.settings().containsKey("gameVersions")) {
            String name = platformName(config, "platform", config.string("platform", "paper"));
            List<String> versions = config.gameVersions("gameVersions");
            if (name != null) platforms.add(new Platform(name, versions, null, null, null, List.of(), null));
        }
        dependencies(config, config.objects("dependencies"));
        config.template("page", null);
        Map<String, Object> pages = config.object("pages");
        if (pages != null) {
            for (Map.Entry<String, Object> e : pages.entrySet()) {
                if (e.getValue() instanceof String path) config.placeholders("pages", path);
                else
                    config.fail(config.error(
                            "pages",
                            "each of \"pages\" is a page's path with its Markdown file, such as \"Commands\": "
                                    + "\"docs/commands.md\""));
            }
        }
    }

    private Platform platform(String name, Object value) {
        Config.StoreConfig platforms = config.nested(
                config.name(),
                Config.StoreConfig.cast(config.settings().get("platforms") instanceof Map<?, ?> m ? m : Map.of()),
                "platforms");
        String p = platformName(platforms, name, name);
        if (!(value instanceof Map<?, ?> map)) {
            List<String> versions = platforms.gameVersions(name);
            return p == null ? null : new Platform(p, versions, null, null, null, List.of(), null);
        }
        Config.StoreConfig o = config.nested(
                config.name() + "\", platform \"" + name, Config.StoreConfig.cast(map), "platforms", name);
        for (String key : o.settings().keySet()) {
            if (!PLATFORM_KEYS.contains(key))
                o.fail(o.error(
                        key,
                        "unknown key \"" + key
                                + "\"; a platform takes "
                                + String.join(", ", PLATFORM_KEYS.stream().sorted().toList())));
        }
        String file = o.template("file", null), module = o.string("module", null), url = o.template("url", null);
        int sources = (file == null ? 0 : 1) + (module == null ? 0 : 1) + (url == null ? 0 : 1);
        if (sources > 1) o.fail(o.error("give one of \"file\", \"module\" and \"url\""));
        List<Map<String, Object>> deps = o.objects("dependencies");
        dependencies(o, deps);
        List<String> versions = o.gameVersions("versions");
        return p == null ? null : new Platform(p, versions, file, module, url, deps, o);
    }

    private static String platformName(Config.StoreConfig in, String key, String name) {
        String p = name.toLowerCase(Locale.ROOT);
        if (!PLATFORMS.contains(p)) {
            in.fail(in.error(
                    key, "unknown Hangar platform \"" + name + "\"; it is one of " + String.join(", ", PLATFORMS)));
            return null;
        }
        return p.toUpperCase(Locale.ROOT);
    }

    @Override
    public void check(Release release) {
        each(
                () -> platforms(release),
                () -> {
                    for (Platform p : platforms) {
                        if (p.module() == null) continue;
                        try {
                            release.jars().apply(p.module());
                        } catch (McPublishException e) {
                            p.config().fail(p.config()
                                    .error("module", "no module named \"" + p.module() + "\" in the project"));
                        }
                    }
                },
                () -> {
                    checkPage(release, "page", config.string("page", null));
                    Map<String, Object> pages = config.object("pages");
                    if (pages != null)
                        for (Object path : pages.values())
                            if (path instanceof String s) checkPage(release, "pages", s);
                });
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("HANGAR_KEY", "HANGAR_API_KEY", "HANGAR_TOKEN");
    }

    @Override
    public String describe() {
        return "Hangar project " + project;
    }

    private static List<Map<String, Object>> dependencies(Config.StoreConfig in, List<Map<String, Object>> given) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : given) {
            if (!(d.get("name") instanceof String name)) {
                in.fail(in.error(
                        "dependencies",
                        "each of \"dependencies\" needs a \"name\" (the Hangar project, or any name with "
                                + "\"externalUrl\")"));
                continue;
            }
            Map<String, Object> dep = new LinkedHashMap<>();
            dep.put("name", name);
            dep.put("required", !Boolean.FALSE.equals(d.get("required")));
            if (d.get("externalUrl") instanceof String url) dep.put("externalUrl", url);
            out.add(dep);
        }
        return out;
    }

    /**
     * The platforms configured, else those found in the module; each with its versions, also when they were found.
     */
    private List<Platform> platforms(Release release) {
        Map<String, String> found = release.detected().platforms();
        List<Platform> out = new ArrayList<>();
        if (platforms.isEmpty()) {
            for (Map.Entry<String, String> e : found.entrySet())
                out.add(new Platform(
                        e.getKey().toUpperCase(Locale.ROOT),
                        e.getValue() == null ? List.of() : List.of(e.getValue()),
                        null,
                        null,
                        null,
                        List.of(),
                        null));
            if (out.isEmpty())
                throw config.error(
                        "platforms",
                        "\"platforms\" is required, such as \"platforms\": { \"paper\": [\"1.21-1.21.4\"] }; no "
                                + "platform"
                                + " API (paper-api, velocity-api, …) or descriptor (plugin.yml, …) was found in the "
                                + "module");
        } else {
            for (Platform p : platforms) {
                String version = found.get(p.name().toLowerCase(Locale.ROOT));
                out.add(
                        p.versions().isEmpty() && version != null
                                ? new Platform(
                                        p.name(),
                                        List.of(version),
                                        p.file(),
                                        p.module(),
                                        p.url(),
                                        p.dependencies(),
                                        p.config())
                                : p);
            }
        }
        for (Platform p : out) {
            if (p.versions().isEmpty())
                throw config.error(
                        "platforms",
                        "the versions of " + p.name().toLowerCase(Locale.ROOT) + " are required, such as "
                                + "\"platforms\": { \"" + p.name().toLowerCase(Locale.ROOT)
                                + "\": [\"1.21-1.21.4\"] }; none were found in the module");
        }
        return out;
    }

    /**
     * A platform's versions as Hangar lists them, newest first: Hangar takes no other version, and a Minecraft release
     * is only listed some time after Mojang's manifest has it.
     */
    @SuppressWarnings("unchecked")
    private List<String> hangarVersions(String platform) {
        List<String> known = hangarVersions.get(platform);
        if (known != null) return known;
        Object list = context.http()
                .send(
                        Http.request(api("https://hangar.papermc.io/api/v1") + "/platforms/" + platform + "/versions")
                                .GET()
                                .build())
                .expect("Hangar: the versions of " + platform)
                .jsonValue();
        List<String> out = new ArrayList<>();
        for (Object o : (List<Object>) list) {
            Map<String, Object> v = (Map<String, Object>) o;
            List<Object> sub = (List<Object>) v.getOrDefault("subVersions", List.of());
            if (sub.isEmpty()) out.add(String.valueOf(v.get("version")));
            else
                for (Object x : sub) out.add(String.valueOf(x));
        }
        hangarVersions.put(platform, out);
        return out;
    }

    private String latest(String platform) {
        List<String> versions = hangarVersions(platform);
        if (versions.isEmpty()) throw config.error("Hangar lists no versions of " + platform.toLowerCase(Locale.ROOT));
        return versions.getFirst();
    }

    /**
     * Why Hangar refused the version, with Hangar's message keys turned into what to change.
     */
    @SuppressWarnings("unchecked")
    private McPublishException refused(Http.Response r, Release release, Map<String, Object> upload) {
        Map<String, Object> body = r.json();
        String message = String.valueOf(body.getOrDefault("message", ""));
        List<Object> args = body.get("messageArgs") instanceof List<?> l ? (List<Object>) l : List.of();
        String arg = args.isEmpty() ? "" : String.valueOf(args.getFirst());
        String hint = switch (message) {
            case "version.new.error.duplicateNameAndPlatform" -> project + " already has a version "
                    + release.version();
            case "version.new.error.invalidPluginDependencyNamespace" -> "the dependency \"" + arg
                    + "\" is not a project on Hangar;"
                    + " give it the \"externalUrl\" where it is downloaded instead";
            default -> message.startsWith("Invalid version: ")
                    ? invalidVersion(
                            message.substring("Invalid version: ".length()),
                            (Map<String, Object>) upload.get("platformDependencies"))
                    : null;
        };
        if (hint == null) r.expect("Hangar refused the version");
        return new McPublishException("Hangar refused the version: " + hint);
    }

    private String invalidVersion(String version, Map<String, Object> platformDependencies) {
        for (String platform : platformDependencies.keySet()) {
            List<String> known;
            try {
                known = hangarVersions(platform);
            } catch (McPublishException e) {
                continue;
            }
            if (known.contains(version)
                    || !((List<?>) platformDependencies.get(platform)).toString().contains(version))
                continue;
            return "Hangar has no " + platform.toLowerCase(Locale.ROOT) + " version " + version
                    + "; it has " + String.join(", ", known.subList(0, Math.min(12, known.size())))
                    + (known.size() > 12 ? ", …" : "");
        }
        return "Hangar has no platform version " + version;
    }

    /**
     * The file a platform uploads, or null for a download URL.
     */
    private Path file(Platform p, Release release) {
        if (p.url() != null) return null;
        if (p.module() != null) return release.jars().apply(p.module());
        if (p.file() != null) return release.path(p.file());
        return release.file();
    }

    /**
     * The version upload; the files that go with it are added to {@code files}, in the order of its "files".
     */
    private Map<String, Object> upload(Release release, String jwt, List<Path> files) {
        List<Map<String, Object>> shared = dependencies(config, config.objects("dependencies"));
        Map<String, Object> pluginDependencies = new LinkedHashMap<>();
        Map<String, Object> platformDependencies = new LinkedHashMap<>();
        Map<Path, List<String>> byFile = new LinkedHashMap<>();
        List<Map<String, Object>> fileData = new ArrayList<>();
        for (Platform p : platforms(release)) {
            List<Map<String, Object>> deps = new ArrayList<>(shared);
            deps.addAll(dependencies(config, p.dependencies()));
            pluginDependencies.put(p.name(), deps);
            List<String> versions = new ArrayList<>();
            for (String v : p.versions()) {
                String range = v.strip().replace("..", "-");
                if (jwt != null && range.toLowerCase(Locale.ROOT).contains("latest"))
                    range = range.replaceAll("(?i)latest", latest(p.name()));
                versions.add(range);
            }
            platformDependencies.put(p.name(), versions);
            Path file = file(p, release);
            if (file == null) {
                Map<String, Object> external = new LinkedHashMap<>();
                external.put("platforms", List.of(p.name()));
                external.put("externalUrl", release.expand(p.url()));
                fileData.add(external);
            } else {
                byFile.computeIfAbsent(file, f -> new ArrayList<>()).add(p.name());
            }
        }
        for (Map.Entry<Path, List<String>> e : byFile.entrySet()) {
            files.add(e.getKey());
            fileData.add(new LinkedHashMap<>(Map.of("platforms", e.getValue())));
        }
        String description = changelog(release);
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("version", release.version());
        upload.put("pluginDependencies", pluginDependencies);
        upload.put("platformDependencies", platformDependencies);
        upload.put("description", description.isBlank() ? title(release) : description);
        upload.put("files", fileData);
        String channel = config.string("channel", null);
        if (channel == null)
            channel = jwt != null
                    ? channel(release, jwt)
                    : release.channel().equals("release")
                    ? "(looked up: Release, or the first channel that is not unstable)"
                    : "(looked up: an unstable channel, preferably one named like the version's pre-release)";
        upload.put("channel", channel);
        return upload;
    }

    /**
     * The channel for a release without "channel", from the project's channels: for a release, Release unless it is
     * unstable, else the first stable channel; for a pre-release, an unstable channel, preferring one whose name has
     * the pre-release's kind (Beta for 1.0.0-beta.1). Hangar lists channels only in its internal API, and those of a
     * project that is new or private only with the JWT.
     */
    @SuppressWarnings("unchecked")
    String channel(Release release, String jwt) {
        String api = api("https://hangar.papermc.io/api/v1");
        String base = api.endsWith("/api/v1") ? api.substring(0, api.length() - "/v1".length()) : api;
        Http.Response r = context.http()
                .send(Http.request(base + "/internal/channels/" + project).header("Authorization", jwt).GET().build());
        boolean unstable = !release.channel().equals("release");
        if (!r.ok()) {
            if (!unstable) return "Release";
            throw config.error("cannot look up the channels of " + project + " (HTTP " + r.status()
                    + ") to find an unstable one for " + release.version() + "; set \"channel\"");
        }
        List<String> stable = new ArrayList<>(), flagged = new ArrayList<>();
        for (Object o : (List<Object>) r.jsonValue()) {
            Map<String, Object> c = (Map<String, Object>) o;
            List<Object> flags = (List<Object>) c.getOrDefault("flags", List.of());
            (flags.contains("UNSTABLE") ? flagged : stable).add(String.valueOf(c.get("name")));
        }
        if (!unstable) {
            if (stable.contains("Release")) return "Release";
            if (stable.isEmpty())
                throw config.error(project + " has no channel that is not unstable for " + release.version()
                        + "; set \"channel\"");
            return stable.getFirst();
        }
        if (flagged.isEmpty())
            throw config.error(project + " has no unstable channel for the pre-release " + release.version()
                    + "; create one on Hangar (with \"Unstable\" checked), or set \"channel\"");
        String version = release.version().toLowerCase(Locale.ROOT);
        for (String kind : List.of("snapshot", "alpha", "beta", "rc", "pre", "dev")) {
            if (!version.contains(kind)) continue;
            for (String name : flagged)
                if (name.toLowerCase(Locale.ROOT).contains(kind)) return name;
        }
        return flagged.getFirst();
    }

    @Override
    public Map<String, Object> preview(Release release) {
        List<Path> files = new ArrayList<>();
        Map<String, Object> upload = upload(release, null, files);
        upload.put("uploads", files.stream().map(f -> f.getFileName().toString()).toList());
        Map<String, Object> pages = new LinkedHashMap<>();
        for (Map.Entry<String, String> p : pages(release).entrySet())
            pages.put(p.getKey().isEmpty() ? "(main page)" : p.getKey(), p.getValue().length() + " characters");
        if (!pages.isEmpty()) upload.put("pages", pages);
        return upload;
    }

    private String jwt(String api) {
        Map<String, Object> session = context.http()
                .send(
                        Http.request(api + "/authenticate?apiKey=" + URLEncoder.encode(token(), StandardCharsets.UTF_8))
                                .POST(HttpRequest.BodyPublishers.noBody())
                                .build())
                .expect("Hangar refused the API key")
                .json();
        if (!(session.get("token") instanceof String jwt))
            throw new McPublishException("Hangar sent no token for the API key");
        return jwt;
    }

    @Override
    public String publish(Release release) {
        String api = api("https://hangar.papermc.io/api/v1");
        List<Path> files = new ArrayList<>();
        upload(release, null, files);
        for (Path f : files) {
            if (!Files.isRegularFile(f)) throw config.error(f + " does not exist");
        }
        Map<String, String> pages = pages(release);
        String jwt = jwt(api);
        files.clear();
        Map<String, Object> upload = upload(release, jwt, files);
        Http.Multipart form = new Http.Multipart().json("versionUpload", upload);
        for (Path f : files) form.file("files", f);
        Http.Response sent = context.http().send(Http.request(api + "/projects/" + project + "/upload")
                .header("Authorization", jwt)
                .header("Content-Type", form.contentType())
                .POST(form.body())
                .build());
        if (!sent.ok()) throw refused(sent, release, upload);
        Map<String, Object> result = sent.json();
        String url = result.get("url") instanceof String u
                ? u
                : "https://hangar.papermc.io/" + project + "/versions/" + release.version();
        if (pages.isEmpty()) return url;
        try {
            syncPages(api, jwt, pages);
        } catch (McPublishException e) {
            throw new McPublishException(
                    "the version is published (" + url + "), but syncing the pages failed: " + e.getMessage());
        }
        return url + " (and synced " + pages.size() + " page" + (pages.size() == 1 ? "" : "s") + ")";
    }

    /**
     * The pages to sync, by path ({@code ""} for the main page), with their text.
     */
    private Map<String, String> pages(Release release) {
        Map<String, String> out = new LinkedHashMap<>();
        String main = config.string("page", null);
        if (main != null) out.put("", Pages.read(release.path(main), "hangar"));
        Map<String, Object> pages = config.object("pages");
        if (pages != null)
            for (Map.Entry<String, Object> e : pages.entrySet())
                out.put(e.getKey(), Pages.read(release.path((String) e.getValue()), "hangar"));
        return out;
    }

    @Override
    public boolean syncsPages() {
        return config.string("page", null) != null || config.object("pages") != null;
    }

    @Override
    public String syncPages(Release release) {
        String api = api("https://hangar.papermc.io/api/v1");
        Map<String, String> pages = pages(release);
        syncPages(api, jwt(api), pages);
        return "synced " + pages.size() + " page" + (pages.size() == 1 ? "" : "s") + " of " + describe();
    }

    private void syncPages(String api, String jwt, Map<String, String> pages) {
        for (Map.Entry<String, String> p : pages.entrySet()) {
            context.http()
                    .send(Http.request(api + "/pages/edit/" + project)
                            .header("Authorization", jwt)
                            .header("Content-Type", "application/json")
                            .method("PATCH", Http.json(Map.of("path", p.getKey(), "content", p.getValue())))
                            .build())
                    .expect("Hangar refused the page "
                            + (p.getKey().isEmpty() ? "(main page)" : "\"" + p.getKey() + "\"")
                            + " (it must exist, and the key needs the edit_page permission)");
        }
    }
}
