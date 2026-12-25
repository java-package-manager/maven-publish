package dev.jpm.mavenpublish;

import dev.jpm.api.json.Jsonc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validates the settings of {@value Project#FILE}: the one place that knows its keys and their values. Publishing
 * refuses settings with errors, and {@code jpm check} ({@link Check}) reports them with their lines.
 */
final class Settings {
    static final List<String> KEYS = List.of(
            "$schema",
            "name",
            "group",
            "repositories",
            "developers",
            "scm",
            "sources",
            "javadoc",
            "sign",
            "skip"
    );
    static final List<String> REPOSITORY_KEYS = List.of("type", "url", "snapshots", "publishingType");
    static final List<String> DEVELOPER_KEYS = List.of("id", "name", "email", "organization", "url");
    static final String COORDINATE = "[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*";
    static final String URL = "(?i)(https?|file)://.+";

    /**
     * A problem as {@code jpm check} takes it: severity "error" or "warning", the file relative to the project and
     * the line, when known.
     */
    record Problem(String severity, String message, String file, Integer line, String hint) {
        static Problem error(String message, String file, Integer line, String hint) {
            return new Problem("error", message, file, line, hint);
        }

        static Problem warning(String message, String file, Integer line, String hint) {
            return new Problem("warning", message, file, line, hint);
        }

        boolean error() {
            return severity.equals("error");
        }

        Map<String, Object> json() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("severity", severity);
            out.put("message", message);
            if (file != null) out.put("file", file);
            if (line != null) out.put("line", line);
            if (hint != null) out.put("hint", hint);
            return out;
        }

        @Override
        public String toString() {
            String where = file == null ? "" : file + (line == null ? "" : ":" + line) + ": ";
            return where + message + (hint == null ? "" : " (" + hint + ")");
        }
    }

    /**
     * A parsed settings file: its values, and what is wrong with them.
     */
    record Parsed(Map<String, Object> values, Jsonc.Node node, String source, List<Problem> problems) {
        Integer line(String key) {
            if (node == null || node.members == null || !node.members.containsKey(key)) return null;
            return Jsonc.lineOf(source, node.members.get(key).keyStart);
        }
    }

    private final String file;
    private final String source;
    private final List<Problem> problems = new ArrayList<>();

    private Settings(String file, String source) {
        this.file = file;
        this.source = source;
    }

    /**
     * Reads and validates a settings file, shown as {@code shown} in problems. Its values are empty when it is not
     * an object.
     */
    static Parsed read(Path path, String shown) {
        String src;
        try {
            src = Files.readString(path);
        } catch (IOException e) {
            return new Parsed(
                    Map.of(),
                    null,
                    "",
                    List.of(Problem.error("cannot be read: " + e.getMessage(), shown, null, null))
            );
        }
        Jsonc.Node node;
        try {
            node = Jsonc.parseNode(src);
        } catch (Jsonc.ParseException e) {
            return new Parsed(Map.of(), null, src, List.of(Problem.error(e.getMessage(), shown, e.line, null)));
        }
        Settings s = new Settings(shown, src);
        s.root(node.value, node);
        return new Parsed(Project.map(node.value), node, src, List.copyOf(s.problems));
    }

    /**
     * Validates settings that come without their text, such as those a test gives.
     */
    static List<Problem> check(Object values, String shown) {
        Settings s = new Settings(shown, null);
        s.root(values, null);
        return List.copyOf(s.problems);
    }

    /**
     * Throws the errors among the problems, as publishing stops on them.
     */
    static void require(List<Problem> problems) {
        List<String> errors = problems.stream()
                .filter(Problem::error)
                .map(Problem::toString)
                .toList();
        if (errors.size() == 1) throw new PublishException(errors.getFirst());
        if (!errors.isEmpty()) throw new PublishException(String.join("\n  ", errors));
    }

    private Integer line(Jsonc.Node node) {
        return node == null || source == null ? null : Jsonc.lineOf(source, node.start);
    }

    private Integer keyLine(Jsonc.Node parent, String key) {
        if (parent == null || source == null || parent.members == null || !parent.members.containsKey(key)) return null;
        return Jsonc.lineOf(source, parent.members.get(key).keyStart);
    }

    private static Jsonc.Node child(Jsonc.Node parent, String key) {
        return parent == null ? null : parent.get(key);
    }

    private static Jsonc.Node item(Jsonc.Node parent, int i) {
        return parent == null || parent.items == null || i >= parent.items.size() ? null : parent.items.get(i);
    }

    private void error(String message, Jsonc.Node at, String hint) {
        problems.add(Problem.error(message, file, line(at), hint));
    }

    private void unknown(String key, String where, Jsonc.Node parent, List<String> known) {
        problems.add(Problem.error(
                "unknown key \"" + key + "\"" + where,
                file,
                keyLine(parent, key),
                "it takes " + String.join(", ", known.stream().map(k -> "\"" + k + "\"").toList())
        ));
    }

    private void root(Object value, Jsonc.Node node) {
        if (!(value instanceof Map)) {
            error("must be an object", node, null);
            return;
        }
        for (Map.Entry<String, Object> e : Project.map(value).entrySet()) {
            String key = e.getKey();
            Object v = e.getValue();
            Jsonc.Node at = child(node, key);
            switch (key) {
                case "$schema", "scm" -> string(key, v, at);
                case "name" -> coordinate(key, v, at, "artifact", "my-lib");
                case "group" -> coordinate(key, v, at, "group", "com.example");
                case "repositories" -> repositories(v, at);
                case "developers" -> developers(v, at);
                case "sources", "sign", "skip" -> {
                    if (!(v instanceof Boolean)) error("\"" + key + "\" must be true or false", at, null);
                }
                case "javadoc" -> javadoc(v, at);
                default -> unknown(key, "", node, KEYS.subList(1, KEYS.size()));
            }
        }
    }

    private void string(String key, Object v, Jsonc.Node at) {
        if (!(v instanceof String)) error("\"" + key + "\" must be a string", at, null);
    }

    private void coordinate(String key, Object v, Jsonc.Node at, String kind, String example) {
        if (!(v instanceof String s) || !s.matches(COORDINATE))
            error("\"" + key + "\" must be a Maven " + kind + " id, such as \"" + example + "\"", at, null);
    }

    private void repositories(Object v, Jsonc.Node at) {
        if (!(v instanceof Map)) {
            error(
                    "\"repositories\" must be an object of repositories by name",
                    at,
                    "such as { \"myrepo\": { \"url\": \"https://...\" } }"
            );
            return;
        }
        for (Map.Entry<String, Object> e : Project.map(v).entrySet())
            repository(e.getKey(), e.getValue(), child(at, e.getKey()));
    }

    private void repository(String name, Object v, Jsonc.Node at) {
        String which = "repository \"" + name + "\"";
        if (!(v instanceof Map)) {
            error(which + " must be an object", at, "such as { \"url\": \"https://...\" }");
            return;
        }
        Map<String, Object> cfg = Project.map(v);
        for (Map.Entry<String, Object> e : cfg.entrySet()) {
            Jsonc.Node vat = child(at, e.getKey());
            Object value = e.getValue();
            switch (e.getKey()) {
                case "type" -> {
                    if (!"maven".equals(value) && !"central".equals(value))
                        error(which + ": \"type\" must be \"maven\" or \"central\"", vat, null);
                }
                case "url", "snapshots" -> {
                    if (!(value instanceof String s) || !s.matches(URL))
                        error(which + ": \"" + e.getKey() + "\" must be an http(s):// or file:// URL", vat, null);
                }
                case "publishingType" -> {
                    if (!"automatic".equals(value) && !"user_managed".equals(value))
                        error(which + ": \"publishingType\" must be \"automatic\" or \"user_managed\"", vat, null);
                }
                default -> unknown(e.getKey(), " in " + which, at, REPOSITORY_KEYS);
            }
        }
        if (!"central".equals(cfg.get("type")) && !cfg.containsKey("url"))
            error(which + " has no \"url\"", at, "Maven Central is { \"type\": \"central\" }");
    }

    private void developers(Object v, Jsonc.Node at) {
        if (!(v instanceof List<?> list)) {
            error("\"developers\" must be a list", at, "such as [{ \"name\": \"Your Name\" }]");
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            Jsonc.Node dat = item(at, i);
            if (!(list.get(i) instanceof Map)) {
                error("a developer must be an object", dat, "such as { \"name\": \"Your Name\" }");
                continue;
            }
            for (Map.Entry<String, Object> e : Project.map(list.get(i)).entrySet()) {
                if (!DEVELOPER_KEYS.contains(e.getKey())) unknown(e.getKey(), " in a developer", dat, DEVELOPER_KEYS);
                else if (!(e.getValue() instanceof String))
                    error("a developer's \"" + e.getKey() + "\" must be a string", child(dat, e.getKey()), null);
            }
        }
    }

    private void javadoc(Object v, Jsonc.Node at) {
        if (v instanceof Boolean) return;
        if (!(v instanceof Map)) {
            error("\"javadoc\" must be true, false or an object", at, null);
            return;
        }
        for (Map.Entry<String, Object> e : Project.map(v).entrySet()) {
            if (!e.getKey().equals("tags")) {
                problems.add(Problem.error(
                        "unknown key \"" + e.getKey() + "\" in \"javadoc\"",
                        file,
                        keyLine(at, e.getKey()),
                        "it takes \"tags\" (\"javadoc\": false turns javadoc off)"
                ));
                continue;
            }
            Jsonc.Node tat = child(at, "tags");
            if (!(e.getValue() instanceof Map)) {
                error("\"tags\" in \"javadoc\" must be an object", tat, null);
                continue;
            }
            for (Map.Entry<String, Object> t : Project.map(e.getValue()).entrySet()) {
                if (!t.getKey().matches("[A-Za-z][A-Za-z0-9_.-]*")
                        || !(t.getValue() instanceof String s)
                        || !s.matches("[A-Za-z]+:[^\\r\\n]*\\S[^\\r\\n]*"))
                    error(
                            "javadoc tag \"" + t.getKey() + "\" must be a tag name with \"placement:title\"",
                            child(tat, t.getKey()),
                            "such as \"apiNote\": \"a:API Note:\""
                    );
            }
        }
    }
}
