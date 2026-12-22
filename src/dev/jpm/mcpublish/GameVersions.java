package dev.jpm.mcpublish;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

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

    private static final Pattern RELEASE = Pattern.compile("\\d+(\\.\\d+)+");
    private static final Pattern PREFIX = Pattern.compile("\\d+(\\.\\d+)*");

    private final Http http;
    private final String manifestUrl;
    private List<String> releases;
    private String latest;

    /**
     * @param http the HTTP client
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
        return filter.equalsIgnoreCase("latest")
                || filter.contains("..")
                || filter.toLowerCase(Locale.ROOT).endsWith(".x");
    }

    /**
     * What is wrong with a version as written in "gameVersions", found without Mojang's list: an empty version, a
     * range whose ends are not releases (or {@code latest}) or that goes backwards, a wildcard that is not one.
     * Whether a release exists needs the list, so only publishing finds that.
     *
     * @param filter a version as written in "gameVersions"
     * @return what is wrong with it, or null
     */
    public static String problem(String filter) {
        String f = filter.strip();
        if (f.isEmpty()) return "a version is empty";
        if (f.contains("..")) {
            String[] ends = f.split("\\.\\.", -1);
            if (ends.length != 2) return "\"" + f + "\" has more than one \"..\"";
            for (String end : ends) {
                String e = end.strip();
                if (!e.equalsIgnoreCase("latest") && !RELEASE.matcher(e).matches())
                    return "\"" + e + "\" in \"" + f
                            + "\" is not a Minecraft release; a range is such as \"1.20.6..1.21.4\" or "
                            + "\"1.21..latest\"";
            }
            String from = ends[0].strip(), to = ends[1].strip();
            boolean backwards = from.equalsIgnoreCase("latest")
                    ? !to.equalsIgnoreCase("latest")
                    : !to.equalsIgnoreCase("latest") && compare(from, to) > 0;
            return backwards ? "\"" + f + "\" goes backwards; write the older version first" : null;
        }
        if (f.toLowerCase(Locale.ROOT).endsWith(".x") && !PREFIX.matcher(f.substring(0, f.length() - 2)).matches())
            return "\"" + f + "\" is not a wildcard such as \"1.21.x\"";
        return null;
    }

    private static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int c = new BigInteger(i < x.length ? x[i] : "0").compareTo(new BigInteger(i < y.length ? y[i] : "0"));
            if (c != 0) return c;
        }
        return 0;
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
            String problem = problem(filter);
            if (problem != null) throw new McPublishException(problem);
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
                for (String v : all)
                    if (v.equals(prefix) || v.startsWith(prefix + ".")) matching.add(v);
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
        Map<String, Object> manifest = http.send(Http.request(manifestUrl).GET().build())
                .expect("Mojang's version list")
                .json();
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
