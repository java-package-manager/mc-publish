package dev.jpm.mcpublish;

import dev.jpm.api.client.JpmClient;
import dev.jpm.api.client.JpmError;
import dev.jpm.api.client.LoadOptions;
import dev.jpm.api.json.Jsonc;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * {@code jpm mc-publish}: uploads the jar of {@code jpm build} to every store in mc-publish.jsonc.
 *
 * <p>jpm runs it as an extension (any unknown command {@code jpm foo} runs {@code jpm-foo}). It reads the project with
 * jpm's protocol ({@code jpm api}), builds it, and publishes each module that has an mc-publish.jsonc. Every store is
 * tried, whatever happened to the ones before it; the exit code is 1 when any of them failed.
 */
public final class Main {
    /**
     * The version in project.jsonc, from the {@code BuildConfig} class jpm generates ({@code "defineClass"}).
     */
    static final String VERSION = BuildConfig.VERSION;

    static final String HELP = """
            jpm mc-publish - publish Minecraft plugins to Modrinth, Hangar, voxel.shop, CurseForge and GitHub releases

            Usage: jpm mc-publish [store...] [options]

              store                   A store's name in mc-publish.jsonc. Without one: every store
              --module <name>         Publish only this module (repeatable); default: every module with an mc-publish.jsonc
              --dry-run               Check the configuration and show what would be uploaded, without uploading
              --no-build              Use the jar already in dist/
              --bundle                Upload the bundle jar of jpm build --bundle (default for "package": "bundle")
              --file <path>           Upload this file instead of the jar of jpm build
              --changelog <text>      The changelog (default: this version's entry in CHANGELOG.md)
              --changelog-file <path> Read the changelog from this Markdown file
              --sync-only             Only sync the project pages (Modrinth's "body", Hangar's "page" and "pages")

            Configuration: mc-publish.jsonc next to the module's project.jsonc, one object for each store:
              {
                "modrinth":   { "project": "my-plugin", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
                "hangar":     { "project": "MyPlugin", "platforms": { "paper": ["1.21-1.21.4"] } },
                "voxelshop":  { "resource": "1234" },
                "curseforge": { "project": "123456", "gameVersions": ["1.21.4"] },
                "github":     { }
              }
              A store's type is its "type", else its name. Every store also takes "enabled", "name" (the version's
              title; {version} and {module} are filled in), "optional" (its failure does not fail the run), "changelog",
              "token" and "api". Loaders and versions that are not given come from the API the module compiles against
              (paper-api, velocity-api, …) and from its plugin.yml, paper-plugin.yml or velocity-plugin.json.

            Tokens (environment): MC_PUBLISH_<STORE>_TOKEN for the store of that name, or the variable named in its
            "token", or MODRINTH_TOKEN, HANGAR_KEY, VOXELSHOP_KEY, CURSEFORGE_TOKEN, GITHUB_TOKEN.
            """;

    private Main() {
    }

    static void step(String verb, String msg) {
        System.err.println(String.format("%12s", verb) + " " + msg);
    }

    /**
     * Runs the command and exits with its code.
     *
     * @param argv the arguments after {@code jpm mc-publish}
     */
    public static void main(String[] argv) {
        int code;
        try {
            code = run(new ArrayList<>(Arrays.asList(argv)), System::getenv);
        } catch (McPublishException e) {
            System.err.println("error: " + e.getMessage());
            code = 1;
        } catch (RuntimeException e) {
            System.err.println("error: unexpected failure: " + e);
            if (System.getenv("JPM_VERBOSE") != null) e.printStackTrace(System.err);
            code = 70;
        }
        System.exit(code);
    }

    /**
     * The options of one run.
     *
     * @param stores        the stores named, or empty for all
     * @param modules       the modules named, or empty for all
     * @param dryRun        show, do not upload
     * @param build         run jpm build first
     * @param bundle        upload the bundle jar; null for the module's "package"
     * @param file          the file to upload instead of the built jar, or null
     * @param changelog     the changelog given, or null
     * @param changelogFile the changelog's file given, or null
     * @param syncOnly      only sync project pages
     */
    record Options(List<String> stores, List<String> modules, boolean dryRun, boolean build, Boolean bundle, Path file,
                   String changelog, Path changelogFile, boolean syncOnly) {
    }

