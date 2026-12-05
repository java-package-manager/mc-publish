package dev.jpm.mcpublish;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://modrinth.com">Modrinth</a>: creates a version of a project with the jar as its primary file
 * ({@code POST /v2/version}).
 */
final class Modrinth extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS = Set.of("project", "loaders", "gameVersions", "versionType", "featured", "dependencies", "status");

    private final String project;
    private final List<String> loaders;
    private final List<String> gameVersions;

    Modrinth(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        project = config.required("project", "\"my-plugin\" (the project's slug or ID)");
        loaders = config.strings("loaders");
        if (loaders.isEmpty())
            throw config.error("\"loaders\" is required, such as \"loaders\": [\"paper\", \"folia\"]");
        gameVersions = config.strings("gameVersions");
        if (gameVersions.isEmpty())
            throw config.error("\"gameVersions\" is required, such as \"gameVersions\": [\"1.21.4\"] or [\"1.20.6..latest\"]");
        config.oneOf("versionType", "release", "release", "beta", "alpha");
        config.oneOf("status", "listed", "listed", "archived", "draft", "unlisted", "scheduled", "unknown");
        dependencies();
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("MODRINTH_TOKEN");
    }

    @Override
    public String describe() {
        return "Modrinth project " + project;
    }

    private List<Map<String, Object>> dependencies() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : config.objects("dependencies")) {
            Map<String, Object> dep = new LinkedHashMap<>();
            Object p = d.get("project"), v = d.get("version"), type = d.getOrDefault("type", "required");
            if (p == null && v == null)
                throw config.error("each of \"dependencies\" needs a \"project\" (slug or ID) or a \"version\" (ID)");
            if (p != null) dep.put("project_id", String.valueOf(p));
            if (v != null) dep.put("version_id", String.valueOf(v));
            if (!List.of("required", "optional", "incompatible", "embedded").contains(type))
                throw config.error("a dependency's \"type\" must be required, optional, incompatible or embedded, not \"" + type + "\"");
            dep.put("dependency_type", type);
            out.add(dep);
        }
        return out;
    }

    private Map<String, Object> data(Release release, List<String> versions) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("project_id", project);
        data.put("name", title(release));
        data.put("version_number", release.version());
        data.put("changelog", changelog(release));
        data.put("dependencies", dependencies());
        data.put("game_versions", versions);
        data.put("version_type", config.oneOf("versionType", release.channel(), "release", "beta", "alpha"));
        data.put("loaders", loaders);
        data.put("featured", config.bool("featured", true));
        data.put("status", config.oneOf("status", "listed", "listed", "archived", "draft", "unlisted", "scheduled", "unknown"));
        data.put("file_parts", List.of("file"));
        data.put("primary_file", "file");
        return data;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        return data(release, gameVersions);
    }

    @Override
    @SuppressWarnings("unchecked")
    public String publish(Release release) {
        String token = token();
        Map<String, Object> data = data(release, context.versions().expand(gameVersions));
        Http.Multipart form = new Http.Multipart().json("data", data).file("file", release.file());
        Map<String, Object> version = context.http().send(Http.request(api("https://api.modrinth.com") + "/v2/version")
                        .header("Authorization", token).header("Content-Type", form.contentType()).POST(form.body()).build())
                .expect("Modrinth refused the version").json();
        Object id = version.get("id");
        return "https://modrinth.com/project/" + version.getOrDefault("project_id", project) + "/version/" + (id == null ? release.version() : id);
    }
}
