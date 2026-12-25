package dev.jpm.mavenpublish;

import dev.jpm.api.client.JpmClient;
import dev.jpm.api.client.JpmError;
import dev.jpm.api.client.LoadOptions;
import dev.jpm.api.model.Classpaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code jpm maven-publish} (and the {@code publish} alias): publishes jpm modules to Maven repositories and Maven
 * Central.
 *
 * <p>jpm runs it as declared in the {@code "extension"} block of project.jsonc, after {@code jpm build}. It reads the
 * project with jpm's protocol ({@code jpm api}) and publishes each module with a group. Modules it has nothing to do
 * for are passed over in silence, since other extensions on the {@code publish} alias may publish them.
 */
public final class Main {
    /**
     * The version in project.jsonc, from the {@code BuildConfig} class jpm generates ({@code "defineClass"}).
     */
    static final String VERSION = BuildConfig.VERSION;

    static final String HELP = """
            jpm maven-publish - publish jpm modules to Maven repositories and Maven Central

            Usage: jpm maven-publish [repository] [options]
                   jpm publish [options]   (with every other extension on the publish alias)

              repository        A name from "repositories" in maven-publish.jsonc, or a URL.
                                Without one: the only configured repository.
              --repository <name>  The same, as an option (the publish alias takes options only)
              --local           Publish to the local Maven repository (~/.m2/repository)
              --module <name>   Publish only this module (repeatable); default: every module with a "group".
                                Modules without a "group", with "skip": true, or without
                                settings of their own when the root has none, are passed over
              --dry-run         Build everything into .cache/maven-publish/ and show what would be uploaded
              --no-sources      Leave out the sources jar
              --javadoc         Add the javadoc jar (default: for Maven Central only)
              --no-javadoc      Leave out the javadoc jar
              --sign / --no-sign  Sign with gpg (default: on for Maven Central, off elsewhere)
              --no-wait         Maven Central: do not wait for validation

            Configuration:
              project.jsonc: "description", "license" (SPDX id), "url" and "group" go into the POM.
              maven-publish.jsonc (project root; a module's own overrides it key by key): {
                  "repositories": {
                    "faststats": { "url": "https://repo.faststats.dev/releases",
                                   "snapshots": "https://repo.faststats.dev/snapshots" },
                    "central": { "type": "central" }        // publishingType: "automatic" or "user_managed"
                  },
                  "developers": [ { "id": "me", "name": "My Name", "email": "me@example.com" } ],
                  "scm": "https://github.com/me/project",    // defaults to "url" on GitHub/GitLab/Codeberg
                  "sign": true, "javadoc": true, "skip": false,
                                                  // or "javadoc": { "tags": { "apiNote": "a:API Note:" } }
                  "name": "my-lib", "group": "com.example"   // published as these instead of the module's own
              }

            Credentials (environment):
              MAVEN_PUBLISH_<REPOSITORY>_USERNAME / _PASSWORD   e.g. MAVEN_PUBLISH_FASTSTATS_USERNAME
              MAVEN_PUBLISH_USERNAME / MAVEN_PUBLISH_PASSWORD   for any repository
              JPM_SIGNING_KEY, JPM_SIGNING_PASSWORD             gpg key id and passphrase
              JPM_SIGNING_KEY_FILE                              armored private key to import (CI)
            """;

    private Main() {
    }

    static void step(String verb, String msg) {
        System.err.println(String.format("%12s", verb) + " " + msg);
    }

    static void info(String msg) {
        System.err.println(msg);
    }

