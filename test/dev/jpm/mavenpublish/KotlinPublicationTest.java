package dev.jpm.mavenpublish;

import dev.jpm.api.client.Results;
import dev.jpm.api.json.Jsonc;
import dev.jpm.api.model.KotlinLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a Kotlin Multiplatform module is published as.
 */
@SuppressWarnings("unchecked")
class KotlinPublicationTest {
    private static final String STDLIB = """
            { "key": "org.jetbrains.kotlin:kotlin-stdlib", "kind": "maven", "scope": "runtime", "spec": "^2.4", "resolved": "2.4.20",
              "group": "org.jetbrains.kotlin", "artifact": "kotlin-stdlib" }""";
    private static final String SIBLING = """
            { "key": "workspace:base", "kind": "workspace", "scope": "runtime", "spec": "*", "module": "base",
              "group": "com.acme", "artifact": "base" }""";
    private static final String BROWSER = """
            { "key": "org.jetbrains.kotlinx:kotlinx-browser", "kind": "maven", "scope": "runtime", "spec": "0.5.0",
              "resolved": "0.5.0", "group": "org.jetbrains.kotlinx", "artifact": "kotlinx-browser" }""";

    private static Map<String, Object> json(String text) {
        return (Map<String, Object>) Jsonc.parse(text);
    }

    private static Project project(Path dir, String version, String targets) throws IOException {
        for (String f : List.of(
                "src/A.kt",
                "src-native/N.kt",
                "src-js/A.kt",
                "lib.jar",
                "js.klib",
                "linuxX64.klib",
                "linuxArm64.klib",
                "wasmWasi.klib",
                "commonMain/default/linkdata/module",
                "nativeMain/default/linkdata/module"
        )) {
            Files.createDirectories(dir.resolve(f).getParent());
            Files.writeString(dir.resolve(f), f);
        }
        Files.writeString(
                dir.resolve(Project.FILE),
                "{ \"repositories\": { \"r\": { \"url\": \"" + dir.resolve("repo").toUri() + "\" } } }"
        );
        String model =
                """
                        { "dir": "DIR", "name": "ws", "workspace": true, "modules": [
                          { "name": "lib", "group": "com.acme", "version": "VERSION", "dir": "DIR/lib", "jar": "DIR/lib.jar",
                            "jdk": { "release": 21 }, "dependencies": [STDLIB, SIBLING] },
                          { "name": "base", "group": "com.acme", "version": "1.1.0", "dir": "DIR/base", "dependencies": [] },
                          { "name": "lib-js", "version": "1.1.0", "dir": "DIR/other", "dependencies": [] } ] }
                        """
                        .replace("VERSION", version)
                        .replace("STDLIB", STDLIB)
                        .replace("SIBLING", SIBLING)
                        .replace("DIR", at(dir));
        KotlinLibrary kotlin = Results.kotlin(json(targets.replace("DIR", at(dir))));
        return Project.from(Results.project(json(model)), Map.of(), Map.of("lib", kotlin));
    }

    private static String at(Path dir) {
        return dir.toString().replace('\\', '/');
    }

    private static final String TARGETS =
            """
                    { "targets": [
                        { "name": "jvm", "sources": [{ "name": "commonMain", "folders": ["DIR/src"] }], "dependencies": [STDLIB, SIBLING] },
                        { "name": "js", "klib": "DIR/js.klib", "dependencies": [STDLIB, SIBLING, BROWSER],
                          "sources": [{ "name": "commonMain", "folders": ["DIR/src"] }, { "name": "jsMain", "folders": ["DIR/src-js"] }] },
                        { "name": "wasmWasi", "klib": "DIR/wasmWasi.klib", "sources": [], "dependencies": [STDLIB, SIBLING] },
                        { "name": "linuxX64", "konan": "linux_x64", "klib": "DIR/linuxX64.klib", "sources": [], "dependencies": [STDLIB, SIBLING] },
                        { "name": "linuxArm64", "konan": "linux_arm64", "klib": "DIR/linuxArm64.klib", "sources": [], "dependencies": [STDLIB, SIBLING] } ],
                      "fragments": [
                        { "name": "commonMain", "refines": [], "targets": ["jvm", "js", "wasmWasi", "linuxX64", "linuxArm64"],
                          "klib": "DIR/commonMain", "sources": ["DIR/src"], "dependencies": [STDLIB, SIBLING] },
                        { "name": "nativeMain", "refines": ["commonMain"], "targets": ["linuxX64", "linuxArm64"],
                          "klib": "DIR/nativeMain", "sources": ["DIR/src-native"], "dependencies": [] } ] }
                    """
                    .replace("STDLIB", STDLIB)
                    .replace("SIBLING", SIBLING)
                    .replace("BROWSER", BROWSER);

