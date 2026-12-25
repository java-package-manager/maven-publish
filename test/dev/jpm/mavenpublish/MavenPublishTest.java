package dev.jpm.mavenpublish;

import com.sun.net.httpserver.HttpServer;
import dev.jpm.api.client.Results;
import dev.jpm.api.json.Jsonc;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("unchecked")
class MavenPublishTest {
    static final String INFO = """
            { "dir": "/p", "name": "ws", "workspace": true,
              "modules": [
                { "name": "api", "group": "com.acme", "version": "1.2.0", "dir": "/p/api", "url": "https://github.com/acme/ws",
                  "description": "API", "license": "MIT", "jar": "/p/api/dist/api-1.2.0.jar",
                  "dependencies": [
                    { "key": "org.slf4j:slf4j-api", "kind": "maven", "scope": "runtime", "spec": "[2.0,3.0)", "resolved": "2.0.16",
                      "group": "org.slf4j", "artifact": "slf4j-api" },
                    { "key": "org.slf4j:slf4j-simple", "kind": "maven", "scope": "runtime", "spec": "2.0.16", "resolved": "2.0.16",
                      "group": "org.slf4j", "artifact": "slf4j-simple", "runtimeOnly": true, "exclude": ["org.slf4j:slf4j-api"] },
                    { "key": "org.lwjgl:lwjgl:natives-linux", "kind": "maven", "scope": "runtime", "spec": "3.3.4", "resolved": "3.3.4",
                      "group": "org.lwjgl", "artifact": "lwjgl", "classifier": "natives-linux" },
                    { "key": "workspace:impl", "kind": "workspace", "scope": "runtime", "spec": "*", "module": "impl",
                      "group": "com.acme", "artifact": "impl", "version": "1.2.0" },
                    { "key": "org.jspecify:jspecify", "kind": "maven", "scope": "dev", "spec": "1.0.0", "resolved": "1.0.0",
                      "group": "org.jspecify", "artifact": "jspecify", "api": true },
                    { "key": "org.projectlombok:lombok", "kind": "maven", "scope": "dev", "spec": "1.18.34", "group": "org.projectlombok", "artifact": "lombok" },
                    { "key": "org.junit.jupiter:junit-jupiter", "kind": "maven", "scope": "test", "spec": "5.11.4", "group": "org.junit.jupiter", "artifact": "junit-jupiter" }
                  ] },
                { "name": "impl", "group": "com.acme", "version": "1.2.0", "dir": "/p/impl", "dependencies": [] },
                { "name": "app", "version": "1.2.0", "dir": "/p/app", "dependencies": [
                    { "key": "github:acme/tool", "kind": "git", "scope": "runtime", "spec": "^1.0", "repository": "github:acme/tool" } ] }
              ] }
            """;

    static Project project() {
        Map<Path, Map<String, Object>> settings = Map.of(
                Path.of("/p"),
                (Map<String, Object>) Jsonc.parse("""
                        { "developers": [ { "name": "Dev" } ], "repositories": { "r": { "url": "https://r.example/releases" } } }"""),
                Path.of("/p/impl"),
                Map.of("skip", true)
        );
        return project(settings);
    }

    static Project project(Map<Path, Map<String, Object>> settings) {
        return Project.from(
                Results.project((Map<String, Object>) Jsonc.parse(INFO)),
                Map.of(),
                Map.of(),
                dir -> settings.getOrDefault(dir, Map.of())
        );
    }

    static List<String> names(List<Project.Module> modules) {
        return modules.stream().map(Project.Module::name).toList();
    }

    @Test
    void withoutARootConfigOnlyModulesWithTheirOwnArePublished() {
        Project p = project(
                Map.of(
                        Path.of("/p/api"),
                        (Map<String, Object>) Jsonc.parse("""
                                { "repositories": { "r": { "url": "https://r.example/releases" } } }""")
                )
        );
        Main.Options o = Main.parse(List.of());
        assertEquals(List.of("api"), names(Main.select(p, o)));
        assertEquals("https://r.example/releases", ((Repository.Maven) Main.repository(p, o)).url);
        assertEquals(List.of("api", "impl"), names(Main.select(project(Map.of()), o)));
        assertEquals(List.of("api"), names(Main.select(p, Main.parse(List.of("--module", "api", "--module", "impl")))));
        Main.Options impl = Main.parse(List.of("--module", "impl"));
        assertEquals(List.of(), Main.select(p, impl), "jpm-changeset names every module it releases");
    }

    @Test
    void aRepositoryThatIsNotAnObjectIsAnError() {
        PublishException e = assertThrows(PublishException.class, () -> project(Map.of(
                Path.of("/p/api"),
                (Map<String, Object>) Jsonc.parse("{ \"repositories\": { \"r\": \"https://a.example\" } }")
        )));
        assertTrue(e.getMessage().contains("repository \"r\" must be an object"), e.getMessage());
    }

    @Test
    void refusesARepositoryTwoModulesConfigureDifferently() {
        Project p = project(Map.of(
                Path.of("/p/api"),
                (Map<String, Object>) Jsonc.parse(
                        "{ \"repositories\": { \"r\": { \"url\": \"https://a.example\" } } }"
                ),
                Path.of("/p/impl"),
                (Map<String, Object>) Jsonc.parse("{ \"repositories\": { \"r\": { \"url\": \"https://b.example\" } } }")
        ));
        PublishException e = assertThrows(PublishException.class, () -> Main.repository(p, Main.parse(List.of("r"))));
        assertTrue(e.getMessage().contains("configured differently by api and impl"), e.getMessage());
    }

