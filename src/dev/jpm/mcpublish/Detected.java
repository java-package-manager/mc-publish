package dev.jpm.mcpublish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The loaders and versions a plugin targets, found in the APIs it compiles against and in its descriptor files. Stores
 * use them when "loaders", "gameVersions" or "platforms" are not set.
 *
 * @param loaders the loaders, as Modrinth names them
 * @param minecraft the Minecraft version of the API, or null
 * @param platforms Hangar's platforms (paper, velocity, waterfall) with their version, or null when it is unknown
 */
public record Detected(Set<String> loaders, String minecraft, Map<String, String> platforms) {
    private static final Pattern MINECRAFT = Pattern.compile("^(\\d+\\.\\d+(?:\\.\\d+)?)");
    private static final Pattern MAJOR_MINOR = Pattern.compile("^(\\d+\\.\\d+)");
    private static final Pattern FOLIA = Pattern.compile("(?m)^folia-supported:\\s*true\\s*$");

    /**
     * Nothing detected.
     */
    public static final Detected NONE = new Detected(Set.of(), null, Map.of());

    /**
     * An API a plugin compiles against: its loaders and Hangar platform, and whether its version is Minecraft's.
     */
    private record Api(String key, List<String> loaders, String platform, boolean minecraftVersion) {}

    private static final List<Api> APIS = List.of(
            new Api("io.papermc.paper:paper-api", List.of("paper"), "paper", true),
            new Api("com.destroystokyo.paper:paper-api", List.of("paper"), "paper", true),
            new Api("ext:paperweight/", List.of("paper"), "paper", true),
            new Api("dev.folia:folia-api", List.of("paper", "folia"), "paper", true),
            new Api("org.purpurmc.purpur:purpur-api", List.of("purpur"), "paper", true),
            new Api("org.spigotmc:spigot-api", List.of("spigot"), "paper", true),
            new Api("org.spigotmc:spigot", List.of("spigot"), "paper", true),
            new Api("org.bukkit:bukkit", List.of("bukkit"), "paper", true),
            new Api("com.velocitypowered:velocity-api", List.of("velocity"), "velocity", false),
            new Api("io.github.waterfallmc:waterfall-api", List.of("waterfall"), "waterfall", true),
            new Api("net.md-5:bungeecord-api", List.of("bungeecord"), "waterfall", true),
            new Api("org.spongepowered:spongeapi", List.of("sponge"), null, false));

    /**
     * @param dependencies the module's dependencies: key (group:artifact) to version
     * @param resources its resource folders
     * @return what they say about the plugin
     */
    public static Detected from(Map<String, String> dependencies, List<Path> resources) {
        Set<String> loaders = new LinkedHashSet<>();
        Map<String, String> platforms = new LinkedHashMap<>();
        String minecraft = null;
        for (Map.Entry<String, String> d : dependencies.entrySet()) {
            for (Api api : APIS) {
                if (!(api.key().endsWith("/") ? d.getKey().startsWith(api.key()) : d.getKey().equals(api.key())))
                    continue;
                loaders.addAll(api.loaders());
                String version = version(d.getValue(), api.minecraftVersion() ? MINECRAFT : MAJOR_MINOR);
                if (api.minecraftVersion() && minecraft == null) minecraft = version;
                if (api.platform() != null) platforms.putIfAbsent(api.platform(), version);
            }
        }
        for (Path dir : resources) {
            String paper = read(dir.resolve("paper-plugin.yml")), bukkit = read(dir.resolve("plugin.yml"));
            if (paper != null) {
                loaders.add("paper");
                platforms.putIfAbsent("paper", minecraft);
            }
            if (bukkit != null
                    && loaders.stream().noneMatch(l -> List.of("paper", "purpur", "spigot", "bukkit").contains(l))) {
                loaders.add("bukkit");
                platforms.putIfAbsent("paper", minecraft);
            }
            if ((paper != null && FOLIA.matcher(paper).find()) || (bukkit != null && FOLIA.matcher(bukkit).find()))
                loaders.add("folia");
            if (Files.isRegularFile(dir.resolve("velocity-plugin.json"))) {
                loaders.add("velocity");
                platforms.putIfAbsent("velocity", null);
            }
            if (Files.isRegularFile(dir.resolve("bungee.yml"))) {
                if (!loaders.contains("waterfall")) loaders.add("bungeecord");
                platforms.putIfAbsent("waterfall", null);
            }
        }
        return new Detected(loaders, minecraft, platforms);
    }

    private static String version(String version, Pattern pattern) {
        if (version == null) return null;
        Matcher m = pattern.matcher(version.strip());
        return m.find() ? m.group(1) : null;
    }

    private static String read(Path file) {
        if (!Files.isRegularFile(file)) return null;
        try {
            return Files.readString(file);
        } catch (IOException e) {
            return null;
        }
    }
}
