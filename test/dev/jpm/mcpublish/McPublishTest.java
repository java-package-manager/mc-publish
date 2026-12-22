package dev.jpm.mcpublish;

import com.sun.net.httpserver.HttpServer;
import dev.jpm.api.json.Jsonc;
import dev.jpm.api.model.Module;
import dev.jpm.api.model.Project;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("unchecked")
class McPublishTest {
    record Call(String method, String path, Map<String, List<String>> headers, String body) {}

    interface Handler {
        Object[] handle(Call call);
    }

    HttpServer server;
    String url;
    final List<Call> calls = Collections.synchronizedList(new ArrayList<>());
    final Map<String, Handler> routes = new HashMap<>();
    final Map<String, String> env = new HashMap<>();

    @TempDir
    Path dir;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            String path = exchange.getRequestURI().getPath();
            String query = exchange.getRequestURI().getRawQuery();
            Call call = new Call(
                    exchange.getRequestMethod(),
                    path + (query == null ? "" : "?" + query),
                    exchange.getRequestHeaders(),
                    body);
            calls.add(call);
            Handler h = routes.get(exchange.getRequestMethod() + " " + path);
            Object[] answer = h == null ? new Object[] {404, "{\"error\": \"no route\"}"} : h.handle(call);
            byte[] bytes = String.valueOf(answer[1]).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders((int) answer[0], bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        routes.put("GET /mojang", c -> new Object[] {
            200,
            """
                    { "latest": { "release": "1.21.4", "snapshot": "25w02a" },
                      "versions": [
                        { "id": "25w02a", "type": "snapshot" }, { "id": "1.21.4", "type": "release" },
                        { "id": "1.21.3", "type": "release" }, { "id": "1.21.2", "type": "release" },
                        { "id": "1.21.1", "type": "release" }, { "id": "1.21", "type": "release" },
                        { "id": "1.20.6", "type": "release" } ] }"""
        });
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    Store.Context context() {
        Http http = new Http();
        return new Store.Context(http, env::get, new GameVersions(http, url + "/mojang"));
    }

    Release release(String version) throws IOException {
        Path jar = dir.resolve("plugin-" + version + ".jar");
        Files.write(jar, "PK-jar-bytes".getBytes(StandardCharsets.UTF_8));
        return release(version, Detected.NONE);
    }

    Release release(String version, Detected detected) throws IOException {
        Path jar = dir.resolve("plugin-" + version + ".jar");
        if (!Files.exists(jar)) Files.write(jar, "PK-jar-bytes".getBytes(StandardCharsets.UTF_8));
        return new Release(
                "plugin",
                version,
                "### Patch Changes\n\n- Fix `a` bug",
                jar,
                dir,
                detected,
                name -> dir.resolve(name + ".jar"),
                "plugin@" + version);
    }

    Config config(String jsonc) {
        return Config.parse(dir.resolve(Config.FILE), jsonc.replace("$URL", url));
    }

    static Object[] ok(String json) {
        return new Object[] {200, json};
    }

    Call only(String method, String path) {
        List<Call> found = calls.stream()
                .filter(c -> c.method().equals(method) && c.path().startsWith(path))
                .toList();
        assertEquals(1, found.size(), method + " " + path + " in " + calls);
        return found.getFirst();
    }

    @Test
    void aFailingStoreDoesNotStopTheOthers() throws IOException {
        env.put("MODRINTH_TOKEN", "mr");
        env.put("VOXELSHOP_KEY", "vs");
        routes.put("GET /modrinth/v2/project/p", c -> ok("{ \"id\": \"PID\" }"));
        routes.put("POST /modrinth/v2/version", c -> new Object[] {500, "{\"error\": \"down\"}"});
        routes.put(
                "POST /voxel/doPostUpdate",
                c -> ok("{ \"response\": { \"upload\": { \"url\": \"" + url + "/voxel/put\" } } }"));
        routes.put("PUT /voxel/put", c -> ok(""));
        Config c = config("""
                {
                  "modrinth": { "api": "$URL/modrinth", "project": "p", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
                  "hangar": { "project": "broken-no-versions" },
                  "unknown-store": { "project": "x" },
                  "voxelshop": { "api": "$URL/voxel", "resource": "42" }
                }""");
        List<Main.Outcome> outcomes = Main.publish(release("1.0.0"), c.stores(), false, false, context());
        assertEquals(
                List.of("modrinth", "hangar", "unknown-store", "voxelshop"),
                outcomes.stream().map(Main.Outcome::store).toList());
        assertEquals(List.of(false, false, false, true), outcomes.stream().map(Main.Outcome::ok).toList());
        assertTrue(outcomes.getFirst().message().contains("HTTP 500"), outcomes.getFirst().message());
        assertTrue(outcomes.get(2).message().contains("unknown store type"), outcomes.get(2).message());
        only("PUT", "/voxel/put");
        assertEquals(1, Main.report(outcomes, false));
    }

    @Test
    void modrinthCreatesAVersionWithTheJar() throws IOException {
        env.put("MC_PUBLISH_MODRINTH_TOKEN", "secret");
        routes.put("GET /modrinth/v2/project/my-plugin", c -> ok("{ \"id\": \"PID\" }"));
        routes.put("GET /modrinth/v2/project/luckperms", c -> ok("{ \"id\": \"LP\" }"));
        routes.put("POST /modrinth/v2/version", c -> ok("{ \"id\": \"abc\", \"project_id\": \"PID\" }"));
        Config c = config("""
                { "modrinth": { "api": "$URL/modrinth", "project": "my-plugin", "loaders": ["paper", "folia"],
                                "gameVersions": ["1.21.x", "1.20.6"], "name": "My Plugin {version}",
                                "dependencies": [{ "project": "luckperms", "type": "optional" }] } }""");
        List<Main.Outcome> out = Main.publish(release("2.0.0-beta.1"), c.stores(), false, false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("https://modrinth.com/project/PID/version/abc", out.getFirst().message());
        Call call = only("POST", "/modrinth/v2/version");
        assertEquals("secret", call.headers().get("Authorization").getFirst());
        assertTrue(call.headers().get("User-Agent").getFirst().startsWith("java-package-manager/mc-publish/"));
        Map<String, Object> data = (Map<String, Object>) Jsonc.parse(part(call.body(), "data"));
        assertEquals("PID", data.get("project_id"));
        assertEquals("My Plugin 2.0.0-beta.1", data.get("name"));
        assertEquals("2.0.0-beta.1", data.get("version_number"));
        assertEquals("beta", data.get("version_type"));
        assertEquals(List.of("1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.20.6"), data.get("game_versions"));
        assertEquals(List.of("paper", "folia"), data.get("loaders"));
        assertEquals("### Patch Changes\n\n- Fix `a` bug", data.get("changelog"));
        assertEquals(List.of(Map.of("project_id", "LP", "dependency_type", "optional")), data.get("dependencies"));
        assertEquals("PK-jar-bytes", part(call.body(), "file"));
        assertTrue(call.body().contains("filename=\"plugin-2.0.0-beta.1.jar\""));
    }

    @Test
    void hangarAuthenticatesThenUploads() throws IOException {
        env.put("HANGAR_KEY", "key/with+chars");
        routes.put("POST /hangar/authenticate", c -> ok("{ \"token\": \"jwt\", \"expiresIn\": 1000 }"));
        routes.put(
                "GET /hangar/internal/channels/MyPlugin",
                c -> ok("[{ \"name\": \"Release\", \"flags\": [\"FROZEN\"] }]"));
        routes.put(
                "POST /hangar/projects/MyPlugin/upload",
                c -> ok("{ \"url\": \"https://hangar.papermc.io/me/MyPlugin/versions/1.0.0\" }"));
        routes.put("GET /hangar/platforms/PAPER/versions", c -> ok("""
                [{ "version": "26.1", "subVersions": [] }, { "version": "1.21", "subVersions": ["1.21.11", "1.21.4"] }]"""));
        Config c = config("""
                { "hangar": { "api": "$URL/hangar", "project": "MyPlugin",
                              "platforms": { "paper": ["1.20.6..latest"], "velocity": ["3.4"] },
                              "dependencies": [{ "name": "Vault", "required": false }] } }""");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("/hangar/authenticate?apiKey=key%2Fwith%2Bchars", only("POST", "/hangar/authenticate").path());
        Call upload = only("POST", "/hangar/projects/MyPlugin/upload");
        assertEquals("jwt", upload.headers().get("Authorization").getFirst());
        Map<String, Object> v = (Map<String, Object>) Jsonc.parse(part(upload.body(), "versionUpload"));
        assertEquals("1.0.0", v.get("version"));
        assertEquals("Release", v.get("channel"));

        assertEquals(
                Map.of("PAPER", List.of("1.20.6-26.1"), "VELOCITY", List.of("3.4")), v.get("platformDependencies"));
        assertEquals(List.of(Map.of("platforms", List.of("PAPER", "VELOCITY"))), v.get("files"));
        Map<String, Object> deps = (Map<String, Object>) v.get("pluginDependencies");
        assertEquals(List.of(Map.of("name", "Vault", "required", false)), deps.get("PAPER"));
        assertEquals("PK-jar-bytes", part(upload.body(), "files"));
    }

    @Test
    void voxelShopPostsAnUpdateInHtmlThenPutsTheFile() throws IOException {
        env.put("POLYMART_KEY", "old-key");
        routes.put(
                "POST /voxel/doPostUpdate",
                c -> ok("{ \"response\": { \"upload\": { \"url\": \"" + url + "/voxel/put\" } } }"));
        routes.put("PUT /voxel/put", c -> new Object[] {204, ""});
        Config c = config("{ \"voxelshop\": { \"api\": \"$URL/voxel\", \"resource\": 42 } }");
        List<Main.Outcome> out = Main.publish(release("1.1.0-SNAPSHOT"), c.stores(), false, false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        Map<String, Object> body = (Map<String, Object>) Jsonc.parse(only("POST", "/voxel/doPostUpdate").body());
        assertEquals("old-key", body.get("api_key"));
        assertEquals("42", body.get("product"));
        assertEquals("snapshot", body.get("tag"));
        assertEquals("plugin-1.1.0-SNAPSHOT.jar", body.get("file_name"));
        assertEquals(
                "<h3>Patch Changes</h3>\n<ul>\n<li>Fix <code>a</code> bug</li>\n</ul>", body.get("update_description"));
        assertEquals("PK-jar-bytes", part(only("PUT", "/voxel/put").body(), "file"));
    }

    @Test
    void curseForgeResolvesVersionNamesToIds() throws IOException {
        env.put("CURSEFORGE_TOKEN", "cf");
        routes.put("GET /cf/api/game/version-types", c -> ok("""
                [ { "id": 1, "slug": "minecraft-1-21" }, { "id": 2, "slug": "modloader" }, { "id": 3, "slug": "java" } ]"""));
        routes.put("GET /cf/api/game/versions", c -> ok("""
                [ { "id": 100, "gameVersionTypeID": 1, "name": "1.21.4" }, { "id": 101, "gameVersionTypeID": 1, "name": "1.21.3" },
                  { "id": 200, "gameVersionTypeID": 2, "name": "Paper" }, { "id": 300, "gameVersionTypeID": 3, "name": "Java 21" } ]"""));
        routes.put("POST /cf/api/projects/123/upload-file", c -> ok("{ \"id\": 9 }"));
        Config c = config("""
                { "curseforge": { "api": "$URL/cf", "project": 123, "gameVersions": ["1.21.3..1.21.4"], "loaders": ["paper"], "java": 21,
                                  "relations": [{ "slug": "vault" }] } }""");
        List<Main.Outcome> out = Main.publish(release("3.0.0"), c.stores(), false, false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        Call upload = only("POST", "/cf/api/projects/123/upload-file");
        assertEquals("cf", upload.headers().get("X-api-token").getFirst());
        Map<String, Object> m = (Map<String, Object>) Jsonc.parse(part(upload.body(), "metadata"));
        assertEquals(
                List.of("101", "100", "200", "300"),
                ((List<Object>) m.get("gameVersions")).stream().map(String::valueOf).toList());
        assertEquals("release", m.get("releaseType"));
        assertEquals("markdown", m.get("changelogType"));
        assertEquals(
                Map.of("projects", List.of(Map.of("slug", "vault", "type", "requiredDependency"))), m.get("relations"));
    }

    @Test
    void curseForgeNamesAVersionItDoesNotKnow() throws IOException {
        env.put("CURSEFORGE_TOKEN", "cf");
        routes.put("GET /cf/api/game/version-types", c -> ok("[ { \"id\": 1, \"slug\": \"minecraft-1-21\" } ]"));
        routes.put("GET /cf/api/game/versions", c -> ok("[]"));
        Config c = config(
                "{ \"curseforge\": { \"api\": \"$URL/cf\", \"project\": \"123\", \"gameVersions\": [\"1.21.4\"] } }");
        Main.Outcome out = Main.publish(release("3.0.0"), c.stores(), false, false, context()).getFirst();
        assertFalse(out.ok());
        assertTrue(out.message().contains("no minecraft/bukkit version named \"1.21.4\""), out.message());
    }

    @Test
    void gitHubCreatesTheReleaseAndAttachesTheJar() throws IOException {
        env.put("GITHUB_TOKEN", "gh");
        env.put("GITHUB_REPOSITORY", "me/plugin");
        env.put("GITHUB_SHA", "abc123");
        routes.put("POST /gh/repos/me/plugin/releases", c -> new Object[] {
            201,
            "{ \"upload_url\": \"" + url
                    + "/up/assets{?name,label}\", \"html_url\": \"https://github.com/me/plugin/releases/tag/1.0.0\" }"
        });
        routes.put("POST /up/assets", c -> new Object[] {201, "{}"});
        Config c = config("{ \"github\": { \"api\": \"$URL/gh\" } }");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("https://github.com/me/plugin/releases/tag/1.0.0", out.getFirst().message());
        only("GET", "/gh/repos/me/plugin/releases/tags/plugin@1.0.0");
        Map<String, Object> created =
                (Map<String, Object>) Jsonc.parse(only("POST", "/gh/repos/me/plugin/releases").body());
        assertEquals("plugin@1.0.0", created.get("tag_name"), "the tag jpm changeset publish gives the version");
        assertEquals("abc123", created.get("target_commitish"));
        assertEquals(Boolean.FALSE, created.get("prerelease"));
        Call asset = only("POST", "/up/assets");
        assertEquals("/up/assets?name=plugin-1.0.0.jar", asset.path());
        assertEquals("Bearer gh", asset.headers().get("Authorization").getFirst());
        assertEquals("PK-jar-bytes", asset.body());
    }

    @Test
    void dryRunSendsNothing() throws IOException {
        Config c = config("""
                { "modrinth": { "project": "p", "loaders": ["paper"], "gameVersions": ["latest"] },
                  "github": { "repository": "me/plugin" } }""");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), true, false, context());
        assertTrue(out.stream().allMatch(Main.Outcome::ok), out.toString());
        assertTrue(calls.isEmpty(), calls.toString());
        assertEquals(0, Main.report(out, true));
    }

    @Test
    void tokensComeFromTheNamedVariableThenTheStoresOwnThenTheUsualOne() {
        Config c = config("""
                { "modrinth-legacy": { "type": "modrinth", "project": "p", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
                  "named": { "type": "github", "token": "MY_TOKEN" } }""");
        Store legacy = Store.of(c.stores().getFirst(), context());
        McPublishException missing = assertThrows(McPublishException.class, legacy::token);
        assertTrue(
                missing.getMessage().contains("MC_PUBLISH_MODRINTH_LEGACY_TOKEN or MODRINTH_TOKEN"),
                missing.getMessage());
        env.put("MODRINTH_TOKEN", "usual");
        assertEquals("usual", legacy.token());
        env.put("MC_PUBLISH_MODRINTH_LEGACY_TOKEN", "own");
        assertEquals("own", legacy.token());
        Store named = Store.of(c.stores().get(1), context());
        env.put("GITHUB_TOKEN", "ignored");
        assertThrows(McPublishException.class, named::token);
        env.put("MY_TOKEN", "mine");
        assertEquals("mine", named.token());
    }

    @Test
    void storesRefuseUnknownKeysAndMissingSettings() {
        Config c = config("""
                { "modrinth": { "project": "p", "loader": ["paper"] },
                  "hangar": { "project": "p", "platforms": { "bukkit": ["1.21"] } },
                  "curseforge": { "project": "my-slug" } }""");
        for (Config.StoreConfig s : c.stores())
            assertThrows(McPublishException.class, () -> Store.of(s, context()), s.name());
        McPublishException e = assertThrows(McPublishException.class, () -> Store.of(c.stores().getFirst(), context()));
        assertTrue(e.getMessage().startsWith("mc-publish.jsonc, \"modrinth\": unknown key \"loader\""), e.getMessage());
    }

    @Test
    void gameVersionsExpand() {
        GameVersions v = context().versions();
        assertEquals(List.of("1.21.4", "1.19"), v.expand(List.of("1.21.4", "1.19")));
        assertTrue(calls.isEmpty(), "exact versions need no download");
        assertEquals(List.of("1.21.4"), v.expand(List.of("latest")));
        assertEquals(List.of("1.20.6", "1.21", "1.21.1"), v.expand(List.of("1.20.6..1.21.1")));
        assertEquals(List.of("1.21.2", "1.21.3", "1.21.4"), v.expand(List.of("1.21.2..latest")));
        assertEquals(List.of("1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4"), v.expand(List.of("1.21.x")));
        assertThrows(McPublishException.class, () -> v.expand(List.of("1.21.4..1.20.6")));
        assertThrows(McPublishException.class, () -> v.expand(List.of("1.8..1.21")));
        assertEquals(1, calls.size(), "the list is downloaded once");
    }

    @Test
    void changelogEntryIsTheVersionsSection() {
        String md = """
                # plugin

                ## 1.1.0

                ### Minor Changes

                - New thing

                ## 1.0.0

                - First
                """;
        assertEquals("### Minor Changes\n\n- New thing", Changelog.entry(md, "1.1.0"));
        assertEquals("- First", Changelog.entry(md, "1.0.0"));
        assertNull(Changelog.entry(md, "1.0"));
        assertEquals("x", Changelog.entry("## [v2.0.0] - 2026-01-01\nx\n", "2.0.0"));
    }

    @Test
    void markdownBecomesHtml() {
        assertEquals(
                "<p>A <strong>bold</strong> <a href=\"https://x.dev?a=1&amp;b=2\">link</a> &lt;tag&gt;</p>",
                Markdown.html("A **bold** [link](https://x.dev?a=1&b=2) <tag>"));
        assertEquals(
                "<ol>\n<li>one</li>\n<li>two continued</li>\n</ol>\n<pre><code>x &lt; y\n</code></pre>",
                Markdown.html("1. one\n2. two\n   continued\n\n```java\nx < y\n```"));
    }

    @Test
    void channelFollowsTheVersion() throws IOException {
        assertEquals("release", release("1.0.0").channel());
        assertEquals("alpha", release("1.0.0-SNAPSHOT").channel());
        assertEquals("beta", release("1.0.0-rc.1").channel());
        assertEquals("beta", release("1.0.0-beta").channel());
    }

    @Test
    void optionsParse() {
        Main.Options o =
                Main.parse(List.of("modrinth", "--module=core", "-n", "--changelog", "text", "--file", "a.jar"));
        assertEquals(List.of("modrinth"), o.stores());
        assertEquals(List.of("core"), o.modules());
        assertTrue(o.dryRun());
        assertEquals("text", o.changelog());
        assertEquals(Path.of("a.jar"), o.file());
        assertThrows(McPublishException.class, () -> Main.parse(List.of("--nope")));
        assertThrows(McPublishException.class, () -> Main.parse(List.of("--no-build")));
        assertThrows(McPublishException.class, () -> Main.parse(List.of("--changelog", "a", "--changelog-file", "b")));
    }

    Module module(String name, String packaging) throws IOException {
        Path d = Files.createDirectories(dir.resolve(name));
        return new Module(
                name,
                null,
                "1.0.0",
                null,
                null,
                null,
                d,
                name,
                null,
                packaging,
                null,
                Map.of(),
                null,
                d.resolve("dist/" + name + "-1.0.0.jar"),
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                null);
    }

    @Test
    void aModuleNamedWithoutAConfigurationHasNothingToDo() throws IOException {
        Module plugin = module("plugin", "bundle"), library = module("library", null);
        Files.writeString(plugin.dir().resolve(Config.FILE), "{ \"modrinth\": { \"project\": \"p\" } }");
        Project project = new Project(dir, "w", "1.0.0", true, List.of(), List.of(), List.of(plugin, library), false);
        assertEquals(List.of(), Main.targets(project, Main.parse(List.of("--module", "library"))));
        assertEquals(
                List.of("plugin"),
                Main.targets(project, Main.parse(List.of("--module", "library", "--module", "plugin")))
                        .stream()
                        .map(t -> t.module().name())
                        .toList());
        assertEquals(
                List.of("plugin"),
                Main.targets(project, Main.parse(List.of()))
                        .stream()
                        .map(t -> t.module().name())
                        .toList());
        assertThrows(McPublishException.class, () -> Main.targets(project, Main.parse(List.of("--module", "nope"))));
        Project libraryOnly = new Project(dir, "w", "1.0.0", true, List.of(), List.of(), List.of(library), false);
        assertTrue(
                assertThrows(McPublishException.class, () -> Main.targets(libraryOnly, Main.parse(List.of())))
                        .getMessage()
                        .startsWith("Nothing to publish"));
        assertEquals("plugin-1.0.0-bundle.jar", Main.jar(plugin).getFileName().toString());
        assertEquals("library-1.0.0.jar", Main.jar(library).getFileName().toString());
    }

    @Test
    void disabledStoresAreLeftOutUnlessNamed() {
        Config c = config("{ \"github\": { \"enabled\": false }, \"modrinth\": {} }");
        assertEquals(
                List.of("modrinth"),
                Main.selected(c, Main.parse(List.of())).stream().map(Config.StoreConfig::name).toList());
        assertEquals(
                List.of("github"),
                Main.selected(c, Main.parse(List.of("github")))
                        .stream()
                        .map(Config.StoreConfig::name)
                        .toList());
    }

    @Test
    void theManifestDeclaresEveryOptionAndArgumentOfTheHelp() throws IOException {
        Map<String, Object> manifest = (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("project.jsonc")));
        Map<String, Object> extension = (Map<String, Object>) manifest.get("extension");
        assertEquals("java-package-manager/mc-publish", extension.get("id"));
        Map<String, Object> command =
                (Map<String, Object>) ((Map<String, Object>) extension.get("commands")).get("mc-publish");
        assertEquals(List.of("java:" + Main.class.getName()), command.get("run"));
        assertEquals(List.of("build --bundle"), command.get("requires"));
        assertEquals(List.of("publish"), command.get("aliases"));
        Map<String, Object> check = (Map<String, Object>) ((Map<String, Object>) extension.get("checks")).get("config");
        assertEquals(List.of("java:" + Main.class.getName(), "--check-config"), check.get("run"));

        Map<String, Object> options = (Map<String, Object>) command.get("options");
        Map<String, String> help = new TreeMap<>();
        Matcher m = Pattern.compile("^ {2}(--[a-z-]+)(?: <([a-z]+)>)?", Pattern.MULTILINE).matcher(Main.HELP);
        while (m.find()) help.put(m.group(1), m.group(2) == null ? "" : m.group(2));
        assertEquals(help.keySet(), new TreeSet<>(options.keySet()));
        Map<String, String> kinds = Map.of("--module", "module", "--file", "file", "--changelog-file", "file");
        for (Map.Entry<String, String> e : help.entrySet()) {
            Map<String, Object> option = (Map<String, Object>) options.get(e.getKey());
            Object kind = option.get("argument");
            if (e.getValue().isEmpty()) assertNull(kind, e.getKey());
            else assertEquals(kinds.getOrDefault(e.getKey(), "text"), kind, e.getKey());
            assertEquals(e.getKey().equals("--module"), option.get("repeatable"), e.getKey());
            assertFalse(((String) option.get("description")).isBlank(), e.getKey());
        }

        List<Map<String, Object>> arguments = (List<Map<String, Object>>) command.get("arguments");
        assertEquals(1, arguments.size());
        assertEquals("store", arguments.getFirst().get("name"));
        assertTrue((Boolean) arguments.getFirst().get("repeatable"));
        assertTrue(Pattern.compile("^ {2}store ", Pattern.MULTILINE).matcher(Main.HELP).find());
    }

    @Test
    void theSchemaListsExactlyTheKeysOfEachStore() throws IOException {
        Map<String, Object> schema =
                (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("mc-publish.schema.json")));
        Map<String, Object> defs = (Map<String, Object>) schema.get("definitions");
        for (String type : Store.TYPES) {
            Map<String, Object> def = (Map<String, Object>) defs.get(type);
            Set<String> keys = new TreeSet<>(Store.keys(type));
            keys.addAll(Store.COMMON_KEYS);
            assertEquals(keys, new TreeSet<>(((Map<String, Object>) def.get("properties")).keySet()), type);
            if (type.equals("hangar")) {
                Map<String, Object> paper =
                        (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) def.get(
                                "properties"))
                                .get("platforms"))
                                .get("properties"))
                                .get("paper");
                Map<String, Object> object = (Map<String, Object>) ((List<Object>) paper.get("anyOf")).get(1);
                assertEquals(
                        new TreeSet<>(Hangar.PLATFORM_KEYS),
                        new TreeSet<>(((Map<String, Object>) object.get("properties")).keySet()));
            }
            assertTrue(((Map<String, Object>) schema.get("properties")).containsKey(type), type);
        }
    }

    @Test
    void theReadmesExamplesAreValid() throws IOException {
        String readme = Files.readString(Path.of("README.md"));
        Matcher m = Pattern.compile("```jsonc\\n(.*?)```", Pattern.DOTALL).matcher(readme);
        int checked = 0;
        Set<String> types = new TreeSet<>();
        while (m.find()) {
            String block = m.group(1).strip();
            if (!block.startsWith("{")) continue;
            Config c = Config.parse(dir.resolve(Config.FILE), block);
            for (Config.StoreConfig s : c.stores()) {
                Store.of(s, context());
                types.add(s.type());
                checked++;
            }
        }
        assertTrue(checked >= 7, "checked " + checked);
        assertEquals(new TreeSet<>(Store.TYPES), types, "the README has an example of every store");
    }

    @Test
    void modrinthResolvesVersionNumbersUploadsMoreFilesAndSyncsTheBody() throws IOException {
        env.put("MODRINTH_TOKEN", "t");
        Files.writeString(
                dir.resolve("README.md"),
                "# Plugin\n<!-- modrinth_exclude.start -->\nbadges\n<!-- modrinth_exclude.end -->\nText\n");
        Files.writeString(dir.resolve("plugin-1.0.0-sources.jar"), "sources");
        routes.put("GET /mr/v2/project/p", c -> ok("{ \"id\": \"PID\" }"));
        routes.put(
                "GET /mr/v2/project/sodium/version/mc1.19.3-0.4.8",
                c -> ok("{ \"id\": \"VID\", \"project_id\": \"SOD\" }"));
        routes.put("POST /mr/v2/version", c -> ok("{ \"id\": \"abc\" }"));
        routes.put("PATCH /mr/v2/project/PID", c -> new Object[] {204, ""});
        Config c = config("""
                { "modrinth": { "api": "$URL/mr", "project": "p", "body": "README.md",
                                "additionalFiles": ["plugin-{version}-sources.jar"],
                                "dependencies": [{ "project": "sodium", "version": "mc1.19.3-0.4.8", "type": "optional" }] } }""");
        Detected paper = new Detected(Set.of("paper"), "1.21.4", Map.of("paper", "1.21.4"));
        Main.Outcome out = Main.publish(release("1.0.0", paper), c.stores(), false, false, context()).getFirst();
        assertTrue(out.ok(), out.toString());
        assertTrue(out.message().endsWith("(and synced the body)"), out.message());
        Call version = only("POST", "/mr/v2/version");
        Map<String, Object> data = (Map<String, Object>) Jsonc.parse(part(version.body(), "data"));
        assertEquals(List.of("file", "file-1"), data.get("file_parts"));
        assertEquals(List.of("paper"), data.get("loaders"));
        assertEquals(List.of("1.21.4"), data.get("game_versions"));
        assertEquals(
                List.of(Map.of("project_id", "SOD", "version_id", "VID", "dependency_type", "optional")),
                data.get("dependencies"));
        assertEquals("sources", part(version.body(), "file-1"));
        Map<String, Object> body = (Map<String, Object>) Jsonc.parse(only("PATCH", "/mr/v2/project/PID").body());
        assertEquals("# Plugin\nText\n", body.get("body"));
    }

    @Test
    void aFailedBodySyncSaysTheVersionIsPublished() throws IOException {
        env.put("MODRINTH_TOKEN", "t");
        Files.writeString(dir.resolve("README.md"), "x");
        routes.put("GET /mr/v2/project/p", c -> ok("{ \"id\": \"PID\" }"));
        routes.put("POST /mr/v2/version", c -> ok("{ \"id\": \"abc\" }"));
        routes.put("PATCH /mr/v2/project/PID", c -> new Object[] {401, "{}"});
        Config c = config(
                "{ \"modrinth\": { \"api\": \"$URL/mr\", \"project\": \"p\", \"body\": \"README.md\", \"loaders\": "
                        + "[\"paper\"], \"gameVersions\": [\"1.21.4\"] } }");
        Main.Outcome out = Main.publish(release("1.0.0"), c.stores(), false, false, context()).getFirst();
        assertFalse(out.ok());
        assertTrue(
                out.message().startsWith(
                        "the version is published (https://modrinth.com/project/PID/version/abc), but syncing"),
                out.message());
    }

    @Test
    void modrinthNamesAProjectItDoesNotHave() throws IOException {
        env.put("MODRINTH_TOKEN", "t");
        Config c = config("{ \"modrinth\": { \"api\": \"$URL/mr\", \"project\": \"nope\", \"loaders\": [\"paper\"], "
                + "\"gameVersions\": [\"1.21.4\"] } }");
        Main.Outcome out = Main.publish(release("1.0.0"), c.stores(), false, false, context()).getFirst();
        assertEquals("Modrinth has no project \"nope\"", out.message());
    }

    @Test
    void modrinthNamesTheGameVersionsItDoesNotHave() throws IOException {
        env.put("MODRINTH_TOKEN", "t");
        routes.put("GET /mr/v2/project/p", c -> ok("{ \"id\": \"PID\" }"));
        routes.put("POST /mr/v2/version", c -> new Object[] {
            400,
            "{ \"error\": \"invalid_input\", \"description\": \"Error with multipart data: validating minecraft game "
                    + "versions\" }"
        });
        routes.put(
                "GET /mr/v2/tag/game_version", c -> ok("[{ \"version\": \"1.21.4\" }, { \"version\": \"1.21.3\" }]"));
        Config c = config("{ \"modrinth\": { \"api\": \"$URL/mr\", \"project\": \"p\", \"loaders\": [\"paper\"], "
                + "\"gameVersions\": [\"1.21.4\", \"1.99\"] } }");
        Main.Outcome out = Main.publish(release("1.0.0"), c.stores(), false, false, context()).getFirst();
        assertEquals("Modrinth refused the version: it has no Minecraft version 1.99", out.message());
    }

    @Test
    void syncOnlySyncsPagesAndUploadsNothing() throws IOException {
        env.put("MODRINTH_TOKEN", "t");
        env.put("HANGAR_KEY", "k");
        Files.writeString(
                dir.resolve("README.md"),
                "# Plugin\n<!-- store_exclude.start -->x<!-- store_exclude.end -->\n<!-- hangar_exclude.start -->h<!-- "
                        + "hangar_exclude.end -->\n");
        Files.writeString(dir.resolve("commands.md"), "/plugin");
        routes.put("GET /mr/v2/project/p", c -> ok("{ \"id\": \"PID\" }"));
        routes.put("PATCH /mr/v2/project/PID", c -> new Object[] {204, ""});
        routes.put("POST /hangar/authenticate", c -> ok("{ \"token\": \"jwt\" }"));
        routes.put("PATCH /hangar/pages/edit/MyPlugin", c -> ok(""));
        Config c = config("""
                { "modrinth": { "api": "$URL/mr", "project": "p", "body": "README.md" },
                  "hangar": { "api": "$URL/hangar", "project": "MyPlugin", "page": "README.md", "pages": { "Commands": "commands.md" } },
                  "github": { "repository": "me/plugin" } }""");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, true, context());
        assertEquals(List.of("modrinth", "hangar"), out.stream().map(Main.Outcome::store).toList());
        assertTrue(out.stream().allMatch(Main.Outcome::ok), out.toString());
        assertTrue(
                calls.stream()
                        .noneMatch(x -> x.method().equals("POST") && !x.path().startsWith("/hangar/authenticate")),
                calls.toString());
        List<Call> pages = calls.stream()
                .filter(x -> x.path().equals("/hangar/pages/edit/MyPlugin"))
                .toList();
        assertEquals(2, pages.size());
        assertEquals(Map.of("path", "", "content", "# Plugin\n"), Jsonc.parse(pages.getFirst().body()));
        assertEquals(Map.of("path", "Commands", "content", "/plugin\n"), Jsonc.parse(pages.get(1).body()));
        assertEquals("jwt", pages.getFirst().headers().get("Authorization").getFirst());
    }

    @Test
    void hangarUploadsAJarForEachPlatformWithItsOwnDependencies() throws IOException {
        env.put("HANGAR_KEY", "k");
        Files.writeString(dir.resolve("velocity.jar"), "velocity-jar");
        routes.put("POST /hangar/authenticate", c -> ok("{ \"token\": \"jwt\" }"));
        routes.put("POST /hangar/projects/MyPlugin/upload", c -> ok("{}"));
        Config c = config("""
                { "hangar": { "api": "$URL/hangar", "project": "MyPlugin", "dependencies": [{ "name": "Shared" }],
                              "platforms": {
                                "paper": { "dependencies": [{ "name": "Vault", "required": false }] },
                                "velocity": { "versions": ["3.4"], "module": "velocity" },
                                "waterfall": { "versions": ["1.21"], "url": "https://example.com/{version}.jar" } } } }""");
        Detected found = new Detected(Set.of("paper"), "1.21.4", Map.of("paper", "1.21.4"));
        Main.Outcome out = Main.publish(release("1.0.0", found), c.stores(), false, false, context()).getFirst();
        assertTrue(out.ok(), out.toString());
        Call upload = only("POST", "/hangar/projects/MyPlugin/upload");
        Map<String, Object> v = (Map<String, Object>) Jsonc.parse(part(upload.body(), "versionUpload"));
        assertEquals(
                Map.of("PAPER", List.of("1.21.4"), "VELOCITY", List.of("3.4"), "WATERFALL", List.of("1.21")),
                v.get("platformDependencies"));
        assertEquals(
                List.of(
                        Map.of("platforms", List.of("WATERFALL"), "externalUrl", "https://example.com/1.0.0.jar"),
                        Map.of("platforms", List.of("PAPER")),
                        Map.of("platforms", List.of("VELOCITY"))),
                v.get("files"));
        Map<String, Object> deps = (Map<String, Object>) v.get("pluginDependencies");
        assertEquals(
                List.of(Map.of("name", "Shared", "required", true), Map.of("name", "Vault", "required", false)),
                deps.get("PAPER"));
        assertEquals(List.of(Map.of("name", "Shared", "required", true)), deps.get("VELOCITY"));
        Matcher files = Pattern.compile("name=\"files\"; filename=\"([^\"]+)\"").matcher(upload.body());
        List<String> names = new ArrayList<>();
        while (files.find()) names.add(files.group(1));
        assertEquals(List.of("plugin-1.0.0.jar", "velocity.jar"), names);
    }

    @Test
    void hangarSaysWhatToChangeWhenItRefusesTheVersion() throws IOException {
        env.put("HANGAR_KEY", "key");
        routes.put("POST /hangar/authenticate", c -> ok("{ \"token\": \"jwt\" }"));
        routes.put("GET /hangar/internal/channels/P", c -> ok("[{ \"name\": \"Release\", \"flags\": [] }]"));
        routes.put(
                "GET /hangar/platforms/VELOCITY/versions",
                c -> ok("[{ \"version\": \"3.4\", \"subVersions\": [\"3.4.0\", \"3.4\"] }]"));
        Config c = config(
                "{ \"hangar\": { \"api\": \"$URL/hangar\", \"project\": \"P\", \"platforms\": { \"velocity\": "
                        + "[\"3.9\"] } } }");
        Map<String, String> answers = Map.of(
                "{ \"message\": \"Invalid version: 3.9\", \"messageArgs\": [] }",
                "Hangar has no velocity version 3.9; it has 3.4.0, 3.4",
                "{ \"message\": \"version.new.error.duplicateNameAndPlatform\" }",
                "P already has a version 1.0.0",
                "{ \"message\": \"version.new.error.invalidPluginDependencyNamespace\", \"messageArgs\": "
                        + "[\"PlaceholderAPI\"] }",
                "the dependency \"PlaceholderAPI\" is not a project on Hangar",
                "{ \"message\": \"something else\" }",
                "HTTP 400");
        for (Map.Entry<String, String> e : answers.entrySet()) {
            routes.put("POST /hangar/projects/P/upload", x -> new Object[] {400, e.getKey()});
            Main.Outcome out = Main.publish(release("1.0.0"), c.stores(), false, false, context()).getFirst();
            assertFalse(out.ok());
            assertTrue(out.message().contains(e.getValue()), out.message());
        }
    }

    @Test
    void hangarPicksTheChannelByItsFlags() throws IOException {
        Hangar h = (Hangar) Store.of(
                config("{ \"hangar\": { \"api\": \"$URL/api/v1\", \"project\": \"P\" } }")
                        .stores()
                        .getFirst(),
                context());
        routes.put("GET /api/internal/channels/P", c -> !List.of("jwt").equals(c.headers().get("Authorization"))
                ? new Object[] {404, "{}"}
                : ok("""
                        [ { "name": "Release", "flags": ["FROZEN", "PINNED"] },
                          { "name": "Snapshot", "flags": ["UNSTABLE"] },
                          { "name": "Beta", "flags": ["UNSTABLE", "SENDS_NOTIFICATIONS"] } ]"""));
        assertEquals("Release", h.channel(release("1.0.0"), "jwt"));
        assertEquals("Beta", h.channel(release("1.0.0-beta.2"), "jwt"));
        assertEquals("Snapshot", h.channel(release("1.0.0-SNAPSHOT"), "jwt"));
        assertEquals("Snapshot", h.channel(release("1.0.0-pre.1"), "jwt"));
        routes.put("GET /api/internal/channels/P", c -> ok(
                "[ { \"name\": \"Stable\", \"flags\": [] }, { \"name\": \"Release\", \"flags\": [\"UNSTABLE\"] } ]"));
        assertEquals("Stable", h.channel(release("1.0.0"), "jwt"));
        routes.put("GET /api/internal/channels/P", c -> ok("[ { \"name\": \"Release\", \"flags\": [] } ]"));
        McPublishException none =
                assertThrows(McPublishException.class, () -> h.channel(release("1.0.0-pre.1"), "jwt"));
        assertTrue(none.getMessage().contains("has no unstable channel"), none.getMessage());
        routes.remove("GET /api/internal/channels/P");
        assertEquals("Release", h.channel(release("1.0.0"), "jwt"));
        assertThrows(McPublishException.class, () -> h.channel(release("1.0.0-beta"), "jwt"));
        Map<String, Object> fixed =
                Store.of(
                        config("{ \"hangar\": { \"project\": \"P\", \"channel\": \"Dev\", \"gameVersions\": "
                                + "[\"1.21\"] } }")
                                .stores()
                                .getFirst(),
                        context())
                        .preview(release("1.0.0-beta"));
        assertEquals("Dev", fixed.get("channel"));
    }

    @Test
    void hangarTakesPlatformsFromTheModule() throws IOException {
        Config c = config("{ \"hangar\": { \"project\": \"MyPlugin\" } }");
        Detected found =
                new Detected(Set.of("paper", "velocity"), "1.21.4", new LinkedHashMap<>(Map.of("paper", "1.21.4")));
        Map<String, Object> v = Store.of(c.stores().getFirst(), context()).preview(release("1.0.0", found));
        assertEquals(Map.of("PAPER", List.of("1.21.4")), v.get("platformDependencies"));
        McPublishException none = assertThrows(
                McPublishException.class, () -> Store.of(c.stores().getFirst(), context()).preview(release("1.0.0")));
        assertTrue(none.getMessage().contains("\"platforms\" is required"), none.getMessage());
    }

    @Test
    void gitHubAttachesAdditionalFiles() throws IOException {
        env.put("GITHUB_TOKEN", "gh");
        Files.writeString(dir.resolve("extra.zip"), "zip");
        routes.put(
                "GET /gh/repos/me/plugin/releases/tags/1.0.0",
                c -> ok("{ \"upload_url\": \"" + url + "/up/assets{?name,label}\" }"));
        routes.put("POST /up/assets", c -> new Object[] {201, "{}"});
        Config c = config(
                "{ \"github\": { \"api\": \"$URL/gh\", \"repository\": \"me/plugin\", \"tag\": \"{version}\", "
                        + "\"additionalFiles\": [\"extra.zip\"] } }");
        Main.Outcome out = Main.publish(release("1.0.0"), c.stores(), false, false, context()).getFirst();
        assertTrue(out.ok(), out.toString());
        assertEquals(
                List.of("/up/assets?name=plugin-1.0.0.jar", "/up/assets?name=extra.zip"),
                calls.stream().filter(x -> x.path().startsWith("/up/")).map(Call::path).toList());
        Config missing =
                config("{ \"github\": { \"repository\": \"me/plugin\", \"additionalFiles\": [\"nope.zip\"] } }");
        assertFalse(Main.publish(release("1.0.0"), missing.stores(), false, false, context()).getFirst().ok());
    }

    @Test
    void optionalStoresDoNotFailTheRun() throws IOException {
        Config c = config("""
                { "modrinth": { "project": "p", "optional": true },
                  "github": { "repository": "me/plugin", "api": "$URL/gh", "token": "NONE" } }""");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, false, context());
        assertEquals(List.of(false, false), out.stream().map(Main.Outcome::ok).toList());
        assertEquals(1, Main.report(out, false));
        assertEquals(0, Main.report(out.subList(0, 1), false));
    }

    @Test
    void detectsLoadersAndVersionsFromTheApiAndDescriptors() throws IOException {
        Path res = Files.createDirectories(dir.resolve("res"));
        Detected paper = Detected.from(Map.of("io.papermc.paper:paper-api", "1.21.4-R0.1-SNAPSHOT"), List.of(res));
        assertEquals(Set.of("paper"), paper.loaders());
        assertEquals("1.21.4", paper.minecraft());
        assertEquals(Map.of("paper", "1.21.4"), paper.platforms());
        assertEquals(
                "26.3",
                Detected.from(Map.of("ext:paperweight/server", "26.3.build.257-stable"), List.of()).minecraft());
        Files.writeString(res.resolve("plugin.yml"), "name: X\nfolia-supported: true\n");
        Files.writeString(res.resolve("velocity-plugin.json"), "{}");
        Detected both = Detected.from(
                new LinkedHashMap<>(Map.of("org.spigotmc:spigot-api", "1.20.6-R0.1-SNAPSHOT")), List.of(res));
        assertEquals(List.of("spigot", "folia", "velocity"), List.copyOf(both.loaders()));
        assertEquals("1.20.6", both.minecraft());
        assertTrue(both.platforms().containsKey("velocity"));
        Detected velocity = Detected.from(Map.of("com.velocitypowered:velocity-api", "3.4.0-SNAPSHOT"), List.of());
        assertEquals(Map.of("velocity", "3.4"), velocity.platforms());
        assertNull(velocity.minecraft());
        Detected bare = Detected.from(Map.of(), List.of(res));
        assertEquals(List.of("bukkit", "folia", "velocity"), List.copyOf(bare.loaders()));
    }

    Project project(Module... modules) {
        return new Project(dir, "w", "1.0.0", true, List.of(), List.of(), List.of(modules), false);
    }

    @Test
    void theCheckFindsNothingInAValidConfigurationOrWithoutOne() throws IOException {
        Module plugin = module("plugin", "bundle"), library = module("library", null);
        assertEquals(List.of(), Main.check(project(plugin, library), Main.parse(List.of("--check-config"))));
        Path report = dir.resolve("problems.json");
        assertEquals(0, Main.report(project(plugin, library), List.of(), report.toString()));
        assertEquals(List.of(), Jsonc.parse(Files.readString(report)));

        Files.writeString(plugin.dir().resolve("README.md"), "# Plugin");
        Files.writeString(plugin.dir().resolve(Config.FILE), """
                {
                  "$schema": "https://example.com/mc-publish.schema.json",
                  "modrinth": { "project": "p", "loaders": ["paper"], "gameVersions": ["1.20.6..latest", "1.21.x"], "body": "README.md",
                                "name": "{module} {version}", "additionalFiles": ["dist/{module}-{version}-sources.jar"] },
                  "hangar": { "project": "P", "page": "README.md", "platforms": { "paper": ["1.21-1.21.4"],
                              "velocity": { "versions": ["3.4"], "module": "library" } } },
                  "voxelshop": { "resource": "1", "enabled": false },
                  "curseforge": { "project": "123", "gameVersions": ["1.21.4"], "java": 21 },
                  "bukkit": { "type": "bukkitdev", "project": "456", "gameVersions": ["1.21.4"] },
                  "github": { "tag": "v{version}" }
                }""");
        assertEquals(List.of(), Main.check(project(plugin, library), Main.parse(List.of("--check-config"))));
        assertTrue(calls.isEmpty(), "the check is offline");
    }

    @Test
    void theCheckReportsEveryProblemWithItsFileAndLine() throws IOException {
        Module plugin = module("plugin", null), other = module("other", null);
        Files.writeString(plugin.dir().resolve(Config.FILE), """
                {
                  "modrinth": {
                    "project": "p",
                    "loader": ["paper"],
                    "gameVersions": ["1.21.4..1.20.6"],
                    "featured": "yes",
                    "body": "MISSING.md"
                  },
                  "hangar": {
                    "project": "P",
                    "platforms": {
                      "paper": { "versions": ["1.21"], "module": "nope" }
                    }
                  },
                  "github": { "name": "{tag} {version}", "repository": "not a repo" },
                  "pypi": { },
                  "curseforge": 5
                }""");
        Files.writeString(other.dir().resolve(Config.FILE), "{\n  \"modrinth\": { \"project\": \"p\" },\n  oops\n}");
        List<McPublishException> problems = Main.check(project(plugin, other), Main.parse(List.of("--check-config")));
        List<String> found = problems.stream()
                .map(p -> dir.relativize(p.file()).toString().replace('\\', '/') + ":" + p.line())
                .toList();
        assertEquals(
                List.of(
                        "plugin/mc-publish.jsonc:17",
                        "other/mc-publish.jsonc:3",
                        "plugin/mc-publish.jsonc:4",
                        "plugin/mc-publish.jsonc:5",
                        "plugin/mc-publish.jsonc:6",
                        "plugin/mc-publish.jsonc:2",
                        "plugin/mc-publish.jsonc:7",
                        "plugin/mc-publish.jsonc:12",
                        "plugin/mc-publish.jsonc:15",
                        "plugin/mc-publish.jsonc:15",
                        "plugin/mc-publish.jsonc:16"),
                found,
                problems.toString());
        List<String> reasons = problems.stream().map(McPublishException::reason).toList();
        assertTrue(reasons.getFirst().startsWith("\"curseforge\" must be an object"), reasons.getFirst());
        assertTrue(reasons.get(1).contains("at line 3"), reasons.get(1));
        assertTrue(reasons.get(2).startsWith("\"modrinth\": unknown key \"loader\""), reasons.get(2));
        assertTrue(reasons.get(3).contains("goes backwards"), reasons.get(3));
        assertTrue(reasons.get(4).contains("\"featured\" must be true or false"), reasons.get(4));
        assertTrue(reasons.get(5).contains("\"loaders\" is required"), reasons.get(5));
        assertTrue(reasons.get(6).contains("\"body\": MISSING.md does not exist"), reasons.get(6));
        assertTrue(reasons.get(7).contains("no module named \"nope\""), reasons.get(7));
        assertTrue(reasons.get(8).contains("{tag}"), reasons.get(8));
        assertTrue(reasons.get(9).contains("\"repository\" must be owner/name"), reasons.get(9));
        assertTrue(reasons.get(10).contains("unknown store type \"pypi\""), reasons.get(10));

        Files.writeString(plugin.dir().resolve(Config.FILE), """
                {
                  "modrinth": { "project": "p", "gameVersions": ["1.21.4"],
                                "loaders": 5 }
                }""");
        List<McPublishException> once = Main.check(project(plugin), Main.parse(List.of("--check-config")));
        assertEquals(1, once.size(), "a value of the wrong type is not also missing: " + once);
        assertTrue(
                once.getFirst().reason().contains("\"loaders\" must be an array of strings"), once.getFirst().reason());
    }

    @Test
    void theCheckAndThePublishFindTheSameFirstProblem() throws IOException {
        Config c = config("""
                {
                  "modrinth": { "project": "p", "loaders": ["paper"], "gameVersions": ["1.21.4"], "versionType": "stable" },
                  "hangar": { "project": "P", "platforms": { "paper": { "versions": ["1.21"], "module": "nope" } } },
                  "curseforge": { "project": "my-slug", "gameVersions": ["1.21..1.20"] }
                }""");
        Release release = new Release("plugin", "1.0.0", "", dir.resolve("plugin.jar"), dir, Detected.NONE, name -> {
            throw new McPublishException("No module named \"" + name + "\"");
        }, "1.0.0");
        List<Main.Outcome> outcomes = Main.publish(release, c.stores(), true, false, context());
        for (int i = 0; i < c.stores().size(); i++) {
            List<McPublishException> problems = Main.check(c.stores().get(i), release, context());
            assertFalse(problems.isEmpty(), c.stores().get(i).name());
            assertFalse(outcomes.get(i).ok());
            assertEquals(problems.getFirst().getMessage(), outcomes.get(i).message());
        }
        assertEquals(
                2,
                Main.check(c.stores().get(2), release, context()).size(),
                "every problem of a store, not only the first");
    }

    @Test
    void theCheckWritesItsProblemsForJpm() throws IOException {
        Module plugin = module("plugin", null);
        Path file = plugin.dir().resolve(Config.FILE);
        Files.writeString(
                file,
                "{\n  \"modrinth\": { \"project\": \"p\", \"status\": \"gone\", \"loaders\": [\"paper\"], "
                        + "\"gameVersions\": [\"1.21.4\"] }\n}");
        Project project = project(plugin);
        List<McPublishException> problems = new ArrayList<>(Main.check(project, Main.parse(List.of("--check-config"))));
        problems.add(new McPublishException("No module named \"x\""));
        Path report = dir.resolve("problems.json");
        assertEquals(1, Main.report(project, problems, report.toString()));
        List<Object> written = (List<Object>) Jsonc.parse(Files.readString(report));
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("severity", "error");
        first.put(
                "message",
                "\"modrinth\": \"status\" must be one of listed, archived, draft, unlisted, scheduled, unknown, not "
                        + "\"gone\"");
        first.put("file", "plugin/mc-publish.jsonc");
        first.put("line", new BigDecimal(2));
        assertEquals(List.of(first, Map.of("severity", "error", "message", "No module named \"x\"")), written);

        Files.writeString(dir.resolve(Config.FILE), "{}");
        List<McPublishException> root = Main.check(project(module("a", null)), Main.parse(List.of("--check-config")));
        assertEquals(1, root.size());
        assertEquals(
                List.of(Map.of("severity", "error", "file", "mc-publish.jsonc", "message", root.getFirst().reason())),
                Main.problems(dir, root));
    }

    @Test
    void gameVersionsAreCheckedWithoutTheList() {
        for (String ok : List.of(
                "1.21.4",
                "latest",
                "1.20.6..1.21.4",
                "1.21..latest",
                "latest..latest",
                "1.21.x",
                "25w02a",
                "1.21-1.21.4"))
            assertNull(GameVersions.problem(ok), ok);
        for (String bad : List.of(
                "", " ", "1.21.4..1.20.6", "latest..1.21", "1.20..snapshot", "1.19..1.20..1.21", "a.x"))
            assertTrue(GameVersions.problem(bad) != null, bad);
    }

    /**
     * A part's content in a multipart body.
     */
    static String part(String body, String name) {
        Matcher m =
                Pattern.compile(
                        "name=\"" + Pattern.quote(name)
                                + "\"[^\\r]*\\r\\nContent-Type: [^\\r]*\\r\\n\\r\\n(.*?)\\r\\n--",
                        Pattern.DOTALL)
                        .matcher(body);
        assertTrue(m.find(), "no part " + name + " in " + body);
        return m.group(1);
    }
}