    static Options parse(List<String> args) {
        List<String> stores = new ArrayList<>(), modules = new ArrayList<>();
        boolean dry = false, build = true, syncOnly = false;
        Boolean bundle = null;
        Path file = null, changelogFile = null;
        String changelog = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            String value = a.contains("=") && a.startsWith("--") ? a.substring(a.indexOf('=') + 1) : null;
            String option = value != null ? a.substring(0, a.indexOf('=')) : a;
            switch (option) {
                case "--dry-run", "-n" -> dry = true;
                case "--no-build" -> build = false;
                case "--sync-only" -> syncOnly = true;
                case "--bundle" -> bundle = true;
                case "--no-bundle" -> bundle = false;
                case "--module", "-m", "--file", "--changelog", "--changelog-file" -> {
                    if (value == null) {
                        if (i + 1 >= args.size()) throw new McPublishException(option + " needs a value");
                        value = args.get(++i);
                    }
                    switch (option) {
                        case "--file" -> file = Path.of(value);
                        case "--changelog" -> changelog = value;
                        case "--changelog-file" -> changelogFile = Path.of(value);
                        default -> modules.add(value);
                    }
                }
                default -> {
                    if (a.startsWith("-"))
                        throw new McPublishException("Unknown option " + a + ". Run `jpm mc-publish --help`.");
                    stores.add(a);
                }
            }
        }
        if (changelog != null && changelogFile != null)
            throw new McPublishException("Give --changelog or --changelog-file, not both");
        return new Options(stores, modules, dry, build, bundle, file, changelog, changelogFile, syncOnly);
    }

    /**
     * A module to publish, with its configuration.
     *
     * @param module the module, as jpm describes it
     * @param config its mc-publish.jsonc
     */
    record Target(dev.jpm.api.model.Module module, Config config) {
    }

    /**
     * The outcome of one store.
     *
     * @param module   the module
     * @param store    the store's name
     * @param ok       whether it was published
     * @param optional whether its failure leaves the exit code alone ("optional": true)
     * @param message  where it can be seen, or what went wrong
     */
    record Outcome(String module, String store, boolean ok, boolean optional, String message) {
    }

    static int run(List<String> args, UnaryOperator<String> env) {
        if (args.contains("--help") || args.contains("-h") || args.contains("help")) {
            System.out.print(HELP);
            return 0;
        }
        if (args.contains("--version")) {
            System.out.println("jpm-mc-publish " + VERSION);
            return 0;
        }
        Options o = parse(args);
        Path dir = Path.of(or(env.apply("JPM_PROJECT_DIR"), Path.of("").toAbsolutePath().toString()));
        String jpm = or(env.apply("JPM_EXE"), "jpm");
        dev.jpm.api.model.Project project = load(jpm, dir);
        List<Target> targets = targets(project, o);
        checkStoreNames(targets, o);

        if (o.build() && !o.syncOnly() && !o.dryRun()) {
            boolean bundle = project.modules().stream().anyMatch(m -> bundle(m, o));
            List<String> cmd = bundle ? List.of(jpm, "build", "--bundle") : List.of(jpm, "build");
            step("Building", "with jpm " + String.join(" ", cmd.subList(1, cmd.size())));
            build(dir, cmd);
        }

        Http http = new Http();
        Store.Context context = new Store.Context(http, env, new GameVersions(http, or(env.apply("MC_PUBLISH_MINECRAFT_VERSIONS"), GameVersions.MANIFEST)));
        List<Outcome> outcomes = new ArrayList<>();
        for (Target t : targets) outcomes.addAll(publish(project, t, o, context));
        return report(outcomes, o.dryRun());
    }

    /**
     * Publishes one module to its stores. A store that fails, whether its configuration is wrong or its upload is
     * refused, is reported and the next store is tried.
     */
    static List<Outcome> publish(dev.jpm.api.model.Project project, Target t, Options o, Store.Context context) {
        String module = t.module().name();
        Release release;
        try {
            release = release(project, t, o);
        } catch (McPublishException e) {
            List<Outcome> outcomes = new ArrayList<>();
            for (Config.StoreConfig s : selected(t.config(), o))
                outcomes.add(new Outcome(module, s.name(), false, optional(s), e.getMessage()));
            return outcomes;
        }
        return publish(release, selected(t.config(), o), o.dryRun(), o.syncOnly(), context);
    }

    private static boolean optional(Config.StoreConfig s) {
        return Boolean.TRUE.equals(s.settings().get("optional"));
    }

    /**
     * Publishes a release to stores, each whatever happened to the ones before it. With {@code syncOnly}, only the
     * stores that sync pages run, and they only sync them.
     */
    static List<Outcome> publish(Release release, List<Config.StoreConfig> stores, boolean dryRun, boolean syncOnly,
                                 Store.Context context) {
        String module = release.module();
        List<Outcome> outcomes = new ArrayList<>();
        for (Config.StoreConfig s : stores) {
            boolean optional = optional(s);
            try {
                Store store = Store.of(s, context);
                if (syncOnly && !store.syncsPages()) continue;
                if (dryRun) {
                    step("Would " + (syncOnly ? "sync" : "publish"), module + " " + release.version()
                            + (syncOnly ? "" : " (" + release.file().getFileName() + ")") + " to " + store.describe() + ":");
                    System.out.println(indent(Jsonc.write(store.preview(release))));
                    try {
                        store.token();
                    } catch (McPublishException e) {
                        step("Note", e.getMessage());
                    }
                    outcomes.add(new Outcome(module, s.name(), true, optional, "checked"));
                } else if (syncOnly) {
                    String what = store.syncPages(release);
                    step("Synced", s.name() + ": " + what);
                    outcomes.add(new Outcome(module, s.name(), true, optional, what));
                } else {
                    step("Publishing", module + " " + release.version() + " to " + store.describe());
                    String where = store.publish(release);
                    step("Published", s.name() + ": " + where);
                    outcomes.add(new Outcome(module, s.name(), true, optional, where));
                }
            } catch (McPublishException e) {
                step("Failed", s.name() + (optional ? " (optional)" : "") + ": " + e.getMessage());
                outcomes.add(new Outcome(module, s.name(), false, optional, e.getMessage()));
            } catch (RuntimeException e) {
                step("Failed", s.name() + (optional ? " (optional)" : "") + ": unexpected failure: " + e);
                if (context.env().apply("JPM_VERBOSE") != null) e.printStackTrace(System.err);
                outcomes.add(new Outcome(module, s.name(), false, optional, "unexpected failure: " + e));
            }
        }
        return outcomes;
    }

    static int report(List<Outcome> outcomes, boolean dryRun) {
        if (outcomes.isEmpty())
            throw new McPublishException("Nothing to sync: no store has pages (Modrinth's \"body\", Hangar's \"page\" or \"pages\")");
        long failed = outcomes.stream().filter(x -> !x.ok() && !x.optional()).count();
        if (outcomes.size() > 1 || outcomes.stream().anyMatch(x -> !x.ok())) {
            System.err.println();
            for (Outcome x : outcomes) {
                String first = x.message().lines().findFirst().orElse("");
                String state = x.ok() ? "  ok      " : x.optional() ? "  failed  " : "  FAILED  ";
                System.err.println(state + x.module() + " -> " + x.store() + (!x.ok() && x.optional() ? " (optional)" : "") + ": " + first);
            }
        }
        if (failed > 0) {
            System.err.println("error: " + failed + " of " + outcomes.size() + " stores failed" + (dryRun ? " the check" : ""));
            return 1;
        }
        if (dryRun) step("Dry run", "nothing uploaded");
        return 0;
    }

    private static String indent(String s) {
        return s.lines().map(l -> "    " + l).reduce((a, b) -> a + "\n" + b).orElse("");
    }

    /**
     * The stores of a configuration this run publishes to: those named, else every enabled one.
     */
    static List<Config.StoreConfig> selected(Config config, Options o) {
        if (o.stores().isEmpty()) return config.stores().stream().filter(Config.StoreConfig::enabled).toList();
        return config.stores().stream().filter(s -> o.stores().contains(s.name())).toList();
    }

    private static void checkStoreNames(List<Target> targets, Options o) {
        Set<String> known = new LinkedHashSet<>();
        for (Target t : targets) for (Config.StoreConfig s : t.config().stores()) known.add(s.name());
        for (String s : o.stores()) {
            if (!known.contains(s))
                throw new McPublishException("No store named \"" + s + "\" in " + Config.FILE
                        + (known.isEmpty() ? "" : "; configured: " + String.join(", ", known)));
        }
        boolean any = targets.stream().anyMatch(t -> !selected(t.config(), o).isEmpty());
        if (!any)
            throw new McPublishException("No store to publish to: every store in " + Config.FILE + " is disabled");
    }

    /**
     * The modules with an mc-publish.jsonc: those named with --module, else all of them.
     */
    static List<Target> targets(dev.jpm.api.model.Project project, Options o) {
        List<Target> out = new ArrayList<>();
        boolean rootIsModule = false;
        for (dev.jpm.api.model.Module m : project.modules()) {
            if (m.dir().equals(project.dir())) rootIsModule = true;
            if (!o.modules().isEmpty() && !o.modules().contains(m.name())) continue;
            Config c = Config.read(m.dir());
            if (c != null) out.add(new Target(m, c));
            else if (o.modules().contains(m.name()))
                throw new McPublishException(m.name() + " has no " + Config.FILE + " in " + m.dir());
        }
        for (String n : o.modules()) {
            if (project.modules().stream().noneMatch(m -> m.name().equals(n)))
                throw new McPublishException("No module named \"" + n + "\"");
        }
        if (!rootIsModule && Files.isRegularFile(project.dir().resolve(Config.FILE)))
            throw new McPublishException(project.dir().resolve(Config.FILE) + " is in the workspace root, which is no module; "
                    + "move it next to the project.jsonc of the module whose jar it publishes");
        if (out.isEmpty())
            throw new McPublishException("Nothing to publish: no module has an " + Config.FILE + ". Add one next to project.jsonc:\n"
                    + "  { \"modrinth\": { \"project\": \"my-plugin\", \"loaders\": [\"paper\"], \"gameVersions\": [\"1.21.4\"] } }");
        if (o.file() != null && out.size() > 1)
            throw new McPublishException("--file uploads one file: choose its module with --module");
        return out;
    }

    static boolean bundle(dev.jpm.api.model.Module m, Options o) {
        return o.bundle() != null ? o.bundle() : "bundle".equals(m.packaging());
    }

    /**
     * The jar of jpm build: dist/&lt;name&gt;-&lt;version&gt;.jar, or its -bundle.jar.
     */
    static Path jar(dev.jpm.api.model.Module m, Options o) {
        if (o.file() != null) return o.file().toAbsolutePath();
        Path jar = m.jar();
        if (!bundle(m, o)) return jar;
        String name = jar.getFileName().toString();
        return jar.resolveSibling(name.substring(0, name.length() - ".jar".length()) + "-bundle.jar");
    }

    static Release release(dev.jpm.api.model.Project project, Target t, Options o) {
        dev.jpm.api.model.Module m = t.module();
        Path file = jar(m, o);
        if (!Files.isRegularFile(file) && !o.dryRun() && !o.syncOnly())
            throw new McPublishException(file + " does not exist" + (o.file() == null ? "; run `jpm build" + (bundle(m, o) ? " --bundle" : "") + "` (or drop --no-build)" : ""));
        String changelog = o.changelog();
        if (changelog == null && o.changelogFile() != null) {
            try {
                changelog = Files.readString(o.changelogFile());
            } catch (IOException e) {
                throw new McPublishException("Cannot read " + o.changelogFile() + ": " + e.getMessage());
            }
        }
        if (changelog == null) changelog = Changelog.entry(m.dir().resolve("CHANGELOG.md"), m.version());
        if (changelog == null) changelog = "";
        Map<String, String> dependencies = new LinkedHashMap<>();
        for (dev.jpm.api.model.Dependency d : m.dependencies())
            dependencies.put(d.key(), d.resolved() != null ? d.resolved() : d.spec());
        Detected detected = Detected.from(dependencies, m.folders() == null ? List.of() : m.folders().resources());
        Options built = new Options(List.of(), List.of(), false, true, o.bundle(), null, null, null, false);
        Function<String, Path> jars = name -> {
            for (dev.jpm.api.model.Module other : project.modules())
                if (other.name().equals(name)) return jar(other, built);
            throw new McPublishException("No module named \"" + name + "\" (\"module\" in " + Config.FILE + ")");
        };
        return new Release(m.name(), m.version(), changelog.strip(), file, m.dir(), detected, jars);
    }

    static dev.jpm.api.model.Project load(String jpm, Path dir) {
        try (JpmClient client = JpmClient.start(List.of(jpm, "api"), dir, Map.of(), "jpm-mc-publish", VERSION)) {
            return client.load(dir, LoadOptions.defaults());
        } catch (JpmError e) {
            throw new McPublishException(e.getMessage());
        }
    }

    private static void build(Path dir, List<String> cmd) {
        try {
            Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
            String output;
            try (InputStream in = p.getInputStream()) {
                output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            if (p.waitFor() != 0)
                throw new McPublishException("jpm " + String.join(" ", cmd.subList(1, cmd.size())) + " failed:\n" + output.strip());
        } catch (IOException e) {
            throw new McPublishException("Cannot run " + cmd.getFirst() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McPublishException("Interrupted");
        }
    }

    private static String or(String value, String def) {
        return value == null || value.isBlank() ? def : value;
    }
}
