package dev.jpm.mcpublish;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * <a href="https://www.curseforge.com/minecraft/bukkit-plugins">CurseForge</a>, through its upload API: resolves the
 * game versions, loaders, environments and Java version to CurseForge's IDs ({@code GET /api/game/version-types},
 * {@code GET /api/game/versions}) and uploads the file ({@code POST /api/projects/<id>/upload-file}). With
 * {@code "api": "https://dev.bukkit.org"} it uploads to BukkitDev, which has the same API.
 */
final class CurseForge extends Store {
    /**
     * The keys it takes besides {@link Store#COMMON_KEYS}.
     */
    static final Set<String> KEYS =
            Set.of("project", "gameVersions", "loaders", "environments", "java", "releaseType", "relations", "manual");

    private final String project;

    CurseForge(Config.StoreConfig config, Context context) {
        super(config, context);
        config.allow(KEYS);
        project = config.required("project", "\"123456\" (the project's ID)");
        if (project != null && !project.matches("\\d+"))
            config.fail(
                    config.error("project", "\"project\" must be the project's numeric ID, not \"" + project + "\""));
        config.gameVersions("gameVersions");
        config.strings("loaders");
        config.strings("environments");
        Object java = config.settings().get("java");
        if (java != null && !(java instanceof String) && !(java instanceof BigDecimal))
            config.fail(config.error("java", "\"java\" must be a Java version, such as \"java\": 21"));
        config.bool("manual", false);
        config.oneOf("releaseType", "release", "release", "beta", "alpha");
        relations();
    }

    @Override
    protected List<String> usualTokens() {
        return List.of("CURSEFORGE_TOKEN");
    }

    @Override
    public String describe() {
        return (config.type().equals("bukkitdev") ? "BukkitDev" : "CurseForge") + " project " + project;
    }

    private String defaultApi() {
        return config.type().equals("bukkitdev") ? "https://dev.bukkit.org" : "https://minecraft.curseforge.com";
    }

    private List<Map<String, Object>> relations() {
        List<String> types =
                List.of("embeddedLibrary", "incompatible", "optionalDependency", "requiredDependency", "tool");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : config.objects("relations")) {
            Object type = r.getOrDefault("type", "requiredDependency");
            if (!(r.get("slug") instanceof String slug)) {
                config.fail(
                        config.error("relations", "each of \"relations\" needs the \"slug\" of a CurseForge project"));
                continue;
            }
            if (!types.contains(type)) {
                config.fail(config.error(
                        "relations",
                        "a relation's \"type\" must be one of " + String.join(", ", types) + ", not \"" + type + "\""));
                continue;
            }
            out.add(new LinkedHashMap<>(Map.of("slug", slug, "type", type)));
        }
        return out;
    }

    private String java() {
        Object j = config.settings().get("java");
        if (j == null) return null;
        String s = j instanceof BigDecimal n ? n.toPlainString() : String.valueOf(j);
        return s.startsWith("Java ") ? s : "Java " + s;
    }

    private Map<String, Object> metadata(Release release, List<Object> gameVersions) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("changelog", changelog(release));
        m.put("changelogType", "markdown");
        m.put("displayName", title(release));
        m.put("releaseType", config.oneOf("releaseType", release.channel(), "release", "beta", "alpha"));
        m.put("gameVersions", gameVersions);
        if (config.settings().containsKey("manual")) m.put("isMarkedForManualRelease", config.bool("manual", false));
        List<Map<String, Object>> relations = relations();
        if (!relations.isEmpty()) m.put("relations", Map.of("projects", relations));
        return m;
    }

    /**
     * "gameVersions", else the Minecraft version of the API the module compiles against.
     */
    private List<String> gameVersions(Release release) {
        List<String> versions = config.strings("gameVersions");
        if (versions.isEmpty() && release.detected().minecraft() != null)
            return List.of(release.detected().minecraft());
        return versions;
    }

    @Override
    public Map<String, Object> preview(Release release) {
        List<Object> names = new ArrayList<>(gameVersions(release));
        names.addAll(config.strings("loaders"));
        names.addAll(config.strings("environments"));
        if (java() != null) names.add(java());
        return metadata(release, names);
    }

    @Override
    public String publish(Release release) {
        String token = token();
        String api = api(defaultApi());
        List<Object> ids = new ArrayList<>(resolve(api, token, release));
        if (ids.isEmpty())
            throw config.error(
                    "gameVersions",
                    "no game versions: set \"gameVersions\" (and \"loaders\", \"environments\" or \"java\")");
        Http.Multipart form =
                new Http.Multipart().json("metadata", metadata(release, ids)).file("file", release.file());
        Map<String, Object> file = context.http()
                .send(Http.request(api + "/api/projects/" + project + "/upload-file")
                        .header("X-Api-Token", token)
                        .header("Content-Type", form.contentType())
                        .POST(form.body())
                        .build())
                .expect(describe() + " refused the file")
                .json();
        Object id = file.get("id");
        return describe() + (id == null ? "" : ", file " + (id instanceof BigDecimal n ? n.toPlainString() : id));
    }

    /**
     * The IDs of the game versions, loaders, environments and Java version.
     */
    @SuppressWarnings("unchecked")
    private Set<Object> resolve(String api, String token, Release release) {
        List<Object> types = (List<Object>) context.http()
                .send(Http.request(api + "/api/game/version-types").header("X-Api-Token", token).GET().build())
                .expect(describe() + ": the version types")
                .jsonValue();
        List<Object> versions = (List<Object>) context.http()
                .send(Http.request(api + "/api/game/versions").header("X-Api-Token", token).GET().build())
                .expect(describe() + ": the game versions")
                .jsonValue();
        Map<Integer, String> typeSlugs = new LinkedHashMap<>();
        for (Object t : types) {
            Map<String, Object> type = (Map<String, Object>) t;
            typeSlugs.put(((BigDecimal) type.get("id")).intValue(), String.valueOf(type.get("slug")));
        }
        Set<Object> ids = new LinkedHashSet<>();
        List<String> gameVersions = context.versions().expand(gameVersions(release));
        for (String v : gameVersions) ids.add(find(versions, typeSlugs, v, "minecraft", "bukkit"));
        for (String v : config.strings("loaders")) ids.add(find(versions, typeSlugs, v, "modloader"));
        for (String v : config.strings("environments")) ids.add(find(versions, typeSlugs, v, "environment"));
        if (java() != null) ids.add(find(versions, typeSlugs, java(), "java"));
        return ids;
    }

    @SuppressWarnings("unchecked")
    private Object find(List<Object> versions, Map<Integer, String> typeSlugs, String name, String... typePrefixes) {
        if (name.matches("\\d+")) return Integer.parseInt(name);
        for (Object o : versions) {
            Map<String, Object> v = (Map<String, Object>) o;
            String slug = typeSlugs.getOrDefault(((BigDecimal) v.get("gameVersionTypeID")).intValue(), "");
            boolean typeMatches = false;
            for (String p : typePrefixes) typeMatches |= slug.startsWith(p);
            if (typeMatches && name.equalsIgnoreCase(String.valueOf(v.get("name"))))
                return ((BigDecimal) v.get("id")).intValue();
        }
        throw config.error(describe() + " has no " + String.join("/", typePrefixes).toLowerCase(Locale.ROOT)
                + " version named \"" + name + "\"");
    }
}