    private static Path publish(Path dir, String version, String... options) throws IOException {
        Project p = project(dir, version, TARGETS);
        Main.Options o = Main.parse(List.of(options));
        Project.Module lib = p.module("lib");
        new Repository.Maven("r", dir.resolve("repo").toUri().toString())
                .publish(Main.stage(p, lib, o, false, dir.resolve("staging")));
        return dir.resolve("repo/com/acme");
    }

    private static Map<String, Map<String, Object>> variants(Path module) throws IOException {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Object v : (List<Object>) json(Files.readString(module)).get("variants"))
            out.put(String.valueOf(((Map<?, ?>) v).get("name")), (Map<String, Object>) v);
        return out;
    }

    private static List<String> modules(Map<String, Object> variant) {
        List<String> out = new ArrayList<>();
        if (variant.get("dependencies") instanceof List<?> l)
            for (Object d : l) out.add(((Map<?, ?>) d).get("group") + ":" + ((Map<?, ?>) d).get("module"));
        return out;
    }

    private static List<String> entries(Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            return new TreeSet<>(zip.stream().filter(e -> !e.isDirectory()).map(e -> e.getName()).toList())
                    .stream()
                    .toList();
        }
    }

    @Test
    void everyTargetIsAComponentAndTheModuleNamesThem(@TempDir Path dir) throws IOException {
        Path group = publish(dir, "1.0.0");
        try (Stream<Path> s = Files.list(group)) {
            assertEquals(
                    List.of("lib", "lib-js", "lib-jvm", "lib-linuxarm64", "lib-linuxx64", "lib-wasm-wasi"),
                    s.map(p -> p.getFileName().toString()).sorted().toList()
            );
        }
        Map<String, Map<String, Object>> root = variants(group.resolve("lib/1.0.0/lib-1.0.0.module"));
        assertEquals(
                "../../lib-linuxx64/1.0.0/lib-linuxx64-1.0.0.module",
                ((Map<?, ?>) root.get("linuxX64ApiElements-published").get("available-at")).get("url")
        );
        assertFalse(root.get("linuxX64ApiElements-published").containsKey("files"));
        assertEquals(
                new TreeMap<>(Map.of(
                        "org.gradle.category",
                        "library",
                        "org.gradle.jvm.environment",
                        "non-jvm",
                        "org.gradle.usage",
                        "kotlin-api",
                        "artifactType",
                        "org.jetbrains.kotlin.klib",
                        "org.jetbrains.kotlin.native.target",
                        "linux_x64",
                        "org.jetbrains.kotlin.platform.type",
                        "native"
                )),
                new TreeMap<>((Map<String, Object>) root.get("linuxX64ApiElements-published").get("attributes"))
        );
        assertEquals(
                List.of("org.jetbrains.kotlin:kotlin-stdlib", "com.acme:base"),
                modules(root.get("metadataApiElements"))
        );
        assertNull(root.get("linuxX64RuntimeElements-published"));

        Path js = group.resolve("lib-js/1.0.0/lib-js-1.0.0.module");
        assertEquals(
                "../../lib/1.0.0/lib-1.0.0.module",
                ((Map<?, ?>) json(Files.readString(js)).get("component")).get("url")
        );
        assertEquals("lib", ((Map<?, ?>) json(Files.readString(js)).get("component")).get("module"));
        assertEquals(
                List.of("org.jetbrains.kotlin:kotlin-stdlib", "com.acme:base", "org.jetbrains.kotlinx:kotlinx-browser"),
                modules(variants(js).get("jsRuntimeElements-published"))
        );
        assertEquals("js.klib", Files.readString(group.resolve("lib-js/1.0.0/lib-js-1.0.0.klib")));
        assertEquals("lib.jar", Files.readString(group.resolve("lib-jvm/1.0.0/lib-jvm-1.0.0.jar")));
    }

    @Test
    void theJarHasTheSharedDeclarations(@TempDir Path dir) throws IOException {
        Path root = publish(dir, "1.0.0").resolve("lib/1.0.0"), jar = root.resolve("lib-1.0.0.jar");
        assertEquals(
                List.of(
                        "META-INF/MANIFEST.MF",
                        "META-INF/kotlin-project-structure-metadata.json",
                        "commonMain/default/linkdata/module",
                        "nativeMain/default/linkdata/module"
                ),
                entries(jar)
        );
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            byte[] text =
                    zip.getInputStream(zip.getEntry("META-INF/kotlin-project-structure-metadata.json")).readAllBytes();
            Map<String, Object> structure = (Map<String, Object>) json(new String(text)).get("projectStructure");
            assertTrue(((List<Object>) structure.get("variants")).containsAll(List.of(
                    Map.of("name", "linuxX64ApiElements", "sourceSet", List.of("nativeMain", "commonMain")),
                    Map.of("name", "jvmRuntimeElements", "sourceSet", List.of("commonMain"))
            )));
            assertEquals(
                    Map.of(
                            "name",
                            "nativeMain",
                            "dependsOn",
                            List.of("commonMain"),
                            "moduleDependency",
                            List.of(),
                            "binaryLayout",
                            "klib"
                    ),
                    ((List<Object>) structure.get("sourceSets")).getLast()
            );
        }
        assertEquals(
                List.of("META-INF/MANIFEST.MF", "commonMain/A.kt", "nativeMain/N.kt"),
                entries(root.resolve("lib-1.0.0-sources.jar"))
        );
        assertEquals(
                List.of("META-INF/MANIFEST.MF", "commonMain/A.kt", "jsMain/A.kt"),
                entries(root.resolve("../../lib-js/1.0.0/lib-js-1.0.0-sources.jar"))
        );
    }

    @Test
    void mavenGetsTheJvmLibrary(@TempDir Path dir) throws IOException {
        Path group = publish(dir, "1.0.0", "--no-sources");
        String pom = Files.readString(group.resolve("lib/1.0.0/lib-1.0.0.pom"));
        assertTrue(pom.contains("<packaging>pom</packaging>"), pom);
        assertTrue(pom.contains("<artifactId>lib-jvm</artifactId>\n      <version>1.0.0</version>"), pom);
        assertFalse(pom.contains("kotlin-stdlib"), pom);
        String jvm = Files.readString(group.resolve("lib-jvm/1.0.0/lib-jvm-1.0.0.pom"));
        assertTrue(jvm.contains("kotlin-stdlib") && jvm.contains("<artifactId>base</artifactId>"), jvm);
        assertTrue(Files.readString(group.resolve("lib-js/1.0.0/lib-js-1.0.0.pom")).contains("<packaging>klib<"));
        assertFalse(Files.exists(group.resolve("lib/1.0.0/lib-1.0.0-sources.jar")));
        assertFalse(variants(group.resolve("lib/1.0.0/lib-1.0.0.module"))
                .keySet()
                .stream()
                .anyMatch(n -> n.contains("Sources")));
    }

    @Test
    void snapshotsNameTheirOwnFiles(@TempDir Path dir) throws IOException {
        Path folder = publish(dir, "1.0.0-SNAPSHOT").resolve("lib-linuxx64/1.0.0-SNAPSHOT");
        Path module;
        try (Stream<Path> s = Files.list(folder)) {
            module = s.filter(p -> p.toString().endsWith(".module")).findFirst().orElseThrow();
        }
        Map<?, ?> file =
                (Map<?, ?>) ((List<?>) variants(module).get("linuxX64ApiElements-published").get("files")).getFirst();
        assertTrue(Files.isRegularFile(folder.resolve(String.valueOf(file.get("url")))), file.toString());
        assertTrue(Files.readString(folder.resolve("maven-metadata.xml")).contains("<extension>klib</extension>"));
    }

    @Test
    void refusesATargetWithoutCodeAndATakenName(@TempDir Path dir) throws IOException {
        Project empty = project(dir, "1.0.0", TARGETS.replace("\"klib\": \"DIR/js.klib\", ", ""));
        PublishException e =
                assertThrows(PublishException.class, () -> new KotlinPublication(empty, empty.module("lib")));
        assertTrue(e.getMessage().contains("no Kotlin sources for js"), e.getMessage());

        assertEquals(
                List.of(
                        "com.acme:lib",
                        "com.acme:lib-jvm",
                        "com.acme:lib-js",
                        "com.acme:lib-wasm-wasi",
                        "com.acme:lib-linuxx64",
                        "com.acme:lib-linuxarm64"
                ),
                KotlinPublication.coordinates(project(dir, "1.0.0", TARGETS).module("lib"))
        );
    }
}
