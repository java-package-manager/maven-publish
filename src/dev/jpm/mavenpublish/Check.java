package dev.jpm.mavenpublish;

import dev.jpm.api.json.Jsonc;
import dev.jpm.api.model.Module;
import dev.jpm.mavenpublish.Settings.Problem;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code jpm check}'s {@code maven-publish:config} check ({@code --check-config}): what publishing would refuse,
 * found without building, signing or uploading, and without credentials.
 *
 * <p>It validates every {@value Project#FILE} with {@link Settings}, selects the modules as publishing does, and
 * checks their repositories and POMs. Where publishing would fail, that is an error; where Maven Central's Portal
 * would reject the upload, a warning.
 */
final class Check {
    private Check() {
    }

    /**
     * Runs the check and writes its problems to {@code report} (jpm's {@code JPM_CHECK_PROBLEMS}), or prints them
     * when there is none. Exits 1 when there are errors.
     */
    static int run(String jpm, Path dir, Main.Options o, String report) {
        List<Problem> problems = new ArrayList<>();
        try {
            problems.addAll(problems(Main.model(jpm, dir), o));
        } catch (PublishException e) {
            problems.add(Problem.error(e.getMessage(), null, null, null));
        }
        return report(problems, report);
    }

    /**
     * Writes the problems to {@code report} as jpm takes them, or prints them when there is none; 1 when there are
     * errors.
     */
    static int report(List<Problem> problems, String report) {
        if (report != null && !report.isBlank()) {
            String json = Jsonc.write(problems.stream().map(Problem::json).toList()) + "\n";
            Artifacts.write(Path.of(report), json.getBytes(StandardCharsets.UTF_8));
        } else {
            for (Problem p : problems) System.err.println(p.severity() + ": " + p);
        }
        return problems.stream().anyMatch(Problem::error) ? 1 : 0;
    }

    /**
     * What is wrong with publishing the project with these options.
     */
    static List<Problem> problems(dev.jpm.api.model.Project model, Main.Options o) {
        Path root = model.dir();
        Map<Path, Settings.Parsed> files = new LinkedHashMap<>();
        List<Path> dirs = new ArrayList<>(List.of(root));
        for (Module m : model.modules())
            if (!dirs.contains(m.dir())) dirs.add(m.dir());
        List<Problem> out = new ArrayList<>();
        for (Path d : dirs) {
            Path file = d.resolve(Project.FILE);
            if (!Files.isRegularFile(file)) continue;
            Settings.Parsed parsed = Settings.read(file, shown(root, file));
            files.put(d, parsed);
            out.addAll(parsed.problems());
        }
        if (out.stream().anyMatch(Problem::error)) return out;

        Project project =
                Project.from(model, Map.of(), Map.of(), d -> files.containsKey(d) ? files.get(d).values() : Map.of());
        List<Project.Module> modules;
        Map<String, Object> repositories;
        try {
            modules = Main.select(project, o);
            if (modules.isEmpty()) return out;
            repositories = Main.repositories(modules);
        } catch (PublishException e) {
            out.add(Problem.error(e.getMessage(), null, null, null));
            return out;
        }
        boolean central = repositories.values().stream().anyMatch(r -> "central".equals(Project.map(r).get("type")));
        if (o.local() || o.repository() != null) {
            try {
                central = Main.repository(project, o) instanceof Repository.Central;
            } catch (PublishException e) {
                out.add(Problem.error(e.getMessage(), null, null, null));
            }
        } else if (repositories.isEmpty()) {
            out.add(Problem.warning(
                    "no repository is configured, so `jpm publish` has nowhere to publish to",
                    null,
                    null,
                    "add \"repositories\" to " + Project.FILE
                            + ", or publish with `jpm maven-publish <repository|url>` or --local"
            ));
        }

        for (Project.Module m : modules) {
            String manifest = shown(root, m.dir().resolve("project.jsonc"));
            try {
                Pom.dependencies(project, m);
            } catch (PublishException e) {
                out.add(Problem.error(e.getMessage(), manifest, null, null));
            }
            if (!central) continue;
            for (Pom.Missing x : Pom.centralProblems(m)) {
                Where at = x.file().equals(Project.FILE) ? at(root, files, m, x.key()) : new Where(manifest, null);
                out.add(Problem.error(m.name() + ": Maven Central requires " + x.what(), at.file(), at.line(), null));
            }
            boolean sign = o.sign() != null ? o.sign() : !Boolean.FALSE.equals(m.settings().get("sign"));
            if (!sign) {
                Where at = at(root, files, m, "sign");
                out.add(Problem.error(
                        m.name() + ": Maven Central requires signatures, which \"sign\": false turns off",
                        at.file(),
                        at.line(),
                        "drop it, or set it in the modules that are not published to Maven Central"
                ));
            }
            for (String jar : List.of("sources", "javadoc")) {
                if (!Boolean.FALSE.equals(m.settings().get(jar))) continue;
                Where at = at(root, files, m, jar);
                out.add(Problem.warning(
                        m.name() + ": Maven Central rejects releases without a " + jar + " jar, which \"" + jar
                                + "\": false leaves out",
                        at.file(),
                        at.line(),
                        null
                ));
            }
        }
        return out;
    }

    /**
     * A file relative to the project, and a line in it when known.
     */
    private record Where(String file, Integer line) {
    }

    /**
     * Where a module's setting comes from: its own file, else the root's, with the line of the key when it is set.
     */
    private static Where at(Path root, Map<Path, Settings.Parsed> files, Project.Module m, String key) {
        Settings.Parsed own = m.dir().equals(root) ? null : files.get(m.dir());
        Settings.Parsed rootFile = files.get(root);
        String ownName = shown(root, m.dir().resolve(Project.FILE)), rootName = shown(root, root.resolve(Project.FILE));
        if (own != null && own.values().containsKey(key)) return new Where(ownName, own.line(key));
        if (rootFile != null && rootFile.values().containsKey(key)) return new Where(rootName, rootFile.line(key));
        if (own != null) return new Where(ownName, null);
        return new Where(rootFile != null ? rootName : null, null);
    }

    private static String shown(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }
}
