package dev.jpm.mcpublish;

import dev.jpm.api.client.JpmClient;
import dev.jpm.api.client.JpmError;
import dev.jpm.api.client.LoadOptions;
import dev.jpm.api.json.Jsonc;
import dev.jpm.api.model.Dependency;
import dev.jpm.api.model.Module;
import dev.jpm.api.model.Project;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * {@code jpm mc-publish}: uploads the jar of {@code jpm build} to every store in mc-publish.jsonc.
 *
 * <p>jpm runs it for {@code jpm mc-publish} and on the {@code jpm publish} alias, as the {@code "extension"} block of
 * its project.jsonc declares, after {@code jpm build --bundle}. It reads the project with jpm's protocol
 * ({@code jpm api}) and publishes each module that has an mc-publish.jsonc. Every store is tried, whatever happened to
 * the ones before it; the exit code is 1 when any of them failed.
 */
public final class Main {
    /**
     * The version in project.jsonc, from the {@code BuildConfig} class jpm generates ({@code "defineClass"}).
     */
    static final String VERSION = BuildConfig.VERSION;

    static final String HELP = """
            jpm mc-publish - publish Minecraft plugins to Modrinth, Hangar, voxel.shop, CurseForge and GitHub releases

            Usage: jpm mc-publish [store...] [options]
                   jpm publish [options]      (with every other extension on the publish alias)

              store                   A store's name in mc-publish.jsonc. Without one: every store
              --module <name>         Publish only this module (repeatable); default: every module with an mc-publish.jsonc
              --dry-run               Check the configuration and show what would be uploaded, without uploading
              --file <path>           Upload this file instead of the jar of jpm build
              --changelog <text>      The changelog (default: this version's entry in CHANGELOG.md)
              --changelog-file <path> Read the changelog from this Markdown file
              --sync-only             Only sync the project pages (Modrinth's "body", Hangar's "page" and "pages")
              --check-config          Only check mc-publish.jsonc, offline and without tokens (jpm check runs it)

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

    private Main() {}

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
     * @param stores the stores named, or empty for all
     * @param modules the modules named, or empty for all
     * @param dryRun show, do not upload
     * @param file the file to upload instead of the built jar, or null
     * @param changelog the changelog given, or null
     * @param changelogFile the changelog's file given, or null
     * @param syncOnly only sync project pages
     * @param checkConfig only check the configuration
     */
    record Options(
            List<String> stores,
            List<String> modules,
            boolean dryRun,
            Path file,
            String changelog,
            Path changelogFile,
            boolean syncOnly,
            boolean checkConfig) {}

    static Options parse(List<String> args) {
        List<String> stores = new ArrayList<>(), modules = new ArrayList<>();
        boolean dry = false, syncOnly = false, checkConfig = false;
        Path file = null, changelogFile = null;
        String changelog = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            String value = a.contains("=") && a.startsWith("--") ? a.substring(a.indexOf('=') + 1) : null;
            String option = value != null ? a.substring(0, a.indexOf('=')) : a;
            switch (option) {
                case "--dry-run", "-n" -> dry = true;
                case "--sync-only" -> syncOnly = true;
                case "--check-config" -> checkConfig = true;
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
        return new Options(stores, modules, dry, file, changelog, changelogFile, syncOnly, checkConfig);
    }

    /**
     * A module to publish, with its configuration.
     *
     * @param module the module, as jpm describes it
     * @param config its mc-publish.jsonc
     */
    record Target(Module module, Config config) {}

    /**
     * The outcome of one store.
     *
     * @param module the module
     * @param store the store's name
     * @param ok whether it was published
     * @param optional whether its failure leaves the exit code alone ("optional": true)
     * @param message where it can be seen, or what went wrong
     */
    record Outcome(String module, String store, boolean ok, boolean optional, String message) {}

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
        Project project = load(jpm, dir);
        if (o.checkConfig()) return report(project, check(project, o), env.apply("JPM_CHECK_PROBLEMS"));
        List<Target> targets = targets(project, o);
        if (targets.isEmpty()) return 0;
        checkStoreNames(targets, o);

        Http http = new Http();
        Store.Context context = new Store.Context(
                http,
                env,
                new GameVersions(http, or(env.apply("MC_PUBLISH_MINECRAFT_VERSIONS"), GameVersions.MANIFEST)));
        List<Outcome> outcomes = new ArrayList<>();
        for (Target t : targets) outcomes.addAll(publish(project, t, o, context));
        return report(outcomes, o.dryRun());
    }

    /**
     * Publishes one module to its stores. A store that fails, whether its configuration is wrong or its upload is
     * refused, is reported and the next store is tried.
     */
    static List<Outcome> publish(Project project, Target t, Options o, Store.Context context) {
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
    static List<Outcome> publish(
            Release release, List<Config.StoreConfig> stores, boolean dryRun, boolean syncOnly, Store.Context context) {
        String module = release.module();
        List<Outcome> outcomes = new ArrayList<>();
        for (Config.StoreConfig s : stores) {
            boolean optional = optional(s);
            try {
                Store store = Store.of(s, context);
                if (syncOnly && !store.syncsPages()) continue;
                if (!syncOnly) store.check(release);
                if (dryRun) {
                    step(
                            "Would " + (syncOnly ? "sync" : "publish"),
                            module + " " + release.version()
                                    + (syncOnly ? "" : " (" + release.file().getFileName() + ")")
                                    + " to " + store.describe() + ":");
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
            throw new McPublishException(
                    "Nothing to sync: no store has pages (Modrinth's \"body\", Hangar's \"page\" or \"pages\")");
        long failed = outcomes.stream().filter(x -> !x.ok() && !x.optional()).count();
        if (outcomes.size() > 1 || outcomes.stream().anyMatch(x -> !x.ok())) {
            System.err.println();
            for (Outcome x : outcomes) {
                String first = x.message().lines().findFirst().orElse("");
                String state = x.ok() ? "  ok      " : x.optional() ? "  failed  " : "  FAILED  ";
                System.err.println(state + x.module() + " -> " + x.store()
                        + (!x.ok() && x.optional() ? " (optional)" : "") + ": " + first);
            }
        }
        if (failed > 0) {
            System.err.println(
                    "error: " + failed + " of " + outcomes.size() + " stores failed" + (dryRun ? " the check" : ""));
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
        for (Target t : targets)
            for (Config.StoreConfig s : t.config().stores()) known.add(s.name());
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
     * The modules with an mc-publish.jsonc: those named with --module, else all of them. A module named with --module
     * that has none is left out without a word, since {@code jpm publish --module <name>} runs every extension on the
     * alias for every module; when only such modules are named, the list is empty and there is nothing to do.
     */
    static List<Target> targets(Project project, Options o) {
        List<Target> out = configured(project, o, Config.THROW);
        if (out.isEmpty() && o.modules().isEmpty())
            throw new McPublishException("Nothing to publish: no module has an " + Config.FILE
                    + ". Add one next to project.jsonc:\n"
                    + "  { \"modrinth\": { \"project\": \"my-plugin\", \"loaders\": [\"paper\"], \"gameVersions\": "
                    + "[\"1.21.4\"] } }");
        if (o.file() != null && out.size() > 1)
            throw new McPublishException("--file uploads one file: choose its module with --module");
        return out;
    }

    /**
     * The modules with an mc-publish.jsonc, as {@link #targets} selects them, whether or not there are any.
     *
     * @param report gets each problem of the files; {@link Config#THROW} stops at the first
     */
    static List<Target> configured(Project project, Options o, Consumer<McPublishException> report) {
        List<Target> out = new ArrayList<>();
        boolean rootIsModule = false;
        for (Module m : project.modules()) {
            if (m.dir().equals(project.dir())) rootIsModule = true;
            if (!o.modules().isEmpty() && !o.modules().contains(m.name())) continue;
            Config c = Config.read(m.dir(), report);
            if (c != null) out.add(new Target(m, c));
        }
        for (String n : o.modules()) {
            if (project.modules().stream().noneMatch(m -> m.name().equals(n)))
                report.accept(new McPublishException("No module named \"" + n + "\""));
        }
        Path root = project.dir().resolve(Config.FILE);
        if (!rootIsModule && Files.isRegularFile(root)) {
            String why =
                    "it is in the workspace root, which is no module; move it next to the project.jsonc of the module "
                            + "whose jar it publishes";
            report.accept(new McPublishException(
                    root + " is in the workspace root, which is no module; "
                            + "move it next to the project.jsonc of the module whose jar it publishes",
                    root,
                    0,
                    why));
        }
        return out;
    }

    /**
     * {@code --check-config}: what is wrong with the mc-publish.jsonc of each module the publish would read, found as
     * publishing finds it (the same code reads the files and makes the stores, and {@link Store#check} looks at what
     * depends on the module), but without a build, a token or the network, and without stopping at the first problem.
     *
     * @return the problems; none when every file is valid or there is none
     */
    static List<McPublishException> check(Project project, Options o) {
        List<McPublishException> problems = new ArrayList<>();
        Options checking = new Options(List.of(), o.modules(), true, null, null, null, false, true);
        Http http = new Http();
        Store.Context context = new Store.Context(http, name -> null, new GameVersions(http, GameVersions.MANIFEST));
        for (Target t : configured(project, checking, problems::add)) {
            Release release;
            try {
                release = release(project, t, checking);
            } catch (McPublishException e) {
                problems.add(e);
                continue;
            }
            for (Config.StoreConfig s : t.config().stores()) problems.addAll(check(s, release, context));
        }
        return problems;
    }

    /**
     * The problems of one store: those of its object, then those {@link Store#check} finds on other lines, since a
     * value of the wrong type is read as if it were not set, and one mistake is not reported twice.
     */
    static List<McPublishException> check(Config.StoreConfig s, Release release, Store.Context context) {
        List<McPublishException> found = new ArrayList<>();
        int own = 0;
        try {
            Store store = Store.of(s.reporting(found::add), context);
            own = found.size();
            if (store != null) store.check(release);
        } catch (McPublishException e) {
            found.add(e);
        } catch (RuntimeException e) {
            found.add(s.error("unexpected failure: " + e));
        }
        List<McPublishException> out = new ArrayList<>(found.subList(0, own));
        Set<Integer> lines = new LinkedHashSet<>();
        for (McPublishException e : out) lines.add(e.line());
        for (McPublishException e : found.subList(own, found.size()))
            if (!lines.contains(e.line())) out.add(e);
        return out;
    }

    /**
     * Reports the problems {@link #check} found: to jpm in the file {@code JPM_CHECK_PROBLEMS} names (a JSON array of
     * {@code {severity, message, file?, line?}}, paths relative to the project), else on stderr.
     *
     * @param report the file for jpm, or null
     * @return 1 when there are problems, else 0
     */
    static int report(Project project, List<McPublishException> problems, String report) {
        boolean forJpm = report != null && !report.isBlank();
        if (forJpm) {
            try {
                Files.writeString(Path.of(report), Jsonc.write(problems(project.dir(), problems)) + "\n");
            } catch (IOException e) {
                throw new McPublishException("Cannot write " + report + ": " + e.getMessage());
            }
        } else {
            for (McPublishException p : problems) {
                String where = p.file() == null
                        ? ""
                        : relative(project.dir(), p.file()) + (p.line() > 0 ? ":" + p.line() : "") + ": ";
                System.err.println("error: " + where + p.reason());
            }
        }
        if (problems.isEmpty()) {
            step("Checked", Config.FILE);
            return 0;
        }
        if (!forJpm)
            System.err.println("error: " + problems.size() + " problem" + (problems.size() == 1 ? "" : "s")
                    + " in " + Config.FILE);
        return 1;
    }

    /**
     * The problems as {@code jpm check} reads them from {@code JPM_CHECK_PROBLEMS}.
     */
    static List<Map<String, Object>> problems(Path projectDir, List<McPublishException> problems) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (McPublishException p : problems) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("severity", "error");
            m.put("message", p.file() == null ? p.getMessage() : p.reason());
            if (p.file() != null) m.put("file", relative(projectDir, p.file()));
            if (p.file() != null && p.line() > 0) m.put("line", p.line());
            out.add(m);
        }
        return out;
    }

    private static String relative(Path dir, Path file) {
        Path abs = file.toAbsolutePath().normalize();
        Path base = dir.toAbsolutePath().normalize();
        return (abs.startsWith(base) ? base.relativize(abs) : abs).toString().replace('\\', '/');
    }

    static boolean bundle(Module m) {
        return "bundle".equals(m.packaging());
    }

    /**
     * The jar of jpm build: dist/&lt;name&gt;-&lt;version&gt;.jar, or its -bundle.jar for {@code "package": "bundle"}.
     */
    static Path jar(Module m) {
        Path jar = m.jar();
        if (!bundle(m)) return jar;
        String name = jar.getFileName().toString();
        return jar.resolveSibling(name.substring(0, name.length() - ".jar".length()) + "-bundle.jar");
    }

    static Release release(Project project, Target t, Options o) {
        Module m = t.module();
        Path file = o.file() != null ? o.file().toAbsolutePath() : jar(m);
        if (!Files.isRegularFile(file) && !o.dryRun() && !o.syncOnly())
            throw new McPublishException(file + " does not exist"
                    + (o.file() == null ? "; run `jpm build" + (bundle(m) ? " --bundle" : "") + "`" : ""));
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
        for (Dependency d : m.dependencies()) dependencies.put(d.key(), d.resolved() != null ? d.resolved() : d.spec());
        Detected detected = Detected.from(dependencies, m.folders() == null ? List.of() : m.folders().resources());
        Function<String, Path> jars = name -> {
            for (Module other : project.modules())
                if (other.name().equals(name)) return jar(other);
            throw new McPublishException("No module named \"" + name + "\" (\"module\" in " + Config.FILE + ")");
        };
        String tag = project.modules().size() == 1 ? m.version() : m.name() + "@" + m.version();
        return new Release(m.name(), m.version(), changelog.strip(), file, m.dir(), detected, jars, tag);
    }

    static Project load(String jpm, Path dir) {
        try (JpmClient client = JpmClient.start(List.of(jpm, "api"), dir, Map.of(), "jpm-mc-publish", VERSION)) {
            return client.load(dir, LoadOptions.defaults());
        } catch (JpmError e) {
            throw new McPublishException(e.getMessage());
        }
    }

    private static String or(String value, String def) {
        return value == null || value.isBlank() ? def : value;
    }
}