    public static void main(String[] argv) {
        int code;
        try {
            code = run(new ArrayList<>(Arrays.asList(argv)));
        } catch (PublishException e) {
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
     * Options of one run.
     */
    record Options(
            String repository,
            boolean local,
            List<String> modules,
            boolean dryRun,
            boolean sources,
            Boolean javadoc,
            Boolean sign,
            boolean waitForCentral
    ) {
    }

    /**
     * The project, from the jpm that runs this extension, over jpm's protocol ({@code jpm api}).
     */
    static Project load(String jpm, Path dir, Options o) {
        boolean withClasspaths = o.javadoc() == null || o.javadoc();
        try (JpmClient client = JpmClient.start(List.of(jpm, "api"), dir, Map.of(), "maven-publish", VERSION)) {
            dev.jpm.api.model.Project p = client.load(dir, LoadOptions.defaults());
            Map<String, Classpaths> cps = withClasspaths ? client.classpaths(dir, List.of()) : Map.of();
            Project project = Project.from(p, cps, Map.of());
            List<String> modules = select(project, o).stream().map(Project.Module::name).toList();
            if (modules.isEmpty() || !client.supports("project/kotlin")) return project;
            return Project.from(p, cps, client.kotlin(dir, modules));
        } catch (JpmError e) {
            throw new PublishException(e.getMessage());
        }
    }

    /**
     * The project as jpm describes it, before maven-publish reads its settings.
     */
    static dev.jpm.api.model.Project model(String jpm, Path dir) {
        try (JpmClient client = JpmClient.start(List.of(jpm, "api"), dir, Map.of(), "maven-publish", VERSION)) {
            return client.load(dir, LoadOptions.defaults());
        } catch (JpmError e) {
            throw new PublishException(e.getMessage());
        }
    }

    static Options parse(List<String> args) {
        String repo = null;
        boolean local = false, dry = false, sources = true, wait = true;
        Boolean javadoc = null, sign = null;
        List<String> modules = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            switch (a) {
                case "--local" -> local = true;
                case "--dry-run", "-n" -> dry = true;
                case "--no-sources" -> sources = false;
                case "--javadoc" -> javadoc = true;
                case "--no-javadoc" -> javadoc = false;
                case "--sign" -> sign = true;
                case "--no-sign" -> sign = false;
                case "--no-wait" -> wait = false;
                case "--module", "-m" -> {
                    if (i + 1 >= args.size()) throw new PublishException("--module needs a module name");
                    modules.add(args.get(++i));
                }
                case "--repository" -> {
                    if (i + 1 >= args.size()) throw new PublishException("--repository needs a repository name or URL");
                    repo = repository(repo, args.get(++i));
                }
                default -> {
                    if (a.startsWith("--module=")) modules.add(a.substring(9));
                    else if (a.startsWith("--repository=")) repo = repository(repo, a.substring(13));
                    else if (a.startsWith("-"))
                        throw new PublishException("Unknown option " + a + ". Run `jpm maven-publish --help`.");
                    else repo = repository(repo, a);
                }
            }
        }
        if (local && repo != null) throw new PublishException("Choose a repository or --local, not both");
        return new Options(repo, local, modules, dry, sources, javadoc, sign, wait);
    }

    private static String repository(String before, String name) {
        if (before != null && !before.equals(name))
            throw new PublishException("Give one repository, not " + before + " and " + name);
        return name;
    }

    static int run(List<String> args) {
        if (args.contains("--help") || args.contains("-h") || args.contains("help")) {
            System.out.print(HELP);
            return 0;
        }
        if (args.contains("--version")) {
            System.out.println("maven-publish " + VERSION);
            return 0;
        }
        boolean check = args.remove("--check-config");
        Options o = parse(args);
        Path dir = Path.of(env("JPM_PROJECT_DIR", Path.of("").toAbsolutePath().toString()));
        String jpm = env("JPM_EXE", "jpm");
        if (check) return Check.run(jpm, dir, o, System.getenv("JPM_CHECK_PROBLEMS"));

        Project project = load(jpm, dir, o);

        List<Project.Module> modules = select(project, o);
        if (modules.isEmpty()) return 0;
        Repository repo = repository(project, o);
        boolean central = repo instanceof Repository.Central;
        Path staging = project.dir().resolve(".cache").resolve("maven-publish").resolve(repo.id);
        Artifacts.deleteTree(staging);

        List<Repository.Upload> uploads = new ArrayList<>();
        for (Project.Module m : modules) {
            if (central) {
                List<String> missing = Pom.centralProblems(m).stream().map(Pom.Missing::what).toList();
                if (!missing.isEmpty()) {
                    throw new PublishException(
                            m.name() + " is missing what Maven Central requires:\n  - " + String.join("\n  - ", missing)
                    );
                }
            }
            uploads.addAll(stage(project, m, o, central, staging));
        }
        if (central) {
            Repository.Central c = (Repository.Central) repo;
            c.bundle = staging.resolve("central-bundle.zip");
            Repository.Central.zip(uploads, c.bundle);
        }

        if (o.dryRun()) {
            step("Dry run", "nothing uploaded; this would go to " + repo.describe() + ":");
            for (Repository.Upload u : uploads) {
                for (String p : u.files().keySet()) System.out.println("  " + p);
            }
            info("Files are in " + staging + (central ? " (bundle: central-bundle.zip)" : ""));
            return 0;
        }
        step("Publishing", modules.size() + " module" + (modules.size() == 1 ? "" : "s") + " to " + repo.describe());
        repo.publish(uploads);
        return 0;
    }

    private static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.isBlank() ? def : v;
    }

