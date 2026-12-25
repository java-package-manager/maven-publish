package dev.jpm.mavenpublish;

import dev.jpm.api.json.Jsonc;
import dev.jpm.api.model.Dependency;
import dev.jpm.api.model.KotlinLibrary;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a Kotlin Multiplatform module is published as, the way the Kotlin Gradle plugin does it: a component for each
 * target ({@code lib-jvm}, {@code lib-linuxx64}) with its jar or klib, and the module's own coordinates, whose
 * {@code .module} file names those and whose jar has the declarations of the code that targets share.
 */
final class KotlinPublication {
    private static final String JVM = "jvm", PUBLISHED = "-published";
    private static final String PLATFORM = "org.jetbrains.kotlin.platform.type";

    private final Project project;
    private final Project.Module module;
    private final KotlinLibrary library;

    KotlinPublication(Project project, Project.Module module) {
        this.project = project;
        this.module = module;
        this.library = module.kotlin();
        for (KotlinLibrary.Target t : library.targets()) {
            if (!t.name().equals(JVM) && t.klib() == null)
                throw new PublishException(module.name() + " has no Kotlin sources for " + t.name()
                        + "; add some, or remove the target from \"kotlin\" in its project.jsonc");
        }
    }

    /**
     * What a component publishes, before signing: its module with the component's coordinates, its files by their
     * classifier and extension ({@code -sources.jar}), its POM's and its {@code .module} file's text.
     */
    record Component(Project.Module module, Map<String, Path> files, String pom, String metadata) {
    }

    /**
     * Which files go with every component.
     */
    record Extras(boolean sources, boolean javadoc) {
    }

    /**
     * What a target's component is called after the module's name.
     */
    static String suffix(String target) {
        return switch (target) {
            case "wasmJs" -> "-wasm-js";
            case "wasmWasi" -> "-wasm-wasi";
            default -> "-" + target.toLowerCase(Locale.ROOT);
        };
    }

    /**
     * The coordinates ({@code group:artifact}) a module is published under.
     */
    static List<String> coordinates(Project.Module m) {
        List<String> out = new ArrayList<>(List.of(m.groupId() + ":" + m.artifactId()));
        if (m.kotlin() != null)
            for (KotlinLibrary.Target t : m.kotlin().targets()) out.add(out.getFirst() + suffix(t.name()));
        return out;
    }

    /**
     * Writes the files of every component into {@code work}, those of the targets first, so that nothing uploaded names
     * something that is not there yet.
     */
    List<Component> stage(Path work, Extras extras) {
        List<Component> out = new ArrayList<>();
        for (KotlinLibrary.Target t : library.targets()) out.add(target(t, work, extras));
        out.add(root(work, extras));
        return out;
    }

    private Project.Module component(KotlinLibrary.Target t) {
        return module.published(module.artifactId() + suffix(t.name()));
    }

    private Component target(KotlinLibrary.Target t, Path work, Extras extras) {
        Project.Module c = component(t);
        boolean jvm = t.name().equals(JVM);
        List<Pom.Dep> deps = jvm ? Pom.dependencies(project, module) : dependencies(t.dependencies());
        Path base = work.resolve(c.artifactId()).resolve(Artifacts.base(c));
        String ext = jvm ? ".jar" : ".klib";
        Map<String, Path> files = new LinkedHashMap<>();
        Path main = Path.of(base + ext);
        Artifacts.write(main, Artifacts.read(jvm ? Main.jar(module) : t.klib()));
        files.put(ext, main);
        List<GradleModule.Variant> variants = new ArrayList<>();
        for (GradleModule.Variant v : variants(t)) {
            boolean docs = v.name().contains("Sources");
            if (docs && !extras.sources()) continue;
            if (docs) {
                Map<String, List<Path>> roots = new LinkedHashMap<>();
                for (KotlinLibrary.Sources s : t.sources()) roots.put(s.name(), s.folders());
                files.put("-sources.jar", sources(roots, Path.of(base + "-sources.jar")));
            }
            List<Pom.Dep> needs = docs ? List.of() : jvm ? GradleModule.of(deps, v.name().contains("Api")) : deps;
            variants.add(v.with(needs, docs ? files.get("-sources.jar") : main));
        }
        if (extras.javadoc()) {
            Path doc = Path.of(base + "-javadoc.jar");
            if (jvm) Artifacts.javadocJar(module, doc, work.resolve("jvm-docs"));
            else Artifacts.writeJar(doc, Map.of());
            files.put("-javadoc.jar", doc);
        }
        String root = "../../" + at(module);
        return new Component(
                c,
                files,
                Pom.write(c, deps, jvm ? "jar" : "klib"),
                GradleModule.write(module, root, variants)
        );
    }