    @Test
    void writesPomsLikeAJavaLibrary() {
        Project p = project();
        String pom = Pom.write(p, p.module("api"));
        assertTrue(
                pom.contains("<groupId>com.acme</groupId>\n  <artifactId>api</artifactId>\n  <version>1.2.0</version>"),
                pom
        );
        assertTrue(
                pom.contains("<artifactId>slf4j-api</artifactId>\n      <version>2.0.16</version>"),
                "resolved, not the range"
        );
        assertTrue(
                pom.contains("<artifactId>slf4j-simple</artifactId>\n      <version>2.0.16</version>\n      "
                        + "<scope>runtime</scope>"),
                pom
        );
        assertTrue(
                pom.contains("<exclusion>\n          <groupId>org.slf4j</groupId>\n          "
                        + "<artifactId>slf4j-api</artifactId>"),
                pom
        );
        assertTrue(pom.contains("<classifier>natives-linux</classifier>"), pom);
        assertTrue(
                pom.contains("<artifactId>impl</artifactId>\n      <version>1.2.0</version>"),
                "workspace module by coordinates"
        );
        assertFalse(pom.contains("lombok"), "dev dependencies are not published");
        assertTrue(
                pom.contains("<artifactId>jspecify</artifactId>\n      <version>1.0.0</version>\n      "
                        + "<scope>provided</scope>"),
                "\"api\": true dev dependencies are provided"
        );
        assertTrue(
                pom.contains("<!-- do_not_remove: published-with-gradle-metadata -->"),
                "points Gradle at the .module"
        );
        assertFalse(pom.contains("junit"), "test dependencies are not published");
        assertTrue(pom.contains("<name>MIT License</name>"));
        assertTrue(
                pom.contains("<connection>scm:git:https://github.com/acme/ws.git</connection>"),
                "scm from the GitHub url"
        );
        assertTrue(pom.contains("<developer>\n      <name>Dev</name>"), "developers from the root settings");
        assertTrue(Pom.centralProblems(p.module("api")).isEmpty(), Pom.centralProblems(p.module("api")).toString());
    }

    @Test
    void settingsOverrideThePublishedNameAndGroup(@TempDir Path dir) {
        Project p = project(Map.of(
                Path.of("/p"),
                Map.of("group", "org.root", "name", "root"),
                Path.of("/p/api"),
                Map.of("group", "net.old", "name", "lib"),
                Path.of("/p/impl"),
                Map.of("name", "lib-impl")
        ));
        Project.Module m = p.module("api");
        assertEquals("net.old:lib:1.2.0", m.coordinates());
        assertEquals("org.root:lib-impl:1.2.0", p.module("impl").coordinates(), "the root's group is inherited");
        assertEquals("org.root:app:1.2.0", p.module("app").coordinates(), "the root's name is not");
        assertEquals(
                List.of("api"),
                names(Main.select(p, Main.parse(List.of("--module", "api")))),
                "still named api in the workspace"
        );
        assertEquals("net/old/lib", Repository.groupPath(m));
        assertEquals("lib-1.2.0", Artifacts.base(m));
        String pom = Pom.write(p, m);
        assertTrue(pom.contains("<groupId>net.old</groupId>\n  <artifactId>lib</artifactId>"), pom);
        assertTrue(
                pom.contains("<groupId>org.root</groupId>\n      <artifactId>lib-impl</artifactId>"),
                "siblings by published coordinates"
        );
        Path jar = dir.resolve("lib-1.2.0.jar");
        Artifacts.write(jar, "jar".getBytes(StandardCharsets.UTF_8));
        String module = GradleModule.write(m, Pom.dependencies(p, m), new GradleModule.Files(jar, null, null));
        Map<String, Object> component =
                (Map<String, Object>) ((Map<String, Object>) Jsonc.parse(module)).get("component");
        assertEquals("net.old", component.get("group"));
        assertEquals("lib", component.get("module"));
    }

    @Test
    void refusesBadOrEqualCoordinates() {
        assertThrows(PublishException.class, () -> project(Map.of(Path.of("/p/api"), Map.of("name", "a/b"))));
        Project same =
                project(Map.of(Path.of("/p/api"), Map.of("name", "lib"), Path.of("/p/impl"), Map.of("name", "lib")));
        PublishException e = assertThrows(PublishException.class, () -> Main.select(same, Main.parse(List.of())));
        assertTrue(e.getMessage().contains("api and impl are both published as com.acme:lib;"), e.getMessage());
        assertThrows(
                PublishException.class,
                () -> Main.select(same, Main.parse(List.of("--module", "api"))),
                "although only one is published now"
        );
        Project skipped = project(Map.of(
                Path.of("/p/api"),
                Map.of("name", "lib"),
                Path.of("/p/impl"),
                Map.of("name", "lib", "skip", true)
        ));
        assertEquals(List.of("api"), names(Main.select(skipped, Main.parse(List.of()))));
        Project versions = Project.from(
                Results.project(
                        (Map<String, Object>) Jsonc.parse(INFO.replace(
                                "\"impl\", \"group\": \"com.acme\", \"version\": \"1.2.0\"",
                                "\"impl\", \"group\": \"com.acme\", \"version\": \"2.0.0\""
                        ))
                ),
                Map.of(),
                Map.of(),
                dir -> dir.equals(Path.of("/p/impl"))
                        ? Map.of("name", "api")
                        : dir.equals(Path.of("/p/api")) ? Map.of("sign", false) : Map.of()
        );
        assertEquals("2.0.0", versions.module("impl").version());
        assertThrows(
                PublishException.class,
                () -> Main.select(versions, Main.parse(List.of())),
                "although their versions differ"
        );
    }

    @Test
    void refusesWhatMavenUsersCannotResolve() {
        Project p = project();
        PublishException e = assertThrows(PublishException.class, () -> Pom.write(p, p.module("app")));
        assertTrue(e.getMessage().contains("github:acme/tool is a Git dependency"), e.getMessage());
        assertTrue(Pom.centralProblems(p.module("app")).stream().anyMatch(x -> x.key().equals("group")));
    }

