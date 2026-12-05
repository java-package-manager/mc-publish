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

/**
 * The stores in a {@value #FILE}: each key names a store, and its object configures it. The store's type is its
 * {@code "type"}, or else its name, so {@code "modrinth": { ... }} needs no type and {@code "modrinth-fabric": { "type":
 * "modrinth", ... }} is a second Modrinth project.
 *
 * @param file   the file
 * @param stores the stores, in the order of the file
 */
public record Config(Path file, List<StoreConfig> stores) {
    /**
     * The file's name.
     */
    public static final String FILE = "mc-publish.jsonc";

    /**
     * Reads the {@value #FILE} in a folder.
     *
     * @param dir the folder
     * @return its configuration, or null when it has no such file
     */
    public static Config read(Path dir) {
        Path file = dir.resolve(FILE);
        if (!Files.isRegularFile(file)) return null;
        try {
            return parse(file, Files.readString(file));
        } catch (IOException e) {
            throw new McPublishException("Cannot read " + file + ": " + e.getMessage());
        }
    }

    /**
     * Parses a {@value #FILE}'s text.
     *
     * @param file where the text is from, for messages
     * @param text the text
     * @return the configuration
     */
    public static Config parse(Path file, String text) {
        Object value;
        try {
            value = Jsonc.parse(text);
        } catch (Jsonc.ParseException e) {
            throw new McPublishException(file + ": " + e.getMessage());
        }
        if (!(value instanceof Map<?, ?> root))
            throw new McPublishException(file + ": must be an object with one object for each store");
        List<StoreConfig> stores = new ArrayList<>();
        for (Map.Entry<?, ?> e : root.entrySet()) {
            String name = (String) e.getKey();
            if (name.equals("$schema")) continue;
            if (!(e.getValue() instanceof Map<?, ?> settings))
                throw new McPublishException(file + ": \"" + name + "\" must be an object, such as \"" + name
                        + "\": { \"project\": \"...\" }");
            stores.add(new StoreConfig(file, name, StoreConfig.cast(settings)));
        }
        return new Config(file, stores);
    }

    /**
     * One store's object in {@value #FILE}, with typed access that names the file and key in its errors.
     *
     * @param file     the file it is in
     * @param name     its key
     * @param settings its object
     */
    public record StoreConfig(Path file, String name, Map<String, Object> settings) {
        @SuppressWarnings("unchecked")
        static Map<String, Object> cast(Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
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
                throw error("unknown key \"" + key + "\"; " + type() + " takes " + String.join(", ", all.stream().sorted().toList()));
            }
        }

        /**
         * @param message what is wrong
         * @return an error that names the file and the store
         */
        public McPublishException error(String message) {
            return new McPublishException(file.getFileName() + ", \"" + name + "\": " + message);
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
            throw error("\"" + key + "\" must be a string");
        }

        /**
         * @param key  a key that must be set
         * @param hint an example value, for the error
         * @return its text
         */
        public String required(String key, String hint) {
            String s = string(key, null);
            if (s == null || s.isBlank()) throw error("\"" + key + "\" is required, such as \"" + key + "\": " + hint);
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
            throw error("\"" + key + "\" must be true or false");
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
                    else throw error("\"" + key + "\" must be an array of strings");
                }
                return out;
            }
            throw error("\"" + key + "\" must be an array of strings");
        }

        /**
         * @param key a key
         * @return its objects, which it must be an array of; empty when it is not set
         */
        public List<Map<String, Object>> objects(String key) {
            Object v = settings.get(key);
            if (v == null) return List.of();
            if (!(v instanceof List<?> l)) throw error("\"" + key + "\" must be an array of objects");
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m)) throw error("\"" + key + "\" must be an array of objects");
                out.add(cast(m));
            }
            return out;
        }

        /**
         * @param key a key
         * @return its object, or null when it is not set
         */
        public Map<String, Object> object(String key) {
            Object v = settings.get(key);
            if (v == null) return null;
            if (!(v instanceof Map<?, ?> m)) throw error("\"" + key + "\" must be an object");
            return cast(m);
        }

        /**
         * @param key     a key
         * @param def     its default
         * @param allowed the values it may have
         * @return its value, lower-cased, or the default
         */
        public String oneOf(String key, String def, String... allowed) {
            String v = string(key, def);
            if (v == null) return null;
            v = v.toLowerCase(Locale.ROOT);
            for (String a : allowed) if (a.equals(v)) return v;
            throw error("\"" + key + "\" must be one of " + String.join(", ", allowed) + ", not \"" + v + "\"");
        }
    }
}
