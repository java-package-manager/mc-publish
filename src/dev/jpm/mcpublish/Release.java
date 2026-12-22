package dev.jpm.mcpublish;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * What one module publishes: its jar and what the stores show with it.
 *
 * @param module the module's name
 * @param version the module's version, from project.jsonc
 * @param changelog the changelog in Markdown, possibly empty
 * @param file the file to upload
 * @param dir the module's folder, which paths in mc-publish.jsonc are relative to
 * @param detected the loaders and versions found in the module's dependencies and resources
 * @param jars the jar of jpm build of each module of the project, by name
 * @param tag the Git tag jpm changeset publish gives this version: the version alone in a project of one module,
 *     else {@code <module>@<version>}
 */
public record Release(
        String module,
        String version,
        String changelog,
        Path file,
        Path dir,
        Detected detected,
        Function<String, Path> jars,
        String tag) {
    /**
     * The placeholders {@link #expand(String)} fills in: {@code {version}} and {@code {module}}.
     */
    public static final List<String> PLACEHOLDERS = List.of("version", "module");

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

    /**
     * @param path a path from mc-publish.jsonc, with {@code {version}} and {@code {module}}
     * @return it resolved against the module's folder
     */
    public Path path(String path) {
        return dir.resolve(expand(path)).normalize();
    }
}
