package dev.jpm.mcpublish;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown to HTML, for stores that show HTML (voxel.shop): enough for changelogs, such as jpm-changeset writes them:
 * headings, paragraphs, lists, code blocks, and inline code, emphasis and links.
 */
public final class Markdown {
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^\\s*\\d+[.)]\\s+(.*)$");

    private Markdown() {}

    /**
     * @param markdown Markdown text
     * @return the same as HTML
     */
    public static String html(String markdown) {
        StringBuilder out = new StringBuilder();
        List<String> paragraph = new ArrayList<>();
        String list = null;
        boolean code = false;
        for (String line : markdown.replace("\r\n", "\n").split("\n", -1)) {
            if (line.strip().startsWith("```")) {
                flush(out, paragraph);
                list = close(out, list);
                out.append(code ? "</code></pre>\n" : "<pre><code>");
                code = !code;
                continue;
            }
            if (code) {
                out.append(escape(line)).append('\n');
                continue;
            }
            Matcher h = HEADING.matcher(line), b = BULLET.matcher(line), n = NUMBERED.matcher(line);
            if (line.isBlank()) {
                flush(out, paragraph);
                list = close(out, list);
            } else if (h.matches()) {
                flush(out, paragraph);
                list = close(out, list);
                int level = h.group(1).length();
                out.append("<h")
                        .append(level)
                        .append('>')
                        .append(inline(h.group(2).strip()))
                        .append("</h")
                        .append(level)
                        .append(">\n");
            } else if (b.matches() || n.matches()) {
                flush(out, paragraph);
                String kind = b.matches() ? "ul" : "ol";
                if (!kind.equals(list)) {
                    close(out, list);
                    out.append('<').append(kind).append(">\n");
                    list = kind;
                }
                out.append("<li>").append(inline((b.matches() ? b : n).group(1).strip())).append("</li>\n");
            } else if (list != null && line.startsWith(" ")) {
                int end = out.lastIndexOf("</li>");
                out.insert(end, " " + inline(line.strip()));
            } else {
                list = close(out, list);
                paragraph.add(line.strip());
            }
        }
        flush(out, paragraph);
        close(out, list);
        if (code) out.append("</code></pre>\n");
        return out.toString().strip();
    }

    private static void flush(StringBuilder out, List<String> paragraph) {
        if (paragraph.isEmpty()) return;
        out.append("<p>").append(inline(String.join(" ", paragraph))).append("</p>\n");
        paragraph.clear();
    }

    private static String close(StringBuilder out, String list) {
        if (list != null) out.append("</").append(list).append(">\n");
        return null;
    }

    /**
     * @param text one line of Markdown
     * @return it as HTML: inline code, bold, italics and links
     */
    static String inline(String text) {
        StringBuilder out = new StringBuilder();
        String[] parts = text.split("`", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i % 2 == 1 && i < parts.length - 1) {
                out.append("<code>").append(escape(parts[i])).append("</code>");
            } else {
                String s = escape(i % 2 == 1 ? "`" + parts[i] : parts[i]);
                s = s.replaceAll("\\[([^]]+)]\\(([^)\\s]+)\\)", "<a href=\"$2\">$1</a>");
                s = s.replaceAll("\\*\\*([^*]+)\\*\\*", "<strong>$1</strong>");
                s = s.replaceAll("__([^_]+)__", "<strong>$1</strong>");
                s = s.replaceAll("(?<![*\\w])\\*([^*]+)\\*(?![*\\w])", "<em>$1</em>");
                s = s.replaceAll("(?<![_\\w])_([^_]+)_(?![_\\w])", "<em>$1</em>");
                out.append(s);
            }
        }
        return out.toString();
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
