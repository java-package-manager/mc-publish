package dev.jpm.mcpublish;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version's entry in a CHANGELOG.md, as jpm-changeset writes it: the text under {@code ## <version>} up to the next
 * heading of that level.
 */
public final class Changelog {
    private Changelog() {}

    /**
     * @param file a CHANGELOG.md
     * @param version the version
     * @return the version's entry, or null when the file or the entry is missing
     */
    public static String entry(Path file, String version) {
        if (!Files.isRegularFile(file)) return null;
        try {
            return entry(Files.readString(file), version);
        } catch (IOException e) {
            throw new McPublishException("Cannot read " + file + ": " + e.getMessage());
        }
    }

    /**
     * @param markdown the changelog's text
     * @param version the version
     * @return the version's entry, or null when there is none
     */
    public static String entry(String markdown, String version) {
        Pattern heading =
                Pattern.compile("^##[ \\t]+\\[?v?" + Pattern.quote(version) + "]?(?=[ \\t]|$).*$", Pattern.MULTILINE);
        Matcher m = heading.matcher(markdown);
        if (!m.find()) return null;
        String rest = markdown.substring(m.end());
        Matcher next = Pattern.compile("^##[ \\t]", Pattern.MULTILINE).matcher(rest);
        String body = next.find() ? rest.substring(0, next.start()) : rest;
        return body.strip();
    }
}