    @Test
    void selectsModulesWithAGroup() {
        Project p = project();
        Main.Options all = Main.parse(new ArrayList<>());
        assertEquals(
                List.of("api"),
                Main.select(p, all).stream().map(Project.Module::name).toList(),
                "impl is skipped, app has no group"
        );
        Main.Options one = Main.parse(new ArrayList<>(List.of("--module", "api")));
        assertEquals(List.of("api"), Main.select(p, one).stream().map(Project.Module::name).toList());
        Repository r = Main.repository(p, all);
        assertEquals("https://r.example/releases", ((Repository.Maven) r).url);
        assertTrue(Main.repository(p, Main.parse(new ArrayList<>(List.of("central")))) instanceof Repository.Central);
        assertTrue(Main.repository(p, Main.parse(List.of("--repository", "central"))) instanceof Repository.Central);
        assertEquals("central", Main.parse(List.of("central", "--repository=central")).repository());
        assertThrows(PublishException.class, () -> Main.parse(List.of("r", "--repository", "central")));
        assertThrows(
                PublishException.class,
                () -> Main.parse(List.of("--no-build")),
                "jpm builds first (\"requires\")"
        );
    }

    @Test
    void passesOverModulesItHasNothingToDoFor() {
        Project p = project();
        assertEquals(List.of(), Main.select(p, Main.parse(List.of("--module", "app"))), "app has no group");
        assertEquals(List.of(), Main.select(p, Main.parse(List.of("--module", "impl"))), "impl is skipped");
        assertEquals(List.of("api"), names(Main.select(p, Main.parse(List.of("--module", "app", "--module", "api")))));
        assertThrows(PublishException.class, () -> Main.select(p, Main.parse(List.of("--module", "nope"))));
        Project none = Project.from(
                Results.project(
                        (Map<String, Object>) Jsonc.parse("""
                                { "dir": "/q", "name": "plugin", "workspace": false,
                                  "modules": [ { "name": "plugin", "version": "1.0.0", "dir": "/q", "dependencies": [] } ] }""")
                ),
                Map.of(),
                Map.of(),
                dir -> Map.of()
        );
        assertEquals(
                List.of(),
                Main.select(none, Main.parse(List.of())),
                "a plugin without a group is for other extensions"
        );
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream before = System.err;
        System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
        try {
            Main.select(p, Main.parse(List.of()));
            Main.select(p, Main.parse(List.of("--module", "app")));
        } finally {
            System.setErr(before);
        }
        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }

    @Test
    void mergesMetadata() {
        ZonedDateTime t = ZonedDateTime.of(2026, 1, 2, 3, 4, 5, 0, ZoneOffset.UTC);
        String first = Repository.Metadata.merge(null, "g", "a", "1.0.0", t);
        String second = Repository.Metadata.merge(first, "g", "a", "1.1.0-SNAPSHOT", t);
        String third = Repository.Metadata.merge(second, "g", "a", "1.0.0", t);
        assertTrue(third.contains("<latest>1.1.0-SNAPSHOT</latest>"));
        assertTrue(third.contains("<release>1.0.0</release>"), "snapshots are never the release");
        assertEquals(2, third.split("<version>", -1).length - 1, "no duplicates");
        assertTrue(third.contains("<lastUpdated>20260102030405</lastUpdated>"));
    }

    @Test
    void writesGradleModuleMetadata(@TempDir Path dir) {
        Project p = project();
        Project.Module m = p.module("api");
        Path jar = dir.resolve("api-1.2.0.jar");
        Artifacts.write(jar, "jar".getBytes(StandardCharsets.UTF_8));
        Path src = dir.resolve("api-1.2.0-sources.jar");
        Artifacts.write(src, "src".getBytes(StandardCharsets.UTF_8));
        String text = GradleModule.write(m, Pom.dependencies(p, m), new GradleModule.Files(jar, src, null));
        Map<String, Object> json = (Map<String, Object>) Jsonc.parse(text);
        assertEquals("1.1", json.get("formatVersion"));
        assertEquals(
                Map.of(
                        "group",
                        "com.acme",
                        "module",
                        "api",
                        "version",
                        "1.2.0",
                        "attributes",
                        Map.of("org.gradle.status", "release")
                ),
                json.get("component")
        );
        Map<String, List<String>> deps = new LinkedHashMap<>();
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (Object o : (List<Object>) json.get("variants")) {
            Map<String, Object> v = (Map<String, Object>) o;
            byName.put((String) v.get("name"), v);
            List<String> names = new ArrayList<>();
            for (Object d : (List<Object>) v.getOrDefault("dependencies", List.of()))
                names.add((String) ((Map<String, Object>) d).get("module"));
            deps.put((String) v.get("name"), names);
        }
        assertEquals(List.of("apiElements", "runtimeElements", "sourcesElements"), List.copyOf(byName.keySet()));
        assertEquals(
                List.of("slf4j-api", "lwjgl", "impl", "jspecify"),
                deps.get("apiElements"),
                "compiled against, not run with"
        );
        assertEquals(List.of("slf4j-api", "slf4j-simple", "lwjgl", "impl"), deps.get("runtimeElements"), "run with");
        Map<String, Object> attrs = (Map<String, Object>) byName.get("apiElements").get("attributes");
        assertEquals("java-api", attrs.get("org.gradle.usage"));
        Map<String, Object> file =
                (Map<String, Object>) ((List<Object>) byName.get("runtimeElements").get("files")).get(0);
        assertEquals("api-1.2.0.jar", file.get("url"));
        assertEquals(new BigDecimal(3), file.get("size"));
        assertEquals(Artifacts.checksums("jar".getBytes(StandardCharsets.UTF_8)).get("sha256"), file.get("sha256"));
        Map<String, Object> simple =
                (Map<String, Object>) ((List<Object>) byName.get("runtimeElements").get("dependencies")).get(1);
        assertEquals(Map.of("requires", "2.0.16"), simple.get("version"));
        assertEquals(List.of(Map.of("group", "org.slf4j", "module", "slf4j-api")), simple.get("excludes"));
        Map<String, Object> lwjgl =
                (Map<String, Object>) ((List<Object>) byName.get("apiElements").get("dependencies")).get(1);
        assertEquals(
                "natives-linux",
                ((Map<String, Object>) ((Map<String, Object>) lwjgl.get("thirdPartyCompatibility"))
                        .get("artifactSelector"))
                        .get("classifier")
        );
    }