    private Component root(Path work, Extras extras) {
        Path base = work.resolve(module.artifactId()).resolve(Artifacts.base(module));
        Map<String, Path> files = new LinkedHashMap<>();
        Path jar = Path.of(base + ".jar");
        files.put(".jar", metadataJar(work, jar));
        List<GradleModule.Variant> variants = new ArrayList<>();
        List<Pom.Dep> deps = new ArrayList<>();
        for (KotlinLibrary.Fragment f : library.fragments())
            for (Pom.Dep d : dependencies(f.dependencies()))
                if (!deps.contains(d)) deps.add(d);
        List<String[]> common = attributes("library", "kotlin-metadata", "non-jvm");
        common.add(new String[]{PLATFORM, "common"});
        variants.add(new GradleModule.Variant("metadataApiElements", common, deps, jar, null));
        if (extras.sources()) {
            Map<String, List<Path>> roots = new LinkedHashMap<>();
            for (KotlinLibrary.Fragment f : library.fragments()) roots.put(f.name(), f.sources());
            files.put("-sources.jar", sources(roots, Path.of(base + "-sources.jar")));
            List<String[]> docs = documentation(attributes("documentation", "kotlin-runtime", "non-jvm"));
            docs.add(new String[]{PLATFORM, "common"});
            variants.add(new GradleModule.Variant(
                    "metadataSourcesElements",
                    docs,
                    List.of(),
                    files.get("-sources.jar"),
                    null
            ));
        }
        if (extras.javadoc()) {
            Path doc = Path.of(base + "-javadoc.jar");
            Artifacts.writeJar(doc, Map.of());
            files.put("-javadoc.jar", doc);
        }
        List<Pom.Dep> jvm = new ArrayList<>();
        for (KotlinLibrary.Target t : library.targets()) {
            Project.Module c = component(t);
            for (GradleModule.Variant v : variants(t))
                if (extras.sources() || !v.name().contains("Sources")) variants.add(v.at(c, "../../" + at(c)));
            if (t.name().equals(JVM))
                jvm.add(new Pom.Dep(c.groupId(), c.artifactId(), c.version(), null, null, List.of()));
        }
        return new Component(module, files, Pom.write(module, jvm, "pom"), GradleModule.write(module, null, variants));
    }

    /**
     * Where a component's {@code .module} file is, from the folder of its group.
     */
    private static String at(Project.Module c) {
        return c.artifactId() + "/" + c.version() + "/" + Artifacts.base(c) + ".module";
    }

    private List<Pom.Dep> dependencies(List<Dependency> declared) {
        return Pom.dependencies(project, module, declared.stream().map(d -> project.dependency(d)).toList());
    }

    /**
     * The variants of a target, without what they consist of.
     */
    private List<GradleModule.Variant> variants(KotlinLibrary.Target t) {
        boolean jvm = t.name().equals(JVM), konan = t.konan() != null;
        String environment = jvm ? "standard-jvm" : "non-jvm";
        List<GradleModule.Variant> out = new ArrayList<>();
        for (String kind : konan ? List.of("Api") : List.of("Api", "Runtime")) {
            String usage = (jvm ? "java-" : "kotlin-") + kind.toLowerCase(Locale.ROOT);
            List<String[]> a = attributes("library", usage, environment);
            if (jvm) {
                a.add(new String[]{"org.gradle.libraryelements", "jar"});
                if (module.release() != null)
                    a.add(new String[]{"org.gradle.jvm.version", module.release().toString()});
            }
            if (konan) a.add(new String[]{"artifactType", "org.jetbrains.kotlin.klib"});
            a.addAll(platform(t));
            out.add(new GradleModule.Variant(t.name() + kind + "Elements" + PUBLISHED, a, List.of(), null, null));
        }
        List<String[]> docs =
                documentation(attributes("documentation", jvm ? "java-runtime" : "kotlin-runtime", environment));
        if (jvm) docs.add(new String[]{"org.gradle.libraryelements", "jar"});
        docs.addAll(platform(t));
        out.add(new GradleModule.Variant(t.name() + "SourcesElements" + PUBLISHED, docs, List.of(), null, null));
        return out;
    }

