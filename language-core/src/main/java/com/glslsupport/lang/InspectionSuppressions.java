package com.glslsupport.lang;

import java.util.*;
import java.util.regex.Pattern;

/** Suppress an inspection only at the next statement or directive. Compiler messages never use this path. */
public final class InspectionSuppressions {
    private InspectionSuppressions() {}
    private static final Pattern COMMENT = Pattern.compile(
        "(?://|/\\*)\\h*noinspection\\h+([A-Za-z0-9_]+(?:\\h*,\\h*[A-Za-z0-9_]+)*)\\h*(?:\\*/)?");
    private static final Set<Editing.Rule> LEGACY =
        EnumSet.of(Editing.Rule.UNUSED_LOCAL, Editing.Rule.SHADOWING, Editing.Rule.DUPLICATE_MACRO,
            Editing.Rule.UNREACHABLE_CODE, Editing.Rule.MISSING_VERSION);
    private static int anchor(Syntax f, int pos) {
        int i = f.indexAt(pos);
        if (i >= f.code.size()) return -1;
        if (f.code.get(i).kind() == Lexer.Kind.DIRECTIVE) return i;
        int limit = Math.max(0, i - 256);
        int label = -1;
        while (i > limit) {
            var prior = f.code.get(i - 1);
            if (prior.kind() == Lexer.Kind.DIRECTIVE || Set.of("{", "}").contains(prior.text())) return i;
            if (prior.text().equals(";")) {
                int loop = enclosingFor(f, i - 1, limit);
                if (loop < 0) return i;
                i = loop;
                continue;
            }
            // A ternary colon is part of the expression. Only case/default introduce labels.
            if (prior.text().equals(":")) label = i;
            if (label >= 0 && Set.of("case", "default").contains(prior.text())) return label;
            i--;
        }
        return i == 0 ? i : -1;
    }
    private static int enclosingFor(Syntax f, int semicolon, int limit) {
        for (int j = semicolon - 1; j >= limit; j--) {
            if (f.word(j).equals("{") || f.word(j).equals("}")) return -1;
            if (f.word(j).equals("(") && f.match[j] > semicolon && f.word(j - 1).equals("for"))
                return j - 1;
        }
        return -1;
    }
    private static int before(Syntax f, int offset) {
        int a = 0, b = f.tokens.size();
        while (a < b) {
            int m = (a + b) >>> 1;
            if (f.tokens.get(m).start() < offset)
                a = m + 1;
            else
                b = m;
        }
        return a - 1;
    }
    private record Marker(Lexer.Token comment, List<String> ids, int from, int to) {}
    private static Marker marker(Syntax f, int i) {
        if (i < 0) return null;
        int k = before(f, f.code.get(i).start());
        if (k >= 0 && f.tokens.get(k).kind() == Lexer.Kind.SPACE) {
            String gap = f.tokens.get(k--).text();
            if (!gap.matches("\\h*(?:\\R\\h*)?")) return null;
        }
        if (k < 0) return null;
        var t = f.tokens.get(k);
        if (t.kind() != Lexer.Kind.COMMENT || t.text().length() > 512) return null;
        var match = COMMENT.matcher(t.text());
        if (!match.matches()) return null;
        if (t.text().startsWith("//") &&
            !f.source.substring(f.source.lastIndexOf('\n', t.start() - 1) + 1, t.start()).isBlank())
            return null;
        return new Marker(t, List.of(match.group(1).split("\\h*,\\h*")), t.start() + match.start(1),
            t.start() + match.end(1));
    }
    public static boolean suppressed(Syntax f, Editing.Finding issue) {
        Marker m = marker(f, anchor(f, issue.start()));
        return m != null && (m.ids.contains(issue.rule().id()) ||
                                LEGACY.contains(issue.rule()) && m.ids.contains("GlslSupportAnalysis"));
    }
    public static Editing.Change suppress(String file, Syntax f, Editing.Finding issue) {
        int i = anchor(f, issue.start());
        if (i < 0 || suppressed(f, issue)) return null;
        Marker m = marker(f, i);
        if (m != null) return new Editing.Change(file, m.to, m.to, "," + issue.rule().id());
        int at = f.code.get(i).start();
        int lineStart = f.source.lastIndexOf('\n', at - 1) + 1;
        int prev = lineStart - 2;
        if (prev >= 0 && f.source.charAt(prev) == '\r') prev--;
        if (prev >= 0 && f.source.charAt(prev) == '\\') return null;
        String line = f.source.substring(lineStart, at);
        String token = f.code.get(i).text();
        if (line.stripTrailing().endsWith("\\") || token.contains("\\\n") || token.contains("\\\r"))
            return null;
        // Inline block comments preserve line numbering, branch boundaries and adjacent statements.
        return new Editing.Change(file, at, at, "/*noinspection " + issue.rule().id() + "*/ ");
    }
    public static Editing.Change remove(String file, Syntax f, int caret) {
        int i = f.indexAt(caret);
        if (i == f.code.size()) return null;
        var m = marker(f, i);
        if (m == null || caret < m.comment.start() || caret > m.comment.end()) return null;
        var keep = new ArrayList<>(m.ids);
        int index = 0;
        for (int j = m.from; j < Math.min(m.to, caret); j++)
            if (f.source.charAt(j) == ',') index++;
        var id = keep.remove(index);
        if (!id.equals("GlslSupportAnalysis") &&
            Arrays.stream(Editing.Rule.values()).noneMatch(r -> r.id().equals(id)))
            return null;
        if (!keep.isEmpty()) return new Editing.Change(file, m.from, m.to, String.join(",", keep));
        int end = m.comment.end();
        if (end < f.source.length() && f.source.charAt(end) == ' ') end++;
        int start = m.comment.start();
        // A comment can be the only separator between tokens. Never splice them on removal.
        boolean separate =
            start > 0 && end < f.source.length() && f.source.charAt(start - 1) != '\ufeff' &&
            !Character.isWhitespace(f.source.charAt(start - 1)) &&
            !Character.isWhitespace(f.source.charAt(end)) && "{};:".indexOf(f.source.charAt(start - 1)) < 0;
        return new Editing.Change(file, start, end, separate ? " " : "");
    }
}
