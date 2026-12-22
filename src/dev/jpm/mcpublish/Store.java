package dev.jpm.mcpublish;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A store a release is uploaded to. Each one reads its object in mc-publish.jsonc, and its token from the environment.
 */
public abstract class Store {
    /**
     * The keys every store takes: "type", "enabled", "optional" (its failure does not fail the run), "name" (the
     * version's title), "changelog", "token" (the environment variable with the token) and "api" (the store's API,
     * for a staging server or a mirror).
     */
    public static final Set<String> COMMON_KEYS =
            Set.of("type", "enabled", "optional", "name", "changelog", "token", "api");

    /**
     * The store types, by "type".
     */
    public static final Set<String> TYPES =
            Set.of("modrinth", "hangar", "voxelshop", "curseforge", "bukkitdev", "github");

    /**
     * What every store gets.
     *
     * @param http the HTTP client
     * @param env the environment variables
     * @param versions Minecraft's versions
     */
    public record Context(Http http, UnaryOperator<String> env, GameVersions versions) {}

    /**
     * Its object in mc-publish.jsonc.
     */
    protected final Config.StoreConfig config;
    /**
     * What it gets to work with.
     */
    protected final Context context;

    /**
     * @param config its object in mc-publish.jsonc
     * @param context what it gets to work with
     */
    protected Store(Config.StoreConfig config, Context context) {
        this.config = config;
        this.context = context;
        config.bool("enabled", true);
        config.bool("optional", false);
        config.template("name", null);
        config.string("changelog", null);
        config.string("token", null);
        String api = config.string("api", null);
        if (api != null && !api.startsWith("https://") && !api.startsWith("http://"))
            config.fail(config.error("api", "\"api\" must be an http:// or https:// URL, not \"" + api + "\""));
    }

    /**
     * Makes the store a configuration names, checking its keys.
     *
     * @param config its object in mc-publish.jsonc
     * @param context what it gets to work with
     * @return the store, or null when its type is unknown and the problem was reported without throwing
     */
    public static Store of(Config.StoreConfig config, Context context) {
        config.string("type", null);
        return switch (config.type()) {
            case "modrinth" -> new Modrinth(config, context);
            case "hangar" -> new Hangar(config, context);
            case "voxelshop", "voxel.shop", "polymart" -> new VoxelShop(config, context);
            case "curseforge", "bukkitdev" -> new CurseForge(config, context);
            case "github" -> new GitHub(config, context);
            default -> {
                config.fail(config.error(
                        "type",
                        "unknown store type \"" + config.type()
                                + "\"; set \"type\" to one of " + String.join(", ", TYPES.stream().sorted().toList())));
                yield null;
            }
        };
    }

    /**
     * Checks what depends on the module, without uploading anything or needing a token: what it needs that the
     * module does not have (such as loaders that none of its APIs names), and the files of the pages it syncs. Publishing
     * runs it before anything is sent, and {@code jpm check} runs it too.
     *
     * @param release the release, which needs no jar
     */
    public void check(Release release) {}

    /**
     * Runs checks one after another, each whatever the ones before it found: a check that throws is reported.
     *
     * @param checks the checks
     */
    protected void each(Runnable... checks) {
        for (Runnable c : checks) {
            try {
                c.run();
            } catch (McPublishException e) {
                config.fail(e);
            }
        }
    }

    /**
     * Reports a page's Markdown file that does not exist.
     *
     * @param release the release, for the module's folder
     * @param key the key the path is in
     * @param path the path, relative to the module's folder
     */
    protected void checkPage(Release release, String key, String path) {
        if (path == null) return;
        Path file = release.path(path);
        if (!Files.isRegularFile(file))
            config.fail(config.error(key, "\"" + key + "\": " + path + " does not exist (in " + release.dir() + ")"));
    }

    /**
     * @param type a store type
     * @return the keys it takes besides {@link #COMMON_KEYS}
     */
    public static Set<String> keys(String type) {
        return switch (type) {
            case "modrinth" -> Modrinth.KEYS;
            case "hangar" -> Hangar.KEYS;
            case "voxelshop" -> VoxelShop.KEYS;
            case "curseforge", "bukkitdev" -> CurseForge.KEYS;
            case "github" -> GitHub.KEYS;
            default -> throw new IllegalArgumentException(type);
        };
    }

    /**
     * @return the name of its key in mc-publish.jsonc
     */
    public String name() {
        return config.name();
    }

    /**
     * @return where it publishes to, for messages
     */
    public abstract String describe();

    /**
     * What it would send for a release, without sending anything: shown by --dry-run.
     *
     * @param release the release
     * @return the request's metadata
     */
    public abstract Map<String, Object> preview(Release release);

    /**
     * @return whether it syncs project pages ("body" on Modrinth, "pages" on Hangar)
     */
    public boolean syncsPages() {
        return false;
    }

    /**
     * Syncs the project pages, without uploading a version: {@code --sync-only}.
     *
     * @param release the release, for the paths of the pages
     * @return what was synced
     */
    public String syncPages(Release release) {
        throw new McPublishException(describe() + " has no pages to sync");
    }

    /**
     * Uploads a release.
     *
     * @param release the release
     * @return where it can be seen, or a short description of what was published
     */
    public abstract String publish(Release release);

    /**
     * @return the environment variables the store's token is usually in, such as MODRINTH_TOKEN
     */
    protected abstract List<String> usualTokens();

    /**
     * The token, from the environment variable in "token", else MC_PUBLISH_&lt;NAME&gt;_TOKEN, else the variables the
     * store usually uses ({@link #usualTokens()}).
     *
     * @return the token
     */
    protected String token() {
        List<String> fallbacks = usualTokens();
        String named = config.string("token", null);
        if (named != null) {
            if (named.startsWith("$")) named = named.substring(1);
            String v = env(named);
            if (v == null) throw config.error("the environment variable " + named + " (\"token\") is not set");
            return v;
        }
        String own = "MC_PUBLISH_" + config.name().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "_") + "_TOKEN";
        String v = env(own);
        if (v != null) return v;
        for (String f : fallbacks) {
            v = env(f);
            if (v != null) return v;
        }
        throw config.error(
                "no token: set " + own + (fallbacks.isEmpty() ? "" : " or " + String.join(" or ", fallbacks)));
    }

    /**
     * @param name an environment variable
     * @return its value, or null when it is unset or blank
     */
    protected String env(String name) {
        String v = context.env().apply(name);
        return v == null || v.isBlank() ? null : v;
    }

    /**
     * @param release the release
     * @param key a key with paths, relative to the module's folder
     * @return the files, which must exist
     */
    protected List<Path> files(Release release, String key) {
        List<Path> out = new ArrayList<>();
        for (String p : config.strings(key)) {
            Path file = release.path(p);
            if (!Files.isRegularFile(file)) throw config.error(key, "\"" + key + "\": " + file + " does not exist");
            out.add(file);
        }
        return out;
    }

    /**
     * @param def the store's own default URL
     * @return the API's base URL, without a trailing slash: "api", else the default
     */
    protected String api(String def) {
        String url = config.string("api", def);
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /**
     * @param release the release
     * @return the version's title: "name" with {version} and {module} filled in, else the version
     */
    protected String title(Release release) {
        return release.expand(config.string("name", "{version}"));
    }

    /**
     * @param release the release
     * @return the changelog: "changelog" in the store's object, else the release's
     */
    protected String changelog(Release release) {
        return release.expand(config.string("changelog", release.changelog()));
    }
}