    private static List<String[]> attributes(String category, String usage, String environment) {
        return new ArrayList<>(List.of(
                new String[]{"org.gradle.category", category},
                new String[]{"org.gradle.jvm.environment", environment},
                new String[]{"org.gradle.usage", usage}
        ));
    }

    private static List<String[]> documentation(List<String[]> attributes) {
        attributes.add(new String[]{"org.gradle.dependency.bundling", "external"});
        attributes.add(new String[]{"org.gradle.docstype", "sources"});
        return attributes;
    }

    private static List<String[]> platform(KotlinLibrary.Target t) {
        if (t.konan() != null)
            return List.of(
                    new String[]{"org.jetbrains.kotlin.native.target", t.konan()},
                    new String[]{PLATFORM, "native"}
            );
        return switch (t.name()) {
            case "js" -> List.of(new String[]{"org.jetbrains.kotlin.js.compiler", "ir"}, new String[]{PLATFORM, "js"});
            case "wasmJs" -> List.of(
                    new String[]{PLATFORM, "wasm"},
                    new String[]{"org.jetbrains.kotlin.wasm.target", "js"}
            );
            case "wasmWasi" -> List.of(
                    new String[]{PLATFORM, "wasm"},
                    new String[]{"org.jetbrains.kotlin.wasm.target", "wasi"}
            );
            default -> List.<String[]>of(new String[]{PLATFORM, t.name()});
        };
    }

    private static Path sources(Map<String, List<Path>> roots, Path out) {
        Map<String, Path> entries = new TreeMap<>();
        roots.forEach((name, folders) -> Artifacts.files(folders)
                .forEach((path, file) -> entries.putIfAbsent(name + "/" + path, file)));
        Artifacts.writeJar(out, entries);
        return out;
    }

    /**
     * The declarations of the shared code: a folder for each fragment, and which fragments each target has.
     */
    private Path metadataJar(Path work, Path out) {
        Path structure = work.resolve("kotlin-project-structure-metadata.json");
        Artifacts.write(structure, (Jsonc.write(structure()) + "\n").getBytes(StandardCharsets.UTF_8));
        Map<String, Path> entries = new TreeMap<>();
        entries.put("META-INF/" + structure.getFileName(), structure);
        for (KotlinLibrary.Fragment f : library.fragments()) {
            if (f.klib() == null) continue;
            if (!Files.isDirectory(f.klib()))
                throw new PublishException(module.name() + ": " + f.klib() + " does not exist");
            Artifacts.files(List.of(f.klib())).forEach((path, file) -> entries.put(f.name() + "/" + path, file));
        }
        Artifacts.writeJar(out, entries);
        return out;
    }

    private Map<String, Object> structure() {
        List<Object> variants = new ArrayList<>(), sets = new ArrayList<>();
        for (KotlinLibrary.Target t : library.targets()) {
            List<String> names = library.fragments().reversed().stream()
                    .filter(f -> f.targets().contains(t.name()))
                    .map(KotlinLibrary.Fragment::name)
                    .toList();
            for (GradleModule.Variant v : variants(t)) {
                if (v.name().contains("Sources")) continue;
                Map<String, Object> variant = new LinkedHashMap<>();
                variant.put("name", v.name().replace(PUBLISHED, ""));
                variant.put("sourceSet", names);
                variants.add(variant);
            }
        }
        for (KotlinLibrary.Fragment f : library.fragments()) {
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("name", f.name());
            set.put("dependsOn", f.refines());
            set.put(
                    "moduleDependency",
                    dependencies(f.dependencies())
                            .stream()
                            .map(d -> d.group() + ":" + d.artifact())
                            .toList()
            );
            set.put("binaryLayout", "klib");
            sets.add(set);
        }
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("formatVersion", "0.3.3");
        inner.put("isPublishedAsRoot", "true");
        inner.put("variants", variants);
        inner.put("sourceSets", sets);
        return Map.of("projectStructure", inner);
    }
}
