package dev.jpm.mcpublish;

import com.sun.net.httpserver.HttpServer;
import dev.jpm.api.json.Jsonc;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    record Call(String method, String path, Map<String, List<String>> headers, String body) {
    }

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
            Call call = new Call(exchange.getRequestMethod(), path + (query == null ? "" : "?" + query), exchange.getRequestHeaders(), body);
            calls.add(call);
            Handler h = routes.get(exchange.getRequestMethod() + " " + path);
            Object[] answer = h == null ? new Object[]{404, "{\"error\": \"no route\"}"} : h.handle(call);
            byte[] bytes = String.valueOf(answer[1]).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders((int) answer[0], bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        routes.put("GET /mojang", c -> new Object[]{200, """
                { "latest": { "release": "1.21.4", "snapshot": "25w02a" },
                  "versions": [
                    { "id": "25w02a", "type": "snapshot" }, { "id": "1.21.4", "type": "release" },
                    { "id": "1.21.3", "type": "release" }, { "id": "1.21.2", "type": "release" },
                    { "id": "1.21.1", "type": "release" }, { "id": "1.21", "type": "release" },
                    { "id": "1.20.6", "type": "release" } ] }"""});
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
        return new Release("plugin", version, "### Patch Changes\n\n- Fix `a` bug", jar);
    }

    Config config(String jsonc) {
        return Config.parse(dir.resolve(Config.FILE), jsonc.replace("$URL", url));
    }

    static Object[] ok(String json) {
        return new Object[]{200, json};
    }

    Call only(String method, String path) {
        List<Call> found = calls.stream().filter(c -> c.method().equals(method) && c.path().startsWith(path)).toList();
        assertEquals(1, found.size(), method + " " + path + " in " + calls);
        return found.getFirst();
    }

    @Test
    void aFailingStoreDoesNotStopTheOthers() throws IOException {
        env.put("MODRINTH_TOKEN", "mr");
        env.put("VOXELSHOP_KEY", "vs");
        routes.put("POST /modrinth/v2/version", c -> new Object[]{500, "{\"error\": \"down\"}"});
        routes.put("POST /voxel/doPostUpdate", c -> ok("{ \"response\": { \"upload\": { \"url\": \"" + url + "/voxel/put\" } } }"));
        routes.put("PUT /voxel/put", c -> ok(""));
        Config c = config("""
                {
                  "modrinth": { "api": "$URL/modrinth", "project": "p", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
                  "hangar": { "project": "broken-no-versions" },
                  "unknown-store": { "project": "x" },
                  "voxelshop": { "api": "$URL/voxel", "resource": "42" }
                }""");
        List<Main.Outcome> outcomes = Main.publish(release("1.0.0"), c.stores(), false, context());
        assertEquals(List.of("modrinth", "hangar", "unknown-store", "voxelshop"), outcomes.stream().map(Main.Outcome::store).toList());
        assertEquals(List.of(false, false, false, true), outcomes.stream().map(Main.Outcome::ok).toList());
        assertTrue(outcomes.get(0).message().contains("HTTP 500"), outcomes.get(0).message());
        assertTrue(outcomes.get(2).message().contains("unknown store type"), outcomes.get(2).message());
        only("PUT", "/voxel/put");
        assertEquals(1, Main.report(outcomes, false));
    }

    @Test
    void modrinthCreatesAVersionWithTheJar() throws IOException {
        env.put("MC_PUBLISH_MODRINTH_TOKEN", "secret");
        routes.put("POST /modrinth/v2/version", c -> ok("{ \"id\": \"abc\", \"project_id\": \"PID\" }"));
        Config c = config("""
                { "modrinth": { "api": "$URL/modrinth", "project": "my-plugin", "loaders": ["paper", "folia"],
                                "gameVersions": ["1.21.x", "1.20.6"], "name": "My Plugin {version}",
                                "dependencies": [{ "project": "luckperms", "type": "optional" }] } }""");
        List<Main.Outcome> out = Main.publish(release("2.0.0-beta.1"), c.stores(), false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("https://modrinth.com/project/PID/version/abc", out.getFirst().message());
        Call call = only("POST", "/modrinth/v2/version");
        assertEquals("secret", call.headers().get("Authorization").getFirst());
        assertTrue(call.headers().get("User-Agent").getFirst().startsWith("java-package-manager/mc-publish/"));
        Map<String, Object> data = (Map<String, Object>) Jsonc.parse(part(call.body(), "data"));
        assertEquals("my-plugin", data.get("project_id"));
        assertEquals("My Plugin 2.0.0-beta.1", data.get("name"));
        assertEquals("2.0.0-beta.1", data.get("version_number"));
        assertEquals("beta", data.get("version_type"));
        assertEquals(List.of("1.21", "1.21.1", "1.21.2", "1.21.3", "1.21.4", "1.20.6"), data.get("game_versions"));
        assertEquals(List.of("paper", "folia"), data.get("loaders"));
        assertEquals("### Patch Changes\n\n- Fix `a` bug", data.get("changelog"));
        assertEquals(List.of(Map.of("project_id", "luckperms", "dependency_type", "optional")), data.get("dependencies"));
        assertEquals("PK-jar-bytes", part(call.body(), "file"));
        assertTrue(call.body().contains("filename=\"plugin-2.0.0-beta.1.jar\""));
    }

    @Test
    void hangarAuthenticatesThenUploads() throws IOException {
        env.put("HANGAR_KEY", "key/with+chars");
        routes.put("POST /hangar/authenticate", c -> ok("{ \"token\": \"jwt\", \"expiresIn\": 1000 }"));
        routes.put("POST /hangar/projects/MyPlugin/upload", c -> ok("{ \"url\": \"https://hangar.papermc.io/me/MyPlugin/versions/1.0.0\" }"));
        Config c = config("""
                { "hangar": { "api": "$URL/hangar", "project": "MyPlugin",
                              "platforms": { "paper": ["1.20.6..latest"], "velocity": ["3.4"] },
                              "dependencies": [{ "name": "Vault", "required": false }] } }""");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("/hangar/authenticate?apiKey=key%2Fwith%2Bchars", only("POST", "/hangar/authenticate").path());
        Call upload = only("POST", "/hangar/projects/MyPlugin/upload");
        assertEquals("Bearer jwt", upload.headers().get("Authorization").getFirst());
        Map<String, Object> v = (Map<String, Object>) Jsonc.parse(part(upload.body(), "versionUpload"));
        assertEquals("1.0.0", v.get("version"));
        assertEquals("Release", v.get("channel"));
        assertEquals(Map.of("PAPER", List.of("1.20.6-1.21.4"), "VELOCITY", List.of("3.4")), v.get("platformDependencies"));
        assertEquals(List.of(Map.of("platforms", List.of("PAPER", "VELOCITY"))), v.get("files"));
        Map<String, Object> deps = (Map<String, Object>) v.get("pluginDependencies");
        assertEquals(List.of(Map.of("name", "Vault", "required", false)), deps.get("PAPER"));
        assertEquals("PK-jar-bytes", part(upload.body(), "files"));
    }

    @Test
    void voxelShopPostsAnUpdateInHtmlThenPutsTheFile() throws IOException {
        env.put("POLYMART_KEY", "old-key");
        routes.put("POST /voxel/doPostUpdate", c -> ok("{ \"response\": { \"upload\": { \"url\": \"" + url + "/voxel/put\" } } }"));
        routes.put("PUT /voxel/put", c -> new Object[]{204, ""});
        Config c = config("{ \"voxelshop\": { \"api\": \"$URL/voxel\", \"resource\": 42 } }");
        List<Main.Outcome> out = Main.publish(release("1.1.0-SNAPSHOT"), c.stores(), false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        Map<String, Object> body = (Map<String, Object>) Jsonc.parse(only("POST", "/voxel/doPostUpdate").body());
        assertEquals("old-key", body.get("api_key"));
        assertEquals("42", body.get("product"));
        assertEquals("snapshot", body.get("tag"));
        assertEquals("plugin-1.1.0-SNAPSHOT.jar", body.get("file_name"));
        assertEquals("<h3>Patch Changes</h3>\n<ul>\n<li>Fix <code>a</code> bug</li>\n</ul>", body.get("update_description"));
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
        List<Main.Outcome> out = Main.publish(release("3.0.0"), c.stores(), false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        Call upload = only("POST", "/cf/api/projects/123/upload-file");
        assertEquals("cf", upload.headers().get("X-api-token").getFirst());
        Map<String, Object> m = (Map<String, Object>) Jsonc.parse(part(upload.body(), "metadata"));
        assertEquals(List.of("101", "100", "200", "300"), ((List<Object>) m.get("gameVersions")).stream().map(String::valueOf).toList());
        assertEquals("release", m.get("releaseType"));
        assertEquals("markdown", m.get("changelogType"));
        assertEquals(Map.of("projects", List.of(Map.of("slug", "vault", "type", "requiredDependency"))), m.get("relations"));
    }

    @Test
    void curseForgeNamesAVersionItDoesNotKnow() throws IOException {
        env.put("CURSEFORGE_TOKEN", "cf");
        routes.put("GET /cf/api/game/version-types", c -> ok("[ { \"id\": 1, \"slug\": \"minecraft-1-21\" } ]"));
        routes.put("GET /cf/api/game/versions", c -> ok("[]"));
        Config c = config("{ \"curseforge\": { \"api\": \"$URL/cf\", \"project\": \"123\", \"gameVersions\": [\"1.21.4\"] } }");
        Main.Outcome out = Main.publish(release("3.0.0"), c.stores(), false, context()).getFirst();
        assertFalse(out.ok());
        assertTrue(out.message().contains("no minecraft/bukkit version named \"1.21.4\""), out.message());
    }

    @Test
    void gitHubCreatesTheReleaseAndAttachesTheJar() throws IOException {
        env.put("GITHUB_TOKEN", "gh");
        env.put("GITHUB_REPOSITORY", "me/plugin");
        routes.put("POST /gh/repos/me/plugin/releases", c -> new Object[]{201,
                "{ \"upload_url\": \"" + url + "/up/assets{?name,label}\", \"html_url\": \"https://github.com/me/plugin/releases/tag/1.0.0\" }"});
        routes.put("POST /up/assets", c -> new Object[]{201, "{}"});
        Config c = config("{ \"github\": { \"api\": \"$URL/gh\" } }");
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), false, context());
        assertTrue(out.getFirst().ok(), out.toString());
        assertEquals("https://github.com/me/plugin/releases/tag/1.0.0", out.getFirst().message());
        only("GET", "/gh/repos/me/plugin/releases/tags/1.0.0");
        Map<String, Object> created = (Map<String, Object>) Jsonc.parse(only("POST", "/gh/repos/me/plugin/releases").body());
        assertEquals("1.0.0", created.get("tag_name"));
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
        List<Main.Outcome> out = Main.publish(release("1.0.0"), c.stores(), true, context());
        assertTrue(out.stream().allMatch(Main.Outcome::ok), out.toString());
        assertTrue(calls.isEmpty(), calls.toString());
        assertEquals(0, Main.report(out, true));
    }

    @Test
    void tokensComeFromTheNamedVariableThenTheStoresOwnThenTheUsualOne() {
        Config c = config("""
                { "modrinth-legacy": { "type": "modrinth", "project": "p", "loaders": ["paper"], "gameVersions": ["1.21.4"] },
                  "named": { "type": "github", "token": "MY_TOKEN" } }""");
        Store legacy = Store.of(c.stores().get(0), context());
        McPublishException missing = assertThrows(McPublishException.class, () -> legacy.token());
        assertTrue(missing.getMessage().contains("MC_PUBLISH_MODRINTH_LEGACY_TOKEN or MODRINTH_TOKEN"), missing.getMessage());
        env.put("MODRINTH_TOKEN", "usual");
        assertEquals("usual", legacy.token());
        env.put("MC_PUBLISH_MODRINTH_LEGACY_TOKEN", "own");
        assertEquals("own", legacy.token());
        Store named = Store.of(c.stores().get(1), context());
        env.put("GITHUB_TOKEN", "ignored");
        assertThrows(McPublishException.class, () -> named.token());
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
        assertEquals("<p>A <strong>bold</strong> <a href=\"https://x.dev?a=1&amp;b=2\">link</a> &lt;tag&gt;</p>",
                Markdown.html("A **bold** [link](https://x.dev?a=1&b=2) <tag>"));
        assertEquals("<ol>\n<li>one</li>\n<li>two continued</li>\n</ol>\n<pre><code>x &lt; y\n</code></pre>",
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
        Main.Options o = Main.parse(List.of("modrinth", "--module=core", "-n", "--changelog", "text", "--file", "a.jar", "--bundle"));
        assertEquals(List.of("modrinth"), o.stores());
        assertEquals(List.of("core"), o.modules());
        assertTrue(o.dryRun());
        assertEquals("text", o.changelog());
        assertEquals(Path.of("a.jar"), o.file());
        assertTrue(o.bundle());
        assertThrows(McPublishException.class, () -> Main.parse(List.of("--nope")));
        assertThrows(McPublishException.class, () -> Main.parse(List.of("--changelog", "a", "--changelog-file", "b")));
    }

    @Test
    void disabledStoresAreLeftOutUnlessNamed() {
        Config c = config("{ \"github\": { \"enabled\": false }, \"modrinth\": {} }");
        assertEquals(List.of("modrinth"), Main.selected(c, Main.parse(List.of())).stream().map(Config.StoreConfig::name).toList());
        assertEquals(List.of("github"), Main.selected(c, Main.parse(List.of("github"))).stream().map(Config.StoreConfig::name).toList());
    }

    @Test
    void theDescriptorListsEveryOptionOfTheHelp() throws IOException {
        Map<String, Object> manifest = (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("project.jsonc")));
        Map<String, Object> command = (Map<String, Object>) ((Map<String, Object>) ((Map<String, Object>) manifest.get("extension"))
                .get("commands")).get("mc-publish");
        Set<String> described = new TreeSet<>(((Map<String, Object>) command.get("options")).keySet());
        Set<String> help = new TreeSet<>();
        Matcher m = Pattern.compile("^ {2}(--[a-z-]+)", Pattern.MULTILINE).matcher(Main.HELP);
        while (m.find()) help.add(m.group(1));
        assertEquals(help, described);
    }

    @Test
    void theSchemaListsExactlyTheKeysOfEachStore() throws IOException {
        Map<String, Object> schema = (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("mc-publish.schema.json")));
        Map<String, Object> defs = (Map<String, Object>) schema.get("definitions");
        for (String type : Store.TYPES) {
            Map<String, Object> def = (Map<String, Object>) defs.get(type);
            Set<String> keys = new TreeSet<>(Store.keys(type));
            keys.addAll(Store.COMMON_KEYS);
            assertEquals(keys, new TreeSet<>(((Map<String, Object>) def.get("properties")).keySet()), type);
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

    /**
     * A part's content in a multipart body.
     */
    static String part(String body, String name) {
        Matcher m = Pattern.compile("name=\"" + Pattern.quote(name) + "\"[^\\r]*\\r\\nContent-Type: [^\\r]*\\r\\n\\r\\n(.*?)\\r\\n--", Pattern.DOTALL).matcher(body);
        assertTrue(m.find(), "no part " + name + " in " + body);
        return m.group(1);
    }
}
