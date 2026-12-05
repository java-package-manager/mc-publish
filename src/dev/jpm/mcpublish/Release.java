package dev.jpm.mcpublish;

import java.nio.file.Path;
import java.util.Locale;

/**
 * What one module publishes: its jar and what the stores show with it.
 *
 * @param module    the module's name
 * @param version   the module's version, from project.jsonc
 * @param changelog the changelog in Markdown, possibly empty
 * @param file      the file to upload
 */
public record Release(String module, String version, String changelog, Path file) {
    /**
     * The kind of release its version suggests: {@code alpha} for snapshots and alphas, {@code beta} for betas,
     * release candidates and pre-releases, else {@code release}.
     *
     * @return alpha, beta or release
     */
    public String channel() {
        String v = version.toLowerCase(Locale.ROOT);
        if (v.contains("snapshot") || v.contains("alpha") || v.contains("dev")) return "alpha";
        if (v.contains("beta") || v.contains("-rc") || v.contains("pre")) return "beta";
        return "release";
    }

    /**
     * Fills in a title or tag template: {@code {version}} and {@code {module}}.
     *
     * @param template the template
     * @return the template with its placeholders replaced
     */
    public String expand(String template) {
        return template.replace("{version}", version).replace("{module}", module);
    }
}
