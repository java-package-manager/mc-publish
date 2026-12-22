package dev.jpm.mcpublish;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://modrinth.com">Modrinth</a>: creates a version of a project with the jar as its primary file
 * ({@code POST /v2/version}), and syncs the project's description from a file ({@code PATCH /v2/project/<id>}). Slugs
 * are looked up as Minotaur does, since the API takes project IDs.
 */
final class Modrinth extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS = Set.of(
            "project",
            "loaders",
            "gameVersions",
            "versionType",
            "featured",
            "dependencies",
            "status",
            "additionalFiles",
            "body");

    private static final List<String> DEPENDENCY_TYPES = List.of("required", "optional", "incompatible", "embedded");

    private final String project;
    private final Map<String, String> ids = new HashMap<>();

    Modrinth(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        project = config.required("project", "\"my-plugin\" (the project's slug or ID)");
        config.strings("loaders");
        config.gameVersions("gameVersions");
        config.templates("additionalFiles");
        config.template("body", null);
        config.bool("featured", true);
        config.oneOf("versionType", "release", "release", "beta", "alpha");
        config.oneOf("status", "listed", "listed", "archived", "draft", "unlisted", "scheduled", "unknown");
        for (Map<String, Object> d : config.objects("dependencies")) {
            if (d.get("project") == null && d.get("version") == null)
                config.fail(config.error(
                        "dependencies",
                        "each of \"dependencies\" needs a \"project\" (slug or ID) or a \"version\" (ID), or both"
                                + " (\"version\" is then the version number)"));
            Object type = d.getOrDefault("type", "required");
            if (!DEPENDENCY_TYPES.contains(type))
                config.fail(config.error(
                        "dependencies",
                        "a dependency's \"type\" must be required, optional, incompatible or embedded, not \"" + type
                                + "\""));
        }
    }

    @Override
    public void check(Release release) {
        each(
                () -> loaders(release),
                () -> gameVersions(release),
                () -> checkPage(release, "body", config.string("body", null)));
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("MODRINTH_TOKEN");
    }

    @Override
    public String describe() {
        return "Modrinth project " + project;
    }

    private String api() {
        return api("https://api.modrinth.com");
    }

    private List<String> loaders(Release release) {
        List<String> loaders = config.strings("loaders");
        if (loaders.isEmpty()) loaders = List.copyOf(release.detected().loaders());
        if (loaders.isEmpty())
            throw config.error(
                    "loaders",
                    "\"loaders\" is required, such as \"loaders\": [\"paper\", \"folia\"]; none were found in the"
                            + " module's dependencies (paper-api, velocity-api, …) or resources (plugin.yml, …)");
        return loaders;
    }

    private List<String> gameVersions(Release release) {
        List<String> versions = config.strings("gameVersions");
        if (!versions.isEmpty()) return versions;
        if (release.detected().minecraft() != null) return List.of(release.detected().minecraft());
        throw config.error(
                "gameVersions",
                "\"gameVersions\" is required, such as \"gameVersions\": [\"1.21.4\"] or [\"1.20.6..latest\"];"
                        + " no Minecraft API (paper-api, spigot-api, …) was found in the module's dependencies");
    }

    /**
     * The dependencies as Modrinth takes them: with {@code resolve}, slugs become IDs and version numbers version IDs.
     */
    private List<Map<String, Object>> dependencies(boolean resolve, String token) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> d : config.objects("dependencies")) {
            Map<String, Object> dep = new LinkedHashMap<>();
            String p = d.get("project") == null ? null : String.valueOf(d.get("project"));
            String v = d.get("version") == null ? null : String.valueOf(d.get("version"));
            if (p != null && v != null && resolve) {
                Map<String, Object> version = get(
                        "/v2/project/" + encode(p) + "/version/" + encode(v),
                        token,
                        "Modrinth has no version " + v + " of the project " + p);
                dep.put("project_id", version.get("project_id"));
                dep.put("version_id", version.get("id"));
            } else {
                if (p != null) dep.put("project_id", resolve ? id(p, token) : p);
                if (v != null) dep.put("version_id", v);
            }
            dep.put("dependency_type", d.getOrDefault("type", "required"));
            out.add(dep);
        }
        return out;
    }

    /**
     * A project's ID, from its slug or ID.
     */
    private String id(String slugOrId, String token) {
        String known = ids.get(slugOrId);
        if (known != null) return known;
        Object id =
                get("/v2/project/" + encode(slugOrId), token, "Modrinth has no project \"" + slugOrId + "\"").get("id");
        if (!(id instanceof String s)) throw new McPublishException("Modrinth sent no ID for the project " + slugOrId);
        ids.put(slugOrId, s);
        return s;
    }

    private Map<String, Object> get(String path, String token, String notFound) {
        Http.Response r = context.http().send(Http.request(api() + path).header("Authorization", token).GET().build());
        if (r.status() == 404) throw new McPublishException(notFound);
        return r.expect("Modrinth: " + path).json();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private Map<String, Object> data(
            Release release,
            String projectId,
            List<String> versions,
            List<Map<String, Object>> deps,
            List<Path> additional) {
        List<String> parts = new ArrayList<>(List.of("file"));
        for (int i = 1; i <= additional.size(); i++) parts.add("file-" + i);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("project_id", projectId);
        data.put("name", title(release));
        data.put("version_number", release.version());
        data.put("changelog", changelog(release));
        data.put("dependencies", deps);
        data.put("game_versions", versions);
        data.put("version_type", config.oneOf("versionType", release.channel(), "release", "beta", "alpha"));
        data.put("loaders", loaders(release));
        data.put("featured", config.bool("featured", true));
        data.put(
                "status",
                config.oneOf("status", "listed", "listed", "archived", "draft", "unlisted", "scheduled", "unknown"));
        data.put("file_parts", parts);
        data.put("primary_file", "file");
        return data;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        List<Path> additional = files(release, "additionalFiles");
        Map<String, Object> data = data(release, project, gameVersions(release), dependencies(false, null), additional);
        if (!additional.isEmpty())
            data.put("additionalFiles", additional.stream().map(f -> f.getFileName().toString()).toList());
        String body = config.string("body", null);
        if (body != null)
            data.put("body", body + " (" + Pages.read(release.path(body), "modrinth").length() + " characters)");
        return data;
    }

    @Override
    public String publish(Release release) {
        String token = token();
        List<Path> additional = files(release, "additionalFiles");
        String id = id(project, token);
        Map<String, Object> data = data(
                release, id, context.versions().expand(gameVersions(release)), dependencies(true, token), additional);
        Http.Multipart form = new Http.Multipart().json("data", data).file("file", release.file());
        for (int i = 0; i < additional.size(); i++) form.file("file-" + (i + 1), additional.get(i));
        Http.Response sent = context.http().send(Http.request(api() + "/v2/version")
                .header("Authorization", token)
                .header("Content-Type", form.contentType())
                .POST(form.body())
                .build());
        if (!sent.ok() && sent.body().contains("game versions")) {
            List<String> unknown = unknownGameVersions(data);
            if (!unknown.isEmpty())
                throw new McPublishException(
                        "Modrinth refused the version: it has no Minecraft version " + String.join(", ", unknown));
        }
        Map<String, Object> version = sent.expect("Modrinth refused the version").json();
        Object versionId = version.get("id");
        String url = "https://modrinth.com/project/" + id
                + "/version/" + (versionId == null ? release.version() : versionId);
        if (!syncsPages()) return url;
        try {
            syncBody(release, token, id);
        } catch (McPublishException e) {
            throw new McPublishException(
                    "the version is published (" + url + "), but syncing \"body\" failed: " + e.getMessage());
        }
        return url + " (and synced the body)";
    }

    /**
     * The game versions of the upload that Modrinth does not list, when its list can be had.
     */
    @SuppressWarnings("unchecked")
    private List<String> unknownGameVersions(Map<String, Object> data) {
        Http.Response r = context.http().send(Http.request(api() + "/v2/tag/game_version").GET().build());
        if (!r.ok()) return List.of();
        Set<String> known = new HashSet<>();
        for (Object o : (List<Object>) r.jsonValue())
            known.add(String.valueOf(((Map<String, Object>) o).get("version")));
        return ((List<String>) data.get("game_versions"))
                .stream()
                .filter(v -> !known.contains(v))
                .toList();
    }

    @Override
    public boolean syncsPages() {
        return config.string("body", null) != null;
    }

    @Override
    public String syncPages(Release release) {
        String token = token();
        String id = id(project, token);
        syncBody(release, token, id);
        return "synced the body of " + describe() + " from " + config.string("body", null);
    }

    private void syncBody(Release release, String token, String id) {
        String text = Pages.read(release.path(config.string("body", null)), "modrinth");
        context.http()
                .send(Http.request(api() + "/v2/project/" + id)
                        .header("Authorization", token)
                        .header("Content-Type", "application/json")
                        .method("PATCH", Http.json(Map.of("body", text)))
                        .build())
                .expect("Modrinth refused the body (the token needs the Write projects scope)");
    }
}