    /**
     * Builds a module's files in the staging folder, keyed by their path in the repository: one upload, or for a Kotlin
     * Multiplatform module one for each component.
     */
    static List<Repository.Upload> stage(Project project, Project.Module m, Options o, boolean central, Path staging) {
        Boolean configured = m.javadoc();
        boolean sources = o.sources() && !Boolean.FALSE.equals(m.settings().get("sources"));
        boolean javadoc = o.javadoc() != null ? o.javadoc() : configured != null ? configured : central;
        boolean sign = o.sign() != null ? o.sign() : m.settings().get("sign") instanceof Boolean b ? b : central;
        if (central && !sign)
            throw new PublishException("Maven Central requires signatures; drop "
                    + (o.sign() != null ? "--no-sign" : "\"sign\": false from " + Project.FILE));
        List<KotlinPublication.Component> components = m.kotlin() == null
                ? List.of(library(project, m, staging.resolve(m.name()), sources, javadoc))
                : new KotlinPublication(project, m)
                        .stage(staging.resolve(m.name()), new KotlinPublication.Extras(sources, javadoc));
        List<Repository.Upload> out = new ArrayList<>();
        for (KotlinPublication.Component c : components) out.add(upload(c, sign, staging));
        return out;
    }

    private static Repository.Upload upload(KotlinPublication.Component c, boolean sign, Path staging) {
        Project.Module m = c.module();
        String base = Artifacts.base(m), dirInRepo = Repository.groupPath(m) + "/" + m.version() + "/";
        Path folder = c.files().values().iterator().next().getParent();
        Map<String, Path> named = new LinkedHashMap<>(c.files()), files = new LinkedHashMap<>();
        named.put(".pom", folder.resolve(base + ".pom"));
        named.put(".module", folder.resolve(base + ".module"));
        Artifacts.write(named.get(".pom"), c.pom());
        Artifacts.write(named.get(".module"), c.metadata());
        named.forEach((end, file) -> files.put(dirInRepo + base + end, file));
        if (sign) {
            List<Path> signed = new ArrayList<>(files.values());
            List<Path> ascs = Artifacts.sign(signed, staging);
            List<String> keys = new ArrayList<>(files.keySet());
            for (int i = 0; i < ascs.size(); i++) files.put(keys.get(i) + ".asc", ascs.get(i));
        }
        step("Staged", m.coordinates() + " (" + files.size() + " files)");
        return new Repository.Upload(m, files);
    }

    /**
     * The jar that the build made of a module.
     */
    static Path jar(Project.Module m) {
        if (m.jar() == null || !Files.isRegularFile(m.jar()))
            throw new PublishException(m.name() + ": " + m.jar() + " does not exist; run `jpm build`");
        return m.jar();
    }

    private static KotlinPublication.Component library(
            Project project,
            Project.Module m,
            Path work,
            boolean sources,
            boolean javadoc
    ) {
        String base = Artifacts.base(m);
        Map<String, Path> files = new LinkedHashMap<>();
        Path jar = work.resolve(base + ".jar"), src = null, doc = null;
        copy(jar(m), jar);
        files.put(".jar", jar);
        String pom = Pom.write(project, m);
        if (sources) {
            src = Artifacts.sourcesJar(m, work.resolve(base + "-sources.jar"));
            files.put("-sources.jar", src);
        }
        if (javadoc) {
            doc = Artifacts.javadocJar(m, work.resolve(base + "-javadoc.jar"), work);
            files.put("-javadoc.jar", doc);
        }
        String metadata = GradleModule.write(m, Pom.dependencies(project, m), new GradleModule.Files(jar, src, doc));
        return new KotlinPublication.Component(m, files, pom, metadata);
    }

    private static void copy(Path from, Path to) {
        Artifacts.write(to, Artifacts.read(from));
    }

