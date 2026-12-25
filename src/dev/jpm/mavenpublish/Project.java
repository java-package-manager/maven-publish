package dev.jpm.mavenpublish;

import dev.jpm.api.model.Classpaths;
import dev.jpm.api.model.KotlinLibrary;
import dev.jpm.api.model.Package;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The project as jpm's protocol describes it (project/load and project/classpaths), with the settings from
 * {@value #FILE} in the project's folder and in each module's.
 */
record Project(Path dir, String name, boolean workspace, Map<String, Object> settings, List<Module> modules) {
    static final String FILE = "maven-publish.jsonc";

    record Dependency(
            String key,
            String kind,
            String scope,
            String spec,
            String resolved,
            String group,
            String artifact,
            String classifier,
            String version,
            boolean runtimeOnly,
            List<String> exclude,
            boolean api
    ) {
    }

    record Module(
            String name,
            String group,
            String version,
            Path dir,
            String visibility,
            String description,
            String license,
            String url,
            List<Path> sourceDirs,
            List<Path> resourceDirs,
            Path jar,
            Path javaHome,
            Integer release,
            List<Dependency> dependencies,
            Map<String, Object> settings,
            List<Path> compileClasspath,
            List<String> compileModuleOptions,
            boolean ownSettings,
            KotlinLibrary kotlin
    ) {
        /**
         * The module as one of the components it is published as, under another artifact id.
         */
        Module published(String artifact) {
            Map<String, Object> renamed = new LinkedHashMap<>(settings);
            renamed.put("name", artifact);
            return new Module(
                    name,
                    group,
                    version,
                    dir,
                    visibility,
                    description,
                    license,
                    url,
                    sourceDirs,
                    resourceDirs,
                    jar,
                    javaHome,
                    release,
                    dependencies,
                    renamed,
                    compileClasspath,
                    compileModuleOptions,
                    ownSettings,
                    null
            );
        }

        boolean snapshot() {
            return version.endsWith("-SNAPSHOT");
        }

        /**
         * The artifact id it is published with: "name" in its settings, else the module's name.
         */
        String artifactId() {
            String own = coordinate("name");
            return own != null ? own : name;
        }

        /**
         * The group id it is published with: "group" in its settings, else the module's group; null without either.
         */
        String groupId() {
            String own = coordinate("group");
            return own != null ? own : group;
        }

        private String coordinate(String key) {
            return (String) settings.get(key);
        }

        /**
         * Whether "javadoc" in its settings asks for a javadoc jar (an object does); null when it is not set.
         */
        Boolean javadoc() {
            Object value = settings.get("javadoc");
            return value == null || value instanceof Boolean ? (Boolean) value : Boolean.TRUE;
        }

        /**
         * The custom block tags for javadoc, each as its {@code -tag} option takes it ({@code name:placement:title}).
         */
        List<String> javadocTags() {
            List<String> options = new ArrayList<>();
            for (Map.Entry<String, Object> e : map(map(settings.get("javadoc")).get("tags")).entrySet())
                options.add(e.getKey() + ":" + e.getValue());
            return options;
        }

        String coordinates() {
            return groupId() + ":" + artifactId() + ":" + version;
        }
    }

    static Project from(
            dev.jpm.api.model.Project p,
            Map<String, Classpaths> classpaths,
            Map<String, KotlinLibrary> kotlin
    ) {
        return from(p, classpaths, kotlin, Project::settings);
    }

    static Project from(
            dev.jpm.api.model.Project p,
            Map<String, Classpaths> classpaths,
            Map<String, KotlinLibrary> kotlin,
            Function<Path, Map<String, Object>> settingsIn
    ) {
        Map<String, Object> rootSettings = validated(settingsIn, p.dir());
        List<Module> modules = new ArrayList<>();
        for (dev.jpm.api.model.Module m : p.modules()) {
            List<Dependency> deps = new ArrayList<>();
            for (dev.jpm.api.model.Dependency d : m.dependencies()) {
                dev.jpm.api.model.Module sib = d.kind().equals("workspace") ? p.module(d.module()) : null;
                deps.add(
                        sib == null
                                ? dependency(d, d.group(), d.artifact(), null)
                                : dependency(d, sib.group(), sib.name(), sib.version())
                );
            }
            Map<String, Object> settings = new LinkedHashMap<>(rootSettings);
            if (!m.dir().equals(p.dir())) settings.remove("name");
            Map<String, Object> own = m.dir().equals(p.dir()) ? Map.of() : validated(settingsIn, m.dir());
            settings.putAll(own);
            if (own.containsKey("javadoc"))
                settings.put("javadoc", inheritJavadoc(rootSettings.get("javadoc"), own.get("javadoc")));
            List<Path> cp = new ArrayList<>();
            Classpaths c = classpaths.get(m.name());
            if (c != null) {
                for (Package pkg : c.compile()) {
                    if (pkg.classes() != null) cp.add(pkg.classes());
                    cp.addAll(pkg.jars());
                }
            }
            List<String> moduleOptions = m.modulePath() == null ? null : m.modulePath().options();
            modules.add(new Module(
                    m.name(),
                    m.group(),
                    m.version(),
                    m.dir(),
                    m.visibility(),
                    m.description(),
                    m.license(),
                    m.url(),
                    List.copyOf(m.folders().sources()),
                    List.copyOf(m.folders().resources()),
                    m.jar(),
                    m.jdk().home(),
                    m.jdk().release(),
                    deps,
                    settings,
                    cp,
                    moduleOptions,
                    !own.isEmpty(),
                    kotlin.get(m.name())
            ));
        }
        return new Project(p.dir(), p.name(), p.workspace(), rootSettings, modules);
    }

    /**
     * A dependency as jpm describes it, with the coordinates of the module when it is one of this workspace.
     */
    Dependency dependency(dev.jpm.api.model.Dependency d) {
        Module sib = d.kind().equals("workspace") ? module(d.module()) : null;
        return sib == null
                ? dependency(d, d.group(), d.artifact(), null)
                : dependency(d, sib.group(), sib.name(), sib.version());
    }

    private static Dependency dependency(
            dev.jpm.api.model.Dependency d,
            String group,
            String artifact,
            String version
    ) {
        return new Dependency(
                d.key(),
                d.kind(),
                d.scope(),
                d.spec(),
                d.resolved(),
                group,
                artifact,
                d.classifier(),
                version,
                d.runtimeOnly(),
                d.exclude(),
                d.api()
        );
    }

    /**
     * A module's "javadoc" with what it inherits from the root's: true takes the root's object, an object adds to it
     * (the module's tags win), and anything else, such as false, replaces it.
     */
    private static Object inheritJavadoc(Object root, Object own) {
        if (!(root instanceof Map)) return own;
        if (Boolean.TRUE.equals(own)) return root;
        if (!(own instanceof Map)) return own;
        Map<String, Object> merged = new LinkedHashMap<>(map(root));
        merged.putAll(map(own));
        Object rootTags = map(root).get("tags"), ownTags = map(own).get("tags");
        if (rootTags instanceof Map && ownTags instanceof Map) {
            Map<String, Object> tags = new LinkedHashMap<>(map(rootTags));
            tags.putAll(map(ownTags));
            merged.put("tags", tags);
        }
        return merged;
    }

    /**
     * The settings in a folder, refused when {@link Settings} finds errors in them.
     */
    private static Map<String, Object> validated(Function<Path, Map<String, Object>> settingsIn, Path dir) {
        Map<String, Object> values = settingsIn.apply(dir);
        Settings.require(Settings.check(values, dir.resolve(FILE).toString()));
        return values;
    }

    /**
     * The settings in {@value #FILE} in a folder; none when it has no such file. Errors in it are refused with their
     * lines.
     */
    static Map<String, Object> settings(Path dir) {
        Path file = dir.resolve(FILE);
        if (!Files.isRegularFile(file)) return Map.of();
        Settings.Parsed parsed = Settings.read(file, file.toString());
        Settings.require(parsed.problems());
        return parsed.values();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Map.of();
    }

    /**
     * A module's dependency on another module of this workspace, by name.
     */
    Module module(String name) {
        for (Module m : modules)
            if (m.name().equals(name)) return m;
        return null;
    }
}
