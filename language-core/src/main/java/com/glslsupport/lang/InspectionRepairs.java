package com.glslsupport.lang;

import java.util.*;

/**
 * Pure single-file proposals. The IDE replays the chosen proposal in each affected configuration before
 * writing.
 */
public final class InspectionRepairs {
    private InspectionRepairs() {}
    public record Choice(String title, Editing.Change edit) {}
    private static Choice edit(String title, String file, int start, int end, String value) {
        return new Choice(title, new Editing.Change(file, start, end, value));
    }
    /** An active body in a header already supplies the entry point. A prototype does not. */
    public static Choice entryPoint(Workspace graph, String file) {
        var root = graph.files.get(file);
        if (root == null || !graph.isRoot(file) || ShaderConfig.Stage.fromPath(file).isEmpty()
            || !graph.certain(file, 0) || graph.mayExpand("main")) return null;
        for (String path : graph.visible(file)) {
            var model = graph.files.get(path);
            for (var symbol : model.named("main")) {
                if (!graph.certain(path, symbol.at())) return null;
                if (!graph.active(path, symbol.at())) continue;
                if (symbol.kind() != Syntax.Kind.FUNCTION || !symbol.type().equals("void")
                    || !model.word(model.indexAt(symbol.end()) - 1).equals(";")) return null;
                int open = model.indexAt(symbol.at()) + 1, close = model.match[open];
                if (close != open + 1 && !(close == open + 2 && model.word(open + 1).equals("void")))
                    return null;
            }
        }
        if (!root.code.isEmpty()) {
            var last = root.code.getLast();
            if (last.kind() != Lexer.Kind.DIRECTIVE && !Set.of(";", "}").contains(last.text())) return null;
        }
        for (int i = 0; i < root.code.size(); i++) {
            if (root.match[i] < 0 && Set.of("(", ")", "{", "}", "[", "]").contains(root.word(i))
                && graph.active(file, root.code.get(i).start())) return null;
        }
        var text = root.source;
        if (text.stripTrailing().endsWith("\\") || !root.tokens.isEmpty()
            && root.tokens.getLast().text().startsWith("/*") && !root.tokens.getLast().text().endsWith("*/"))
            return null;
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String gap = text.isEmpty() ? "" : text.endsWith("\n") ? nl : nl + nl;
        return edit("Generate void main()", file, text.length(), text.length(),
            gap + "void main() {" + nl + "}" + nl);
    }
    public static List<Choice> choices(
        Workspace w, String file, Editing.Finding issue, ShaderConfig.Effective config) {
        var f = w.files.get(file);
        int i = f.indexAt(issue.start()), last = f.indexAt(issue.end() - 1);
        if (last >= f.code.size()) return List.of();
        int a = issue.start(), b = issue.end();
        String text = f.source.substring(a, b);
        if (!clean(text)) return List.of();
        switch (issue.rule()) {
            case CLAMP_BOUNDS, SMOOTHSTEP_EDGES -> {
                boolean clamp = issue.rule() == Editing.Rule.CLAMP_BOUNDS;
                // Vector bounds need lane-specific edits. Never swap all lanes for one bad component.
                if (text.contains("vec")) return List.of();
                int open = i - 1;
                // The first argument may itself be a constructor with commas or nested parentheses.
                if (clamp) {
                    while (open > 0 && last - open <= 64 && f.match[open] <= last) open--;
                }
                if (open <= 0 || !f.word(open).equals("(") || f.match[open] <= last ||
                    !f.word(open - 1).equals(clamp ? "clamp" : "smoothstep"))
                    return List.of();
                int close = f.match[open];
                var ends = Workspace.arguments(f, open);
                if (ends.size() != 3 || (clamp ? ends.getFirst() + 2 : open + 1) != i ||
                    ends.get(clamp ? 2 : 1) != last) return List.of();
                int comma = ends.get(clamp ? 1 : 0) + 1;
                if (comma <= i || comma >= last) return List.of();
                String lo = f.source.substring(a, f.code.get(comma - 1).end());
                String hi = f.source.substring(f.code.get(comma + 1).start(), b);
                String swapped = hi + ", " + lo;
                if (clamp) return List.of(edit("Swap bounds", file, a, b, swapped));
                int from = f.code.get(open - 1).start(), to = f.code.get(close).end();
                if (!clean(f.source.substring(from, to))) return List.of();
                String x =
                    f.source.substring(f.code.get(ends.get(1) + 2).start(), f.code.get(ends.getLast()).end());
                var math = new NumericInspections(w, file, new ArrayList<>());
                var left = math.number(i, comma - 1);
                var right = math.number(comma + 1, last);
                if (left == null || right == null) return List.of();
                if (left.compareTo(right) == 0)
                    return w.mayExpand("step") ||
                            w.visible(file).stream().anyMatch(k -> !w.files.get(k).named("step").isEmpty())
                        ? List.of()
                        : List.of(edit(
                              "Use step for a hard cutoff", file, from, to, "step(" + lo + ", " + x + ")"));
                return List.of(edit("Swap edges", file, a, b, swapped),
                    edit(
                        "Make fade descend", file, from, to, "(1.0 - smoothstep(" + swapped + ", " + x + "))"));
            }
            case INTEGER_DIVISION -> {
                return List.of(
                    edit("Use floating-point division", file, a, b, f.word(i) + ".0 / " + f.word(last) + ".0"),
                    edit("Keep integer result explicitly", file, a, b, "float(" + text + ")"));
            }
            case ASSIGNMENT_IN_CONDITION -> {
                if (i < 1 || i + 1 >= f.code.size()) return List.of();
                int first = f.code.get(i - 1).start(), end = f.code.get(i + 1).end();
                return List.of(edit("Compare instead", file, a, b, "=="),
                    edit("Parenthesize intentional assignment", file, first, end,
                        "(" + f.source.substring(first, end) + ")"));
            }
            case EMPTY_CONTROL_BODY -> {
                return List.of(edit("Attach block to condition", file, a, b, ""));
            }
            case DISCARDED_RESULT -> {
                int arg = i + 2;
                if (last != i + 3 || !f.ident(arg)) return List.of();
                var hits = w.resolve(file, f.code.get(arg).start());
                if (hits.size() != 1) return List.of();
                var s = hits.getFirst().symbol();
                if (s.kind() != Syntax.Kind.LOCAL || !f.word(f.indexAt(s.start())).equals(s.type()))
                    return List.of();
                return List.of(edit("Assign result to " + s.name(), file, a, a, s.name() + " = "));
            }
            case UNUSED_LOCAL -> {
                var s = f.declaration(a);
                if (s == null || !f.word(i - 1).equals(s.type()) ||
                    !Set.of("{", ";", "}").contains(f.word(i - 2)) || f.code.get(i - 1).start() != s.start())
                    return List.of();
                int stop = f.indexAt(s.end()) - 1;
                if (stop <= i || !f.word(stop).equals(";") || !clean(f.source.substring(s.start(), s.end())) ||
                    !alone(f, s.start(), s.end()))
                    return List.of();
                if (stop == i + 1 || stop == i + 3 && f.word(i + 1).equals("=") &&
                                         (f.code.get(i + 2).kind() == Lexer.Kind.NUMBER ||
                                             Set.of("true", "false").contains(f.word(i + 2))))
                    return List.of(edit("Remove unused declaration", file, s.start(), s.end(), ""));
                if (f.word(i + 1).equals("=") && f.ident(i + 2) && f.word(i + 3).equals("(") &&
                    f.match[i + 3] == stop - 1 && !w.mayExpand(f.word(i + 2))) {
                    var call = w.resolve(file, f.code.get(i + 2).start());
                    if (call.size() == 1 && call.getFirst().symbol().kind() == Syntax.Kind.FUNCTION)
                        return List.of(
                            edit("Keep call as statement", file, s.start(), f.code.get(i + 2).start(), ""));
                }
            }
            case UNREACHABLE_CODE -> {
                if (issue.related().isEmpty() || !f.word(last).equals(";") || text.contains("#") ||
                    text.contains("{") || text.contains("}") || !alone(f, a, b))
                    return List.of();
                String cause = f.word(f.indexAt(issue.related().getFirst().start()));
                if (!Set.of("return", "break", "continue", "discard").contains(cause)) return List.of();
                return List.of(
                    edit("Remove unreachable statements", file, a, b, text.replaceAll("[^\\r\\n]", "")));
            }
            case DUPLICATE_MACRO -> {
                if (i == 0 || issue.related().isEmpty()) return List.of();
                var prior = issue.related().getFirst();
                var here = f.code.get(i);
                var prev = f.code.get(i - 1);
                if (!file.equals(prior.file()) || prior.start() < prev.start() || prior.end() > prev.end() ||
                    !prev.text().equals(here.text()) || !clean(here.text()) || here.text().contains("\\") ||
                    !f.source.substring(prev.end(), here.start()).matches("\\h*\\R\\h*"))
                    return List.of();
                return List.of(edit("Remove repeated definition", file, here.start(), here.end(), ""));
            }
            case MISSING_VERSION -> {
                if (config.version() != 0 || f.hasVersion()) return List.of();
                var variants = new ArrayList<Choice>();
                var versions = switch (config.stage()) {
                    case VERTEX, FRAGMENT ->
                        List.of("330 core", "450 core", "460 core", "300 es", "310 es", "320 es");
                    case GEOMETRY -> List.of("330 core", "450 core", "460 core", "320 es");
                    case TESS_CONTROL, TESS_EVAL -> List.of("400 core", "450 core", "460 core", "320 es");
                    case COMPUTE -> List.of("430 core", "450 core", "460 core", "310 es", "320 es");
                    default -> List.of("460 core");
                };
                for (String v : versions) {
                    if (config.vulkan() > 0 && !(v.startsWith("450") || v.startsWith("460"))) continue;
                    if ("es".equals(config.profile()) && !v.endsWith("es")) continue;
                    if ("core".equals(config.profile()) && !v.endsWith("core")) continue;
                    if ("compatibility".equals(config.profile())) continue;
                    int at = v.endsWith("es") ? 0 : f.source.lastIndexOf('\n', a) + 1;
                    if (!f.source.substring(at, a).isBlank() && at != 0) at = 0;
                    if (at == 0 && f.source.startsWith("\ufeff")) at++;
                    String nl = f.source.contains("\r\n") ? "\r\n" : "\n";
                    variants.add(edit("Add #version " + v, file, at, at, "#version " + v + nl));
                }
                return variants;
            }
            default -> {
            }
        }
        return List.of();
    }
    private static boolean clean(String text) {
        return !text.contains("/*") && !text.contains("//") && !text.contains("\\\n") && !text.contains("\\\r");
    }
    private static boolean alone(Syntax f, int a, int b) {
        int end = f.source.indexOf('\n', b);
        return f.source.substring(f.source.lastIndexOf('\n', a) + 1, a).isBlank() &&
            f.source.substring(b, end < 0 ? f.source.length() : end).isBlank();
    }
}
