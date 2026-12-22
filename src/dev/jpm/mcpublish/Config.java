package dev.jpm.mcpublish;

import dev.jpm.api.json.Jsonc;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The stores in a {@value #FILE}: each key names a store, and its object configures it. The store's type is its
 * {@code "type"}, or else its name, so {@code "modrinth": { ... }} needs no type and {@code "modrinth-fabric": { "type":
 * "modrinth", ... }} is a second Modrinth project.
 *
 * <p>Every problem found while reading it goes to a reporter: {@link #THROW} for publishing, which stops at the first,
 * or a list for {@code jpm check}, which goes on and reports them all. Both read it with the same code, so they find
 * the same problems.
 *
 * @param file the file
 * @param stores the stores, in the order of the file
 */
public record Config(Path file, List<StoreConfig> stores) {
    /**
     * The file's name.
     */
    public static final String FILE = "mc-publish.jsonc";

    /**
     * The reporter that throws each problem, which stops at the first.
     */
    public static final Consumer<McPublishException> THROW = e -> {
        throw e;
    };

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_-]*)}");

    /**
     * Reads the {@value #FILE} in a folder.
     *
     * @param dir the folder
     * @return its configuration, or null when it has no such file
     */
    public static Config read(Path dir) {
        return read(dir, THROW);
    }

    /**
     * Reads the {@value #FILE} in a folder.
     *
     * @param dir the folder
     * @param report gets each problem; when it returns, reading goes on without what is wrong
     * @return its configuration, or null when it has no such file
     */
    public static Config read(Path dir, Consumer<McPublishException> report) {
        Path file = dir.resolve(FILE);
        if (!Files.isRegularFile(file)) return null;
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            report.accept(new McPublishException(
                    "Cannot read " + file + ": " + e.getMessage(), file, 0, "cannot read it: " + e.getMessage()));
            return new Config(file, List.of());
        }
        return parse(file, text, report);
    }

    /**
     * Parses a {@value #FILE}'s text.
     *
     * @param file where the text is from, for messages
     * @param text the text
     * @return the configuration
     */
    public static Config parse(Path file, String text) {
        return parse(file, text, THROW);
    }

    /**
     * Parses a {@value #FILE}'s text.
     *
     * @param file where the text is from, for messages
     * @param text the text
     * @param report gets each problem; when it returns, parsing goes on without what is wrong
     * @return the configuration, without the stores that are no object
     */
    public static Config parse(Path file, String text, Consumer<McPublishException> report) {
        Jsonc.Node root;
        try {
            root = Jsonc.parseNode(text);
        } catch (Jsonc.ParseException e) {
            report.accept(new McPublishException(file + ": " + e.getMessage(), file, e.line, e.getMessage()));
            return new Config(file, List.of());
        }
        if (!root.isObject()) {
            String why = "must be an object with one object for each store";
            report.accept(new McPublishException(file + ": " + why, file, Jsonc.lineOf(text, root.start), why));
            return new Config(file, List.of());
        }
        List<StoreConfig> stores = new ArrayList<>();
        for (Jsonc.Member m : root.members.values()) {
            int line = Jsonc.lineOf(text, m.keyStart);
            if (m.key.equals("$schema")) {
                if (!m.value.isString()) {
                    String why = "\"$schema\" must be the schema's path or URL";
                    report.accept(new McPublishException(file + ": " + why, file, line, why));
                }
                continue;
            }
            if (!m.value.isObject()) {
                String why = "\"" + m.key + "\" must be an object, such as \"" + m.key + "\": { \"project\": \"...\" }";
                report.accept(new McPublishException(file + ": " + why, file, line, why));
                continue;
            }
            stores.add(new StoreConfig(
                    file, m.key, StoreConfig.cast((Map<?, ?>) m.value.value), text, m.value, line, report));
        }
        return new Config(file, stores);
    }

    /**
     * One store's object in {@value #FILE} (or an object in it), with typed access that names the file, the key and
     * its line in its problems. A value of the wrong type is reported, and read as if it were not set.
     */
    public static final class StoreConfig {
        private final Path file;
        private final String name;
        private final Map<String, Object> settings;
        private final String text;
        private final Jsonc.Node node;
        private final int line;
        private final Consumer<McPublishException> report;

        /**
         * A store's object without its source, whose problems are thrown.
         *
         * @param file the file it is in
         * @param name its key
         * @param settings its object
         */
        public StoreConfig(Path file, String name, Map<String, Object> settings) {
            this(file, name, settings, null, null, 0, THROW);
        }

        private StoreConfig(
                Path file,
                String name,
                Map<String, Object> settings,
                String text,
                Jsonc.Node node,
                int line,
                Consumer<McPublishException> report) {
            this.file = file;
            this.name = name;
            this.settings = settings;
            this.text = text;
            this.node = node;
            this.line = line;
            this.report = report;
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> cast(Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }

        /**
         * @return the file it is in
         */
        public Path file() {
            return file;
        }

        /**
         * @return its key, which names the store
         */
        public String name() {
            return name;
        }

        /**
         * @return its object
         */
        public Map<String, Object> settings() {
            return settings;
        }

        /**
         * @param to gets each problem instead
         * @return the same object, reporting its problems elsewhere
         */
        public StoreConfig reporting(Consumer<McPublishException> to) {
            return new StoreConfig(file, name, settings, text, node, line, to);
        }

        /**
         * An object in this one, such as a Hangar platform's, reporting its problems where this one does.
         *
         * @param label what names it in messages, after the file
         * @param settings its object
         * @param path the keys that lead to it from this object, for its line
         * @return it
         */
        public StoreConfig nested(String label, Map<String, Object> settings, String... path) {
            Jsonc.Node n = node;
            for (String key : path) n = n == null ? null : n.get(key);
            return new StoreConfig(
                    file, label, settings, text, n, n == null ? line : Jsonc.lineOf(text, n.start), report);
        }

        /**
         * @return the store's type: its "type", else its name
         */
        public String type() {
            Object t = settings.get("type");
            return t instanceof String s ? s.toLowerCase(Locale.ROOT) : name.toLowerCase(Locale.ROOT);
        }

        /**
         * @return whether it is published to; {@code "enabled": false} turns a store off
         */
        public boolean enabled() {
            return !Boolean.FALSE.equals(settings.get("enabled"));
        }

        /**
         * Refuses keys the store does not know, so a typo is not silently ignored.
         *
         * @param known the keys the store takes besides the common ones
         */
        public void allow(Set<String> known) {
            for (String key : settings.keySet()) {
                if (Store.COMMON_KEYS.contains(key) || known.contains(key)) continue;
                List<String> all = new ArrayList<>(known);
                all.addAll(Store.COMMON_KEYS);
                fail(error(
                        key,
                        "unknown key \"" + key + "\"; " + type()
                                + " takes " + String.join(", ", all.stream().sorted().toList())));
            }
        }

        /**
         * @param key a key
         * @return the 1-based line of the key, else of this object, or 0 when the source is not known
         */
        public int line(String key) {
            Jsonc.Member m = node == null || node.members == null ? null : node.members.get(key);
            return m == null ? line : Jsonc.lineOf(text, m.keyStart);
        }

        /**
         * @param message what is wrong
         * @return an error that names the file and the store, at the store's line
         */
        public McPublishException error(String message) {
            return at(line, message);
        }

        /**
         * @param key the key that is wrong
         * @param message what is wrong
         * @return an error that names the file and the store, at the key's line
         */
        public McPublishException error(String key, String message) {
            return at(line(key), message);
        }

        private McPublishException at(int at, String message) {
            String reason = "\"" + name + "\": " + message;
            return new McPublishException(file.getFileName() + ", " + reason, file, at, reason);
        }

        /**
         * Reports a problem: when publishing, this throws it.
         *
         * @param problem what is wrong
         */
        public void fail(McPublishException problem) {
            report.accept(problem);
        }

        /**
         * @param key a key
         * @param def its default
         * @return its text, or the default when it is not set
         */
        public String string(String key, String def) {
            Object v = settings.get(key);
            if (v == null) return def;
            if (v instanceof String s) return s;
            if (v instanceof BigDecimal n) return n.toPlainString();
            fail(error(key, "\"" + key + "\" must be a string"));
            return def;
        }

        /**
         * A text with placeholders, which must be {@code {version}} or {@code {module}}.
         *
         * @param key a key
         * @param def its default
         * @return its text, or the default when it is not set
         */
        public String template(String key, String def) {
            String s = string(key, def);
            if (s != null && settings.containsKey(key)) placeholders(key, s);
            return s;
        }

        /**
         * @param key a key
         * @return its texts with placeholders, as {@link #strings(String)} reads them
         */
        public List<String> templates(String key) {
            List<String> out = strings(key);
            for (String s : out) placeholders(key, s);
            return out;
        }

        /**
         * Reports placeholders that {@link Release#expand(String)} does not fill in.
         *
         * @param key the key the text is in
         * @param text the text
         */
        public void placeholders(String key, String text) {
            Matcher m = PLACEHOLDER.matcher(text);
            while (m.find()) {
                if (Release.PLACEHOLDERS.contains(m.group(1))) continue;
                fail(error(
                        key,
                        "\"" + key + "\" has the placeholder " + m.group() + "; only "
                                + String.join(" and ", Release.PLACEHOLDERS.stream().map(p -> "{" + p + "}").toList())
                                + " are filled in"));
            }
        }

        /**
         * @param key a key that must be set
         * @param hint an example value, for the error
         * @return its text, or null when it is missing
         */
        public String required(String key, String hint) {
            String s = string(key, null);
            if (s == null || s.isBlank()) {
                fail(error(key, "\"" + key + "\" is required, such as \"" + key + "\": " + hint));
                return null;
            }
            return s;
        }

        /**
         * @param key a key
         * @param def its default
         * @return its value, which must be a boolean, or the default
         */
        public boolean bool(String key, boolean def) {
            Object v = settings.get(key);
            if (v == null) return def;
            if (v instanceof Boolean b) return b;
            fail(error(key, "\"" + key + "\" must be true or false"));
            return def;
        }

        /**
         * @param key a key
         * @return its strings: an array of strings (or numbers), or one string; empty when it is not set
         */
        public List<String> strings(String key) {
            Object v = settings.get(key);
            if (v == null) return List.of();
            if (v instanceof String s) return List.of(s);
            if (v instanceof List<?> l) {
                List<String> out = new ArrayList<>();
                for (Object o : l) {
                    if (o instanceof String s) out.add(s);
                    else if (o instanceof BigDecimal n) out.add(n.toPlainString());
                    else {
                        fail(error(key, "\"" + key + "\" must be an array of strings"));
                        return List.of();
                    }
                }
                return out;
            }
            fail(error(key, "\"" + key + "\" must be an array of strings"));
            return List.of();
        }

        /**
         * Minecraft versions, each of which {@link GameVersions#problem(String)} finds nothing wrong with.
         *
         * @param key a key
         * @return its versions, as {@link #strings(String)} reads them
         */
        public List<String> gameVersions(String key) {
            List<String> out = strings(key);
            for (String v : out) {
                String problem = GameVersions.problem(v);
                if (problem != null) fail(error(key, "\"" + key + "\": " + problem));
            }
            return out;
        }

        /**
         * @param key a key
         * @return its objects, which it must be an array of; empty when it is not set
         */
        public List<Map<String, Object>> objects(String key) {
            Object v = settings.get(key);
            if (v == null) return List.of();
            List<Map<String, Object>> out = new ArrayList<>();
            if (v instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> m) out.add(cast(m));
                    else break;
                }
                if (out.size() == l.size()) return out;
            }
            fail(error(key, "\"" + key + "\" must be an array of objects"));
            return List.of();
        }

        /**
         * @param key a key
         * @return its object, or null when it is not set
         */
        public Map<String, Object> object(String key) {
            Object v = settings.get(key);
            if (v == null) return null;
            if (v instanceof Map<?, ?> m) return cast(m);
            fail(error(key, "\"" + key + "\" must be an object"));
            return null;
        }

        /**
         * @param key a key
         * @param def its default
         * @param allowed the values it may have
         * @return its value, lower-cased, or the default
         */
        public String oneOf(String key, String def, String... allowed) {
            String v = string(key, def);
            if (v == null) return null;
            v = v.toLowerCase(Locale.ROOT);
            for (String a : allowed)
                if (a.equals(v)) return v;
            fail(error(key, "\"" + key + "\" must be one of " + String.join(", ", allowed) + ", not \"" + v + "\""));
            return def;
        }
    }
}
