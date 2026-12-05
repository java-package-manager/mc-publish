package dev.jpm.mcpublish;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Minecraft versions as {@code "gameVersions"} writes them: exact versions ({@code "1.21.4"}), {@code "latest"} (the
 * latest release), ranges ({@code "1.20.6..1.21.4"}, both ends included) and wildcards ({@code "1.21.x"}). Only
 * {@code "latest"}, ranges and wildcards need Mojang's version list, which is downloaded once.
 */
public final class GameVersions {
    /**
     * Mojang's list of every Minecraft version, newest first.
     */
    public static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";

    private final Http http;
    private final String manifestUrl;
    private List<String> releases;
    private String latest;

    /**
     * @param http        the HTTP client
     * @param manifestUrl where Mojang's version list is
     */
    public GameVersions(Http http, String manifestUrl) {
        this.http = http;
        this.manifestUrl = manifestUrl;
    }

    /**
     * @param filter a version as written in "gameVersions"
     * @return whether it needs Mojang's list
     */
    static boolean needsList(String filter) {
        return filter.equalsIgnoreCase("latest") || filter.contains("..") || filter.toLowerCase(java.util.Locale.ROOT).endsWith(".x");
    }

    /**
     * Expands the versions into exact release versions, oldest first.
     *
     * @param filters the versions as written
     * @return the exact versions
     */
    public List<String> expand(List<String> filters) {
        Set<String> out = new LinkedHashSet<>();
        for (String f : filters) {
            String filter = f.strip();
            if (!needsList(filter)) {
                out.add(filter);
                continue;
            }
            List<String> all = releases();
            if (filter.equalsIgnoreCase("latest")) {
                out.add(latest);
            } else if (filter.contains("..")) {
                String[] ends = filter.split("\\.\\.", 2);
                String from = ends[0].equalsIgnoreCase("latest") ? latest : ends[0].strip();
                String to = ends[1].equalsIgnoreCase("latest") ? latest : ends[1].strip();
                int a = all.indexOf(from), b = all.indexOf(to);
                if (a < 0)
                    throw new McPublishException("\"" + from + "\" in \"" + filter + "\" is not a Minecraft release");
                if (b < 0)
                    throw new McPublishException("\"" + to + "\" in \"" + filter + "\" is not a Minecraft release");
                if (a < b)
                    throw new McPublishException("\"" + filter + "\" goes backwards; write the older version first");
                for (int i = a; i >= b; i--) out.add(all.get(i));
            } else {
                String prefix = filter.substring(0, filter.length() - 2);
                List<String> matching = new ArrayList<>();
                for (String v : all) if (v.equals(prefix) || v.startsWith(prefix + ".")) matching.add(v);
                if (matching.isEmpty()) throw new McPublishException("No Minecraft release matches \"" + filter + "\"");
                for (int i = matching.size() - 1; i >= 0; i--) out.add(matching.get(i));
            }
        }
        return List.copyOf(out);
    }

    /**
     * @return the latest release
     */
    public String latest() {
        releases();
        return latest;
    }

    @SuppressWarnings("unchecked")
    private List<String> releases() {
        if (releases != null) return releases;
        Map<String, Object> manifest = http.send(Http.request(manifestUrl).GET().build()).expect("Mojang's version list").json();
        List<String> out = new ArrayList<>();
        for (Object o : (List<Object>) manifest.getOrDefault("versions", List.of())) {
            Map<String, Object> v = (Map<String, Object>) o;
            if ("release".equals(v.get("type"))) out.add((String) v.get("id"));
        }
        latest = (String) ((Map<String, Object>) manifest.getOrDefault("latest", Map.of())).get("release");
        if (out.isEmpty() || latest == null) throw new McPublishException("Mojang's version list has no releases");
        releases = out;
        return out;
    }
}
