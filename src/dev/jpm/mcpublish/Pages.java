package dev.jpm.mcpublish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * The text of a project page synced to a store, such as the README: without the parts between
 * {@code <!-- <type>_exclude.start -->} and {@code <!-- <type>_exclude.end -->} (Minotaur's
 * {@code modrinth_exclude} markers, {@code hangar_exclude} for Hangar), or {@code store_exclude} for every store.
 */
public final class Pages {
    private Pages() {}

    /**
     * @param file the Markdown file
     * @param store the store type, as in its markers
     * @return its text for that store
     */
    public static String read(Path file, String store) {
        if (!Files.isRegularFile(file)) throw new McPublishException(file + " does not exist");
        try {
            return strip(Files.readString(file), store);
        } catch (IOException e) {
            throw new McPublishException("Cannot read " + file + ": " + e.getMessage());
        }
    }

    /**
     * @param text Markdown
     * @param store the store type, as in its markers
     * @return the text without the parts excluded for that store
     */
    public static String strip(String text, String store) {
        for (String marker : new String[] {store, "store"}) {
            String m = Pattern.quote(marker);
            text = text.replaceAll(
                    "(?s)<!--\\s*" + m + "_exclude\\.start\\s*-->.*?<!--\\s*" + m + "_exclude\\.end\\s*-->\\n?", "");
        }
        return text.strip() + "\n";
    }
}