    /**
     * The repository to publish to.
     */
    @SuppressWarnings("unchecked")
    static Repository repository(Project project, Options o) {
        if (o.local()) return Repository.local();
        String name = o.repository();
        if (name != null && name.matches("(?i)(https?|file)://.+")) return new Repository.Maven("custom", name);
        Map<String, Object> repos = repositories(select(project, o));
        if (name == null) {
            if (repos.size() == 1) name = repos.keySet().iterator().next();
            else if (repos.isEmpty()) {
                throw new PublishException("No repository to publish to. Add one to maven-publish.jsonc:\n"
                        + "  { \"repositories\": { \"myrepo\": { \"url\": \"https://...\" } } }\n"
                        + "or run `jpm maven-publish --local` or `jpm maven-publish <url>`.");
            } else {
                throw new PublishException("Several repositories are configured; choose one: jpm maven-publish <"
                        + String.join("|", repos.keySet()) + ">, or --repository <name>");
            }
        }
        Object cfg0 = repos.get(name);
        if (cfg0 == null) {
            if (name.equals("central")) return new Repository.Central("central", null, null, o.waitForCentral());
            throw new PublishException("No repository named \"" + name
                    + "\"" + (repos.isEmpty() ? "" : "; configured: " + String.join(", ", repos.keySet())));
        }
        Map<String, Object> cfg = (Map<String, Object>) cfg0;
        String type = String.valueOf(cfg.getOrDefault("type", "maven"));
        if (type.equals("central")) {
            return new Repository.Central(
                    name,
                    (String) cfg.get("url"),
                    (String) cfg.get("publishingType"),
                    o.waitForCentral()
            );
        }
        String url = (String) cfg.get("url");
        boolean snapshots = select(project, o).stream().anyMatch(Project.Module::snapshot);
        if (snapshots && cfg.get("snapshots") instanceof String s) url = s;
        return new Repository.Maven(name, url);
    }

    /**
     * The repositories the modules configure, by name: the root's, and those of the modules' own settings. A name
     * configured differently by two modules is refused, since one upload goes to one repository.
     */
    static Map<String, Object> repositories(List<Project.Module> modules) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> from = new LinkedHashMap<>();
        for (Project.Module m : modules) {
            for (Map.Entry<String, Object> e : Project.map(m.settings().get("repositories")).entrySet()) {
                Object before = out.putIfAbsent(e.getKey(), e.getValue());
                if (before == null) {
                    from.put(e.getKey(), m.name());
                } else if (!before.equals(e.getValue())) {
                    throw new PublishException("Repository \"" + e.getKey()
                            + "\" is configured differently by " + from.get(e.getKey()) + " and " + m.name()
                            + "; give it the same settings, or publish them apart (--module)");
                }
            }
        }
        return out;
    }

    /**
     * The modules to publish: those named with --module, else every module with a group that is not skipped. In a
     * workspace whose root has no maven-publish.jsonc, but where some modules have their own, only those are published.
     * Modules without a group, skipped, or without settings of their own there, are left out in silence, also when
     * named with --module: on the {@code publish} alias another extension may publish them, and an action with
     * nothing to do says nothing (jpm's ADR 0023). Empty when there is nothing to do.
     */
    static List<Project.Module> select(Project project, Options o) {
        List<Project.Module> out = new ArrayList<>();
        if (!o.modules().isEmpty()) {
            for (String n : o.modules()) {
                Project.Module m = project.module(n);
                if (m == null) throw new PublishException("No module named \"" + n + "\"");
                if (!publishable(project, m) || out.contains(m)) continue;
                out.add(m);
            }
            List<Project.Module> all = new ArrayList<>(out);
            for (Project.Module m : releasable(project))
                if (!all.contains(m)) all.add(m);
            distinct(all);
            return out;
        }
        out.addAll(releasable(project));
        distinct(out);
        return out;
    }

    private static boolean onlyConfigured(Project project) {
        return project.workspace()
                && project.settings().isEmpty()
                && project.modules().stream().anyMatch(Project.Module::ownSettings);
    }

    /**
     * The modules a run without --module publishes.
     */
    private static List<Project.Module> releasable(Project project) {
        return project.modules().stream().filter(m -> publishable(project, m)).toList();
    }

    /**
     * Whether maven-publish has something to do for a module, named with --module or not.
     */
    private static boolean publishable(Project project, Project.Module m) {
        return m.groupId() != null
                && !Boolean.TRUE.equals(m.settings().get("skip"))
                && (!onlyConfigured(project) || m.ownSettings());
    }

    /**
     * Refuses modules with the same group and artifact id, whatever their versions: they would be one artifact to
     * Maven.
     */
    private static void distinct(List<Project.Module> modules) {
        Map<String, String> seen = new LinkedHashMap<>();
        for (Project.Module m : modules) {
            for (String ga : KotlinPublication.coordinates(m)) {
                String before = seen.putIfAbsent(ga, m.name());
                if (before != null)
                    throw new PublishException(before + " and " + m.name() + " are both published as " + ga
                            + "; give one another \"name\" or \"group\" in its " + Project.FILE);
            }
        }
    }
}