    private static Repository.Upload upload(Path dir, Project.Module m) {
        Map<String, Path> files = new LinkedHashMap<>();
        String base = Repository.groupPath(m) + "/" + m.version() + "/" + m.name() + "-" + m.version();
        for (String ext : List.of(".jar", ".pom")) {
            Path f = dir.resolve(m.name() + ext);
            Artifacts.write(f, ("content of " + ext).getBytes(StandardCharsets.UTF_8));
            files.put(base + ext, f);
        }
        return new Repository.Upload(m, files);
    }

    @Test
    void uploadsToAMavenRepositoryOverHttp(@TempDir Path dir) throws IOException {
        Map<String, byte[]> stored = new ConcurrentHashMap<>();
        List<String> auth = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/repo/", ex -> {
            String path = ex.getRequestURI().getPath().substring("/repo/".length());
            auth.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            if (ex.getRequestMethod().equals("PUT")) {
                stored.put(path, ex.getRequestBody().readAllBytes());
                ex.sendResponseHeaders(201, -1);
            } else {
                byte[] b = stored.get(path);
                if (b == null) ex.sendResponseHeaders(404, -1);
                else {
                    ex.sendResponseHeaders(200, b.length);
                    ex.getResponseBody().write(b);
                }
            }
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/repo";
            Project.Module api = project().module("api");
            new Repository.Maven("test", url).publish(List.of(upload(dir, api)));
            assertTrue(stored.containsKey("com/acme/api/1.2.0/api-1.2.0.jar"));
            assertTrue(stored.containsKey("com/acme/api/1.2.0/api-1.2.0.jar.sha512"));
            assertTrue(new String(stored.get("com/acme/api/maven-metadata.xml"), StandardCharsets.UTF_8)
                    .contains("<release>1.2.0</release>"));
            assertEquals(
                    Artifacts.checksums("content of .jar".getBytes(StandardCharsets.UTF_8)).get("sha1"),
                    new String(stored.get("com/acme/api/1.2.0/api-1.2.0.jar.sha1"), StandardCharsets.UTF_8)
            );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sourcesAndJavadocCoverEverySourceFolder(@TempDir Path dir) throws IOException {
        Path main = dir.resolve("src/main/java");
        Path generated = dir.resolve("src/generated/java");
        Path resources = dir.resolve("src/main/resources");
        Files.createDirectories(main.resolve("com/acme"));
        Files.createDirectories(generated.resolve("com/acme/gen"));
        Files.createDirectories(resources);
        Files.writeString(
                main.resolve("com/acme/Api.java"),
                "package com.acme;\n\n/** Uses a generated type. */\npublic interface Api {\n    /** @return it */\n   "
                        + " com.acme.gen.Keys keys();\n}\n"
        );
        Files.writeString(
                generated.resolve("com/acme/gen/Keys.java"),
                "package com.acme.gen;\n\n/** Generated. */\npublic final class Keys {\n    private Keys() {\n    "
                        + "}\n}\n"
        );
        Files.writeString(resources.resolve("data.json"), "{}");
        Project.Module a = project().module("api");
        Project.Module m = new Project.Module(
                a.name(),
                a.group(),
                a.version(),
                dir,
                a.visibility(),
                a.description(),
                a.license(),
                a.url(),
                List.of(main, generated),
                List.of(resources),
                a.jar(),
                Path.of(System.getProperty("java.home")),
                null,
                a.dependencies(),
                a.settings(),
                List.of(),
                null,
                false,
                null
        );

        Path sources = Artifacts.sourcesJar(m, dir.resolve("out/api-sources.jar"));
        try (JarFile jar = new JarFile(sources.toFile())) {
            assertNotNull(jar.getEntry("com/acme/Api.java"));
            assertNotNull(jar.getEntry("com/acme/gen/Keys.java"));
            assertNotNull(jar.getEntry("data.json"));
        }
        Path javadoc = Artifacts.javadocJar(m, dir.resolve("out/api-javadoc.jar"), dir.resolve("work"));
        try (JarFile jar = new JarFile(javadoc.toFile())) {
            assertNotNull(jar.getEntry("com/acme/Api.html"));
            assertNotNull(jar.getEntry("com/acme/gen/Keys.html"));
        }
    }

    private static Project.Module withJavadoc(Path dir, Object javadoc) {
        Project.Module a = project().module("api");
        return new Project.Module(
                a.name(),
                a.group(),
                a.version(),
                dir,
                a.visibility(),
                a.description(),
                a.license(),
                a.url(),
                List.of(dir.resolve("src")),
                List.of(),
                a.jar(),
                Path.of(System.getProperty("java.home")),
                null,
                a.dependencies(),
                javadoc == null ? Map.of() : Map.of("javadoc", javadoc),
                List.of(),
                null,
                false,
                null
        );
    }

    @Test
    void javadocObjectTurnsItOnAndAddsTags(@TempDir Path dir) throws IOException {
        assertNull(withJavadoc(dir, null).javadoc());
        assertFalse(withJavadoc(dir, false).javadoc());
        assertTrue(withJavadoc(dir, true).javadoc());
        assertTrue(withJavadoc(dir, Map.of()).javadoc());
        Project.Module m = withJavadoc(dir, Map.of("tags", Map.of("apiNote", "a:API Note:")));
        assertTrue(m.javadoc());
        Files.createDirectories(dir.resolve("src"));
        Files.writeString(
                dir.resolve("src/Api.java"),
                "/**\n * A type.\n *\n * @apiNote read me\n */\npublic interface Api {\n}\n"
        );
        Path out = Artifacts.javadocJar(m, dir.resolve("out/api-javadoc.jar"), dir.resolve("work"));
        try (JarFile jar = new JarFile(out.toFile())) {
            String html =
                    new String(jar.getInputStream(jar.getEntry("Api.html")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(html.contains("API Note:"), html);
            assertTrue(html.contains("read me"), html);
        }
    }

    @Test
    void modulesInheritJavadocUnlessTheyTurnItOff() {
        Map<String, Object> root = Map.of("javadoc", Map.of("tags", Map.of("apiNote", "a:API Note:")));
        Project p = project(Map.of(
                Path.of("/p"),
                root,
                Path.of("/p/api"),
                Map.of("javadoc", Map.of("tags", Map.of("implSpec", "a:Spec:"))),
                Path.of("/p/impl"),
                Map.of("javadoc", true),
                Path.of("/p/app"),
                Map.of("javadoc", false)
        ));
        assertEquals(List.of("apiNote:a:API Note:", "implSpec:a:Spec:"), p.module("api").javadocTags());
        assertEquals(List.of("apiNote:a:API Note:"), p.module("impl").javadocTags());
        assertFalse(p.module("app").javadoc());
        assertEquals(List.of(), p.module("app").javadocTags());

        p = project(Map.of(
                Path.of("/p"),
                root,
                Path.of("/p/api"),
                Map.of("javadoc", Map.of("tags", Map.of("apiNote", "a:Note:"))),
                Path.of("/p/impl"),
                Map.of("javadoc", Map.of())
        ));
        assertEquals(List.of("apiNote:a:Note:"), p.module("api").javadocTags(), "the module's tag wins");
        assertEquals(List.of("apiNote:a:API Note:"), p.module("impl").javadocTags());
        assertEquals(List.of("apiNote:a:API Note:"), p.module("app").javadocTags(), "inherited without a setting");

        p = project(Map.of(Path.of("/p"), Map.of("javadoc", false), Path.of("/p/api"), Map.of("javadoc", Map.of())));
        assertTrue(p.module("api").javadoc(), "a module turns on what the root turns off");
        assertFalse(p.module("impl").javadoc());
    }

    @Test
    void rejectsWrongJavadocSettings() {
        for (Object wrong : List.of(
                "yes",
                Map.of("enabled", false),
                Map.of("tags", List.of()),
                Map.of("tags", Map.of("apiNote", true)),
                Map.of("tags", Map.of("apiNote", "API Note")),
                Map.of("tags", Map.of("api:note", "a:API Note:"))
        ))
            assertThrows(
                    PublishException.class,
                    () -> project(Map.of(Path.of("/p/api"), Map.of("javadoc", wrong))),
                    wrong.toString()
            );
    }

    @Test
    void uploadsEachSnapshotUnderItsOwnName(@TempDir Path dir) {
        Project.Module a = project().module("api");
        Project.Module m = new Project.Module(
                a.name(),
                a.group(),
                "1.3.0-SNAPSHOT",
                a.dir(),
                a.visibility(),
                a.description(),
                a.license(),
                a.url(),
                a.sourceDirs(),
                a.resourceDirs(),
                a.jar(),
                a.javaHome(),
                a.release(),
                a.dependencies(),
                a.settings(),
                a.compileClasspath(),
                a.compileModuleOptions(),
                a.ownSettings(),
                null
        );
        Path repo = dir.resolve("repo");
        String base = Repository.groupPath(m) + "/1.3.0-SNAPSHOT/api-1.3.0-SNAPSHOT";
        Map<String, Path> files = new LinkedHashMap<>();
        for (String ext : List.of(".jar", "-sources.jar", ".pom", ".module")) {
            Path f = dir.resolve("f" + ext);
            Artifacts.write(
                    f,
                    (ext.equals(".module")
                            ? "{ \"url\": \"api-1.3.0-SNAPSHOT.jar\", \"version\": \"1.3.0-SNAPSHOT\" }"
                            : "x")
                            .getBytes(StandardCharsets.UTF_8)
            );
            files.put(base + ext, f);
        }
        Repository.Maven maven = new Repository.Maven("test", repo.toUri().toString());
        maven.publish(List.of(new Repository.Upload(m, files)));
        maven.publish(List.of(new Repository.Upload(m, files)));
        Path version = repo.resolve("com/acme/api/1.3.0-SNAPSHOT");
        String meta = new String(Artifacts.read(version.resolve("maven-metadata.xml")), StandardCharsets.UTF_8);
        assertTrue(meta.contains("<buildNumber>2</buildNumber>"), meta);
        Matcher v = Pattern.compile("<value>(1\\.3\\.0-\\d{8}\\.\\d{6}-2)</value>").matcher(meta);
        assertTrue(v.find(), meta);
        String unique = v.group(1);
        assertTrue(meta.contains("<classifier>sources</classifier>"), meta);
        assertTrue(meta.contains("<extension>module</extension>"), meta);
        assertTrue(Files.exists(version.resolve("api-" + unique + ".jar")));
        assertTrue(Files.exists(version.resolve("api-" + unique + "-sources.jar.sha1")));
        assertTrue(Files.notExists(version.resolve("api-1.3.0-SNAPSHOT.jar")), "no file under the plain snapshot name");
        String module =
                new String(Artifacts.read(version.resolve("api-" + unique + ".module")), StandardCharsets.UTF_8);
        assertTrue(
                module.contains("\"api-" + unique + ".jar\"") && module.contains("\"version\": \"1.3.0-SNAPSHOT\""),
                module
        );
        assertTrue(
                new String(Artifacts.read(repo.resolve("com/acme/api/maven-metadata.xml")), StandardCharsets.UTF_8)
                        .contains("<version>1.3.0-SNAPSHOT</version>")
        );
    }

    @Test
    void explainsRefusedCredentials(@TempDir Path dir) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.sendResponseHeaders(401, -1);
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/repo";
            PublishException e = assertThrows(
                    PublishException.class,
                    () -> new Repository.Maven("myrepo", url).publish(List.of(upload(dir, project().module("api"))))
            );
            assertTrue(e.getMessage().contains("MAVEN_PUBLISH_MYREPO_USERNAME"), e.getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void jarsAreTheSameBytesInEveryTimeZone(@TempDir Path dir) throws IOException {
        Path src = dir.resolve("src/a/A.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, "package a; class A {}");
        TimeZone before = TimeZone.getDefault();
        try {
            for (String zone : List.of("UTC", "Pacific/Kiritimati")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                Artifacts.writeJar(dir.resolve(zone.replace('/', '-') + ".jar"), Map.of("a/A.java", src));
            }
        } finally {
            TimeZone.setDefault(before);
        }
        assertEquals(-1, Files.mismatch(dir.resolve("UTC.jar"), dir.resolve("Pacific-Kiritimati.jar")));
    }

    @Test
    void bundlesForMavenCentral(@TempDir Path dir) throws IOException {
        Project.Module api = project().module("api");
        Path zip = dir.resolve("bundle.zip");
        Repository.Central.zip(List.of(upload(dir, api)), zip);
        List<String> names = new ArrayList<>();
        try (var z = new ZipFile(zip.toFile())) {
            z.stream().forEach(e -> names.add(e.getName()));
        }
        assertTrue(names.contains("com/acme/api/1.2.0/api-1.2.0.jar"));
        assertTrue(names.contains("com/acme/api/1.2.0/api-1.2.0.jar.md5"));
        assertTrue(names.contains("com/acme/api/1.2.0/api-1.2.0.pom.sha1"));
        byte[] body = Repository.Central.multipart("B", "bundle", "b.zip", new byte[]{1, 2});
        String head = new String(body, 0, 120, StandardCharsets.ISO_8859_1);
        assertTrue(head.startsWith("--B\r\nContent-Disposition: form-data; name=\"bundle\"; filename=\"b.zip\""), head);
    }

    @Test
    void uploadsToTheCentralPortal(@TempDir Path dir) throws IOException {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/publisher/", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            byte[] body = ex.getRequestBody().readAllBytes();
            seen.add(ex.getRequestURI().getPath() + " " + auth
                    + " " + new String(body, StandardCharsets.ISO_8859_1).contains("name=\"bundle\""));
            byte[] out =
                    (ex.getRequestURI().getPath().endsWith("/upload")
                            ? "dep-123"
                            : "{\"deploymentId\": \"dep-123\", \"deploymentState\": \"PUBLISHED\"}")
                            .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(ex.getRequestURI().getPath().endsWith("/upload") ? 201 : 200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        System.setProperty("maven.publish.c.username", "user");
        System.setProperty("maven.publish.c.password", "token");
        try {
            Repository.Central c =
                    new Repository.Central("c", "http://127.0.0.1:" + server.getAddress().getPort(), "automatic", true);
            List<Repository.Upload> uploads = List.of(upload(dir, project().module("api")));
            c.bundle = dir.resolve("bundle.zip");
            Repository.Central.zip(uploads, c.bundle);
            c.publish(uploads);
            String bearer =
                    "Bearer " + Base64.getEncoder().encodeToString("user:token".getBytes(StandardCharsets.UTF_8));
            assertEquals("/api/v1/publisher/upload " + bearer + " true", seen.get(0));
            assertTrue(seen.get(1).startsWith("/api/v1/publisher/status " + bearer), seen.toString());
        } finally {
            System.clearProperty("maven.publish.c.username");
            System.clearProperty("maven.publish.c.password");
            server.stop(0);
        }
    }

    @Test
    void writesToFolderRepositoriesAndRefusesReplacingReleases(@TempDir Path dir) {
        Path repo = dir.resolve("repo");
        Project.Module api = project().module("api");
        Repository.Maven folder = new Repository.Maven("folder", repo.toUri().toString());
        folder.publish(List.of(upload(dir, api)));
        assertTrue(Files.exists(repo.resolve("com/acme/api/1.2.0/api-1.2.0.pom.sha256")));
        assertThrows(PublishException.class, () -> folder.publish(List.of(upload(dir, api))));
        Repository.Maven local = new Repository.Maven("local", repo.toUri().toString(), true);
        local.publish(List.of(upload(dir, api)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDescriptorListsEveryOptionOfTheHelp() throws IOException {
        Map<String, Object> manifest = (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("project.jsonc")));
        Map<String, Object> commands =
                (Map<String, Object>) ((Map<String, Object>) manifest.get("extension")).get("commands");
        Map<String, Object> options =
                (Map<String, Object>) ((Map<String, Object>) commands.get("maven-publish")).get("options");
        Matcher m = Pattern.compile("(?m)^\\s+(--[a-z-]+)").matcher(Main.HELP);
        List<String> help = new ArrayList<>();
        while (m.find()) help.add(m.group(1));
        Matcher pair = Pattern.compile("/ (--[a-z-]+)").matcher(Main.HELP);
        while (pair.find()) help.add(pair.group(1));
        assertFalse(help.isEmpty());
        assertEquals(new TreeSet<>(help), new TreeSet<>(options.keySet()));
        for (Object option : options.values()) {
            assertTrue(((Map<String, Object>) option).get("description") instanceof String, String.valueOf(option));
            assertTrue(((Map<String, Object>) option).get("repeatable") instanceof Boolean, String.valueOf(option));
        }
        Map<String, Object> command = (Map<String, Object>) commands.get("maven-publish");
        assertEquals(List.of("java:" + Main.class.getName()), command.get("run"));
        assertEquals(List.of("build"), command.get("requires"));
        assertEquals(List.of("publish"), command.get("aliases"));
        assertEquals("java-package-manager/maven-publish", ((Map<String, Object>) manifest.get("extension")).get("id"));
    }

    private static Map<String, Object> at(Map<String, Object> schema, String... path) {
        Map<String, Object> value = schema;
        for (String key : path) value = (Map<String, Object>) value.get(key);
        return value;
    }

    private static Set<String> keysRead(String file, String pattern) throws IOException {
        Set<String> keys = new TreeSet<>();
        Matcher m =
                Pattern.compile(pattern).matcher(Files.readString(Path.of("src/dev/jpm/mavenpublish").resolve(file)));
        while (m.find()) keys.add(m.group(1));
        return keys;
    }

    @Test
    void theSchemaListsEverySettingThatIsRead() throws IOException {
        Map<String, Object> schema =
                (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("maven-publish.schema.json")));
        Set<String> read = new TreeSet<>();
        for (String file : List.of("Main.java", "Pom.java", "Project.java"))
            read.addAll(keysRead(file, "(?:\\bsettings\\(?\\)?\\.get|\\bs\\.get|\\bcoordinate)\\(\"([A-Za-z]+)\""));
        Set<String> listed = new TreeSet<>(at(schema, "properties").keySet());
        listed.remove("$schema");
        assertEquals(read, listed);
        assertEquals(
                keysRead("Main.java", "\\bcfg\\.get(?:OrDefault)?\\(\"([A-Za-z]+)\""),
                new TreeSet<>(at(schema, "definitions", "repository", "properties").keySet())
        );
    }

    @Test
    void theReadmeLinksTheSchemaOfTheLatestRelease() throws IOException {
        assertTrue(Files.readString(Path.of("README.md")).contains(
                "https://github.com/java-package-manager/maven-publish/releases/latest/download/maven-publish.schema.json"
        ));
    }

    private static List<Settings.Problem> checkSettings(Path dir, String text) throws IOException {
        Path file = dir.resolve(Project.FILE);
        Files.writeString(file, text);
        return Settings.read(file, Project.FILE).problems();
    }

    private static String problem(List<Settings.Problem> problems, int line) {
        return problems.stream()
                .filter(p -> Integer.valueOf(line).equals(p.line()))
                .map(Settings.Problem::message)
                .findFirst()
                .orElse("none at line " + line + " in " + problems);
    }

    @Test
    void checksSettingsAtTheirLines(@TempDir Path dir) throws IOException {
        List<Settings.Problem> problems = checkSettings(dir, """
                {
                  "repositorys": {},
                  "sign": "yes",
                  "repositories": {
                    "a": "https://a.example",
                    "b": { "type": "nexus",
                           "url": "ftp://b.example" },
                    "c": { "snapshots": "https://c.example/snapshots" }
                  },
                  "developers": [ { "nick": "me" } ],
                  "javadoc": { "tags": { "apiNote": "API Note" } },
                  "group": "com/example"
                }""");
        assertTrue(problem(problems, 2).startsWith("unknown key \"repositorys\""), problem(problems, 2));
        assertEquals("\"sign\" must be true or false", problem(problems, 3));
        assertEquals("repository \"a\" must be an object", problem(problems, 5));
        assertEquals("repository \"b\": \"type\" must be \"maven\" or \"central\"", problem(problems, 6));
        assertEquals("repository \"b\": \"url\" must be an http(s):// or file:// URL", problem(problems, 7));
        assertEquals("repository \"c\" has no \"url\"", problem(problems, 8));
        assertTrue(problem(problems, 10).startsWith("unknown key \"nick\" in a developer"), problem(problems, 10));
        assertTrue(problem(problems, 11).startsWith("javadoc tag \"apiNote\""), problem(problems, 11));
        assertTrue(problem(problems, 12).startsWith("\"group\" must be a Maven group id"), problem(problems, 12));
        assertEquals(9, problems.size(), problems.toString());
        assertTrue(problems.stream().allMatch(p -> p.error() && p.file().equals(Project.FILE)));

        Settings.Problem broken = checkSettings(dir, "{\n  \"sign\": true\n  \"skip\": true\n}").getFirst();
        assertEquals(3, broken.line(), broken.toString());
        assertEquals(List.of(), checkSettings(dir, """
                { "$schema": "https://example.com/s.json", "repositories": { "central": { "type": "central", "publishingType": "user_managed" },
                  "r": { "url": "https://r.example", "snapshots": "file:///tmp/s" } }, "developers": [ { "name": "Me", "email": "me@example.com" } ],
                  "scm": "https://github.com/me/x", "sources": true, "javadoc": { "tags": {} }, "sign": true, "skip": false,
                  "name": "x", "group": "com.example" }"""));
        checkSettings(dir, "{\n  \"sign\": \"yes\"\n}");
        PublishException e =
                assertThrows(PublishException.class, () -> Project.settings(dir), "publishing refuses it too");
        assertTrue(e.getMessage().endsWith(Project.FILE + ":2: \"sign\" must be true or false"), e.getMessage());
    }

    private static dev.jpm.api.model.Project model(Path dir, String description, String extraDependency) {
        String d = Jsonc.quote(dir.toString()), api = Jsonc.quote(dir.resolve("api").toString());
        return Results.project(
                (Map<String, Object>) Jsonc.parse(
                        """
                                { "dir": %s, "name": "ws", "workspace": true,
                                  "modules": [
                                    { "name": "api", "group": "com.acme", "version": "1.0.0", "dir": %s, %s
                                      "dependencies": [ %s ] },
                                    { "name": "tool", "version": "1.0.0", "dir": %s, "dependencies": [] } ] }""".formatted(
                                d,
                                api,
                                description,
                                extraDependency,
                                Jsonc.quote(dir.resolve("tool").toString())
                        )
                )
        );
    }

    private static final String COMPLETE =
            "\"description\": \"API\", \"license\": \"MIT\", \"url\": \"https://github.com/acme/ws\",";

    @Test
    void checkPassesWhatPublishingTakes(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("api"));
        Files.writeString(dir.resolve(Project.FILE), """
                { "repositories": { "central": { "type": "central" } }, "developers": [ { "name": "Dev" } ] }""");
        assertEquals(List.of(), Check.problems(model(dir, COMPLETE, ""), Main.parse(List.of())));
        Files.writeString(dir.resolve("api").resolve(Project.FILE), "{ \"skip\": true }");
        assertEquals(List.of(), Check.problems(model(dir, "", ""), Main.parse(List.of())), "nothing to publish");
    }

    @Test
    void checkReportsWhatPublishingAndMavenCentralRequire(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("api"));
        Files.writeString(dir.resolve(Project.FILE), """
                {
                  "repositories": { "central": { "type": "central" } },
                  "sign": false,
                  "sources": false
                }""");
        List<Settings.Problem> problems = Check.problems(model(dir, "", """
                { "key": "github:acme/tool", "kind": "git", "scope": "runtime", "spec": "^1.0", "repository": "github:acme/tool" }"""), Main.parse(List.of()));
        Settings.Problem git = problems.stream()
                .filter(p -> p.message().contains("Git dependency"))
                .findFirst()
                .orElseThrow();
        assertEquals("api/project.jsonc", git.file());
        for (String key : List.of("description", "url", "license")) {
            Settings.Problem p = problems.stream()
                    .filter(x -> x.message().startsWith("api: Maven Central requires \"" + key + "\""))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(key + " in " + problems));
            assertTrue(p.error());
            assertEquals("api/project.jsonc", p.file());
        }
        Settings.Problem developers = problems.stream()
                .filter(p -> p.message().contains("\"developers\""))
                .findFirst()
                .orElseThrow();
        assertEquals(Project.FILE, developers.file());
        assertNull(developers.line());
        Settings.Problem sign =
                problems.stream().filter(p -> p.message().contains("signatures")).findFirst().orElseThrow();
        assertEquals(List.of("error", Project.FILE, 3), List.of(sign.severity(), sign.file(), sign.line()));
        Settings.Problem sources =
                problems.stream().filter(p -> p.message().contains("sources jar")).findFirst().orElseThrow();
        assertEquals(List.of("warning", Project.FILE, 4), List.of(sources.severity(), sources.file(), sources.line()));
        assertEquals(8, problems.size(), problems.toString());

        Files.writeString(
                dir.resolve(Project.FILE),
                "{ \"repositories\": { \"r\": { \"url\": \"https://r.example\" } } }"
        );
        assertEquals(
                List.of(),
                Check.problems(model(dir, "", ""), Main.parse(List.of())),
                "Maven Central's rules apply to Maven Central only"
        );
        Settings.Problem named =
                Check.problems(model(dir, "", ""), Main.parse(List.of("--repository", "s"))).getFirst();
        assertEquals("No repository named \"s\"; configured: r", named.message());
        assertTrue(
                Check.problems(model(dir, "", ""), Main.parse(List.of("--repository", "central")))
                        .stream()
                        .anyMatch(p -> p.message().contains("\"description\"")),
                "central needs no configuration"
        );
        Files.delete(dir.resolve(Project.FILE));
        Settings.Problem nowhere = Check.problems(model(dir, COMPLETE, ""), Main.parse(List.of())).getFirst();
        assertEquals("warning", nowhere.severity(), nowhere.toString());
    }

    @Test
    void checkWritesItsProblemsForJpm(@TempDir Path dir) throws IOException {
        Path report = dir.resolve("problems.json");
        assertEquals(0, Check.report(List.of(), report.toString()));
        assertEquals(List.of(), Jsonc.parse(Files.readString(report)));
        assertEquals(
                0,
                Check.report(List.of(Settings.Problem.warning("w", null, null, null)), report.toString()),
                "warnings pass"
        );
        assertEquals(
                1,
                Check.report(
                        List.of(
                                Settings.Problem.error("bad", "api/" + Project.FILE, 3, "fix it"),
                                Settings.Problem.warning("w", null, null, null)
                        ),
                        report.toString()
                )
        );
        assertEquals(
                List.of(
                        Map.of(
                                "severity",
                                "error",
                                "message",
                                "bad",
                                "file",
                                "api/" + Project.FILE,
                                "line",
                                new BigDecimal(3),
                                "hint",
                                "fix it"
                        ),
                        Map.of("severity", "warning", "message", "w")
                ),
                Jsonc.parse(Files.readString(report))
        );
    }

    @Test
    void theManifestDeclaresTheCheckAndTheSettings() throws IOException {
        Map<String, Object> extension =
                (Map<String, Object>) ((Map<String, Object>) Jsonc.parse(Files.readString(Path.of("project.jsonc"))))
                        .get("extension");
        Map<String, Object> config =
                (Map<String, Object>) ((Map<String, Object>) extension.get("checks")).get("config");
        assertEquals(List.of("java:" + Main.class.getName(), "--check-config"), config.get("run"));
        assertEquals(Map.of("file", Project.FILE, "schema", "maven-publish.schema.json"), extension.get("settings"));
        Map<String, Object> schema =
                (Map<String, Object>) Jsonc.parse(Files.readString(Path.of("maven-publish.schema.json")));
        assertEquals(new TreeSet<>(Settings.KEYS), new TreeSet<>(at(schema, "properties").keySet()));
        assertEquals(
                new TreeSet<>(Settings.REPOSITORY_KEYS),
                new TreeSet<>(at(schema, "definitions", "repository", "properties").keySet())
        );
        assertEquals(
                new TreeSet<>(Settings.DEVELOPER_KEYS),
                new TreeSet<>(at(schema, "definitions", "developer", "properties").keySet())
        );
    }
}
