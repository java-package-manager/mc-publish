package dev.jpm.mcpublish;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://hangar.papermc.io">Hangar</a>, PaperMC's plugin repository: trades the API key for a JWT
 * ({@code POST /authenticate}) and uploads a version ({@code POST /projects/<project>/upload}).
 */
final class Hangar extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS = Set.of("project", "channel", "platforms", "platform", "gameVersions", "dependencies");

    private static final List<String> PLATFORMS = List.of("paper", "waterfall", "velocity");

    private final String project;
    private final Map<String, List<String>> platforms = new LinkedHashMap<>();

    Hangar(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        project = config.required("project", "\"MyPlugin\" (the project's slug)");
        Map<String, Object> given = config.object("platforms");
        if (given != null) {
            if (config.settings().containsKey("platform") || config.settings().containsKey("gameVersions"))
                throw config.error("give \"platforms\", or \"platform\" with \"gameVersions\", not both");
            for (String p : given.keySet()) {
                Config.StoreConfig one = new Config.StoreConfig(config.file(), config.name(), given);
                platforms.put(platform(p), one.strings(p));
            }
        } else {
            List<String> versions = config.strings("gameVersions");
            platforms.put(platform(config.string("platform", "paper")), versions);
        }
        if (platforms.isEmpty()) throw config.error("\"platforms\" is empty");
        for (Map.Entry<String, List<String>> e : platforms.entrySet()) {
            if (e.getValue().isEmpty())
                throw config.error("the versions of " + e.getKey().toLowerCase(Locale.ROOT) + " are required, such as "
                        + "\"platforms\": { \"paper\": [\"1.21-1.21.4\"] } or \"gameVersions\": [\"1.21.4\"]");
        }
        dependencies();
    }

    private String platform(String name) {
        String p = name.toLowerCase(Locale.ROOT);
        if (!PLATFORMS.contains(p))
            throw config.error("unknown Hangar platform \"" + name + "\"; it is one of " + String.join(", ", PLATFORMS));
        return p.toUpperCase(Locale.ROOT);
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("HANGAR_KEY", "HANGAR_API_KEY", "HANGAR_TOKEN");
    }

    @Override
    public String describe() {
        return "Hangar project " + project;
    }

    private List<Map<String, Object>> dependencies() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : config.objects("dependencies")) {
            if (!(d.get("name") instanceof String name))
                throw config.error("each of \"dependencies\" needs a \"name\" (the Hangar project, or any name with \"externalUrl\")");
            Map<String, Object> dep = new LinkedHashMap<>();
            dep.put("name", name);
            dep.put("required", !Boolean.FALSE.equals(d.get("required")));
            if (d.get("externalUrl") instanceof String url) dep.put("externalUrl", url);
            out.add(dep);
        }
        return out;
    }

    private Map<String, Object> upload(Release release, boolean resolve) {
        Map<String, Object> pluginDependencies = new LinkedHashMap<>();
        Map<String, Object> platformDependencies = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : platforms.entrySet()) {
            pluginDependencies.put(e.getKey(), dependencies());
            List<String> versions = new ArrayList<>();
            for (String v : e.getValue()) {
                String range = v.strip().replace("..", "-");
                if (resolve && range.toLowerCase(Locale.ROOT).contains("latest") && e.getKey().equals("PAPER"))
                    range = range.replaceAll("(?i)latest", context.versions().latest());
                versions.add(range);
            }
            platformDependencies.put(e.getKey(), versions);
        }
        String description = changelog(release);
        Map<String, Object> upload = new LinkedHashMap<>();
        upload.put("version", release.version());
        upload.put("pluginDependencies", pluginDependencies);
        upload.put("platformDependencies", platformDependencies);
        upload.put("description", description.isBlank() ? title(release) : description);
        upload.put("files", List.of(Map.of("platforms", List.copyOf(platforms.keySet()))));
        upload.put("channel", config.string("channel", "Release"));
        return upload;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        return upload(release, false);
    }

    @Override
    public String publish(Release release) {
        String key = token();
        String api = api("https://hangar.papermc.io/api/v1");
        Map<String, Object> upload = upload(release, true);
        Map<String, Object> session = context.http().send(Http.request(api + "/authenticate?apiKey="
                        + URLEncoder.encode(key, StandardCharsets.UTF_8)).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build())
                .expect("Hangar refused the API key").json();
        if (!(session.get("token") instanceof String jwt))
            throw new McPublishException("Hangar sent no token for the API key");
        Http.Multipart form = new Http.Multipart().json("versionUpload", upload).file("files", release.file());
        Map<String, Object> result = context.http().send(Http.request(api + "/projects/" + project + "/upload")
                        .header("Authorization", "Bearer " + jwt).header("Content-Type", form.contentType()).POST(form.body()).build())
                .expect("Hangar refused the version").json();
        if (result.get("url") instanceof String url) return url;
        return "https://hangar.papermc.io/" + project + "/versions/" + release.version();
    }
}
