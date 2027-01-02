package com.glslsupport.lang;

import java.util.*;

/** Extra information for a diagnostic already reported by the compiler. */
public record
    CompilerAdvice(String explanation, Editing.Site declaration, List<InspectionRepairs.Choice> choices) {
    private static final CompilerAdvice NONE = new CompilerAdvice("", null, List.of());
    private static final List<String> SELECTORS = List.of("xyzw", "rgba", "stpq");

    public static CompilerAdvice at(Workspace graph, String file, int offset, String message) {
        var f = graph.files.get(file);
        if (f == null || !graph.active(file, offset) || !graph.certain(file, offset)) return NONE;
        int i = f.indexAt(offset);
        if (i >= f.code.size()) return NONE;
        if (f.code.get(i).kind() == Lexer.Kind.DIRECTIVE && message.toLowerCase(Locale.ROOT).contains("macro redefin")) {
            var previous = graph.previousDefinition(file, f.code.get(i).start());
            if (previous != null)
                return new CompilerAdvice("", Editing.Site.name(previous.file(), previous.symbol()), List.of());
        }
        if (message.contains("swizzle") && f.word(i - 1).equals(".") && f.ident(i) && f.ident(i - 2))
            return swizzle(graph, file, f, i, message);
        if (message.contains("index out of range") && f.word(i).equals("[")) return index(graph, file, f, i);
        if (message.contains("required extension") && f.ident(i)) return extension(graph, file, f, i, message);
        return NONE;
    }
    private static Workspace.Location binding(Workspace w, String file, Syntax f, int i) {
        if (!f.ident(i) || w.mayExpand(f.word(i))) return null;
        var hits = w.resolve(file, f.code.get(i).start());
        if (hits.size() != 1) return null;
        var hit = hits.getFirst();
        return w.certain(hit.file(), hit.symbol().at()) ? hit : null;
    }
    private static CompilerAdvice swizzle(Workspace w, String file, Syntax f, int i, String message) {
        var hit = binding(w, file, f, i - 2);
        if (hit == null || w.mayExpand(f.word(i))) return NONE;
        var owner = w.files.get(hit.file());
        if (owner.word(owner.indexAt(hit.symbol().at()) + 1).equals("[")) return NONE;
        var site = Editing.Site.name(hit.file(), hit.symbol());
        String type = hit.symbol().type();
        if (!type.matches("[iubd]?vec[234]")) return NONE;
        int width = type.charAt(type.length() - 1) - '0';
        String selectors = f.word(i);
        var info = new CompilerAdvice(
            "Valid selectors for " + type + " are " +
                String.join(", ", SELECTORS.stream().map(s -> s.substring(0, width)).toList()),
            site, List.of());
        if (message.contains("duplicate components"))
            return new CompilerAdvice(info.explanation + ". A write must select each component only once.", site, List.of());
        if (!message.contains("not from the same set") || selectors.length() > 4 || selectors.isEmpty() ||
            SELECTORS.stream().anyMatch(s -> selectors.chars().allMatch(c -> s.indexOf(c) >= 0)))
            return info;
        boolean writable = possibleWrite(f, i);
        var result = new ArrayList<InspectionRepairs.Choice>();
        for (var set : SELECTORS) {
            StringBuilder replacement = new StringBuilder();
            for (char c : selectors.toCharArray()) {
                int n = "xyzwrgbastpq".indexOf(c);
                if (n < 0 || n % 4 >= width) return info;
                // A repeated write destination is ambiguous even when its spellings differ.
                if (writable && replacement.indexOf(String.valueOf(set.charAt(n % 4))) >= 0)
                    return info;
                replacement.append(set.charAt(n % 4));
            }
            if (w.mayExpand(replacement.toString())) continue;
            result.add(new InspectionRepairs.Choice("Use " + replacement,
                new Editing.Change(file, f.code.get(i).start(), f.code.get(i).end(), replacement.toString())));
        }
        return new CompilerAdvice(info.explanation, site, List.copyOf(result));
    }

    private static boolean possibleWrite(Syntax f, int selector) {
        int left = selector - 3, right = selector + 1;
        // A bad selector can prevent overload resolution. An argument could be out or inout.
        while (f.word(left).equals("(")) {
            if (f.ident(left - 1) && !f.word(left - 1).equals("return")) return true;
            if (f.match[left] != right) break;
            left--;
            right++;
        }
        return Set.of(",", "++", "--").contains(f.word(left)) || Set.of(".", "[").contains(f.word(right)) ||
            Set.of("=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=", "++", "--")
                .contains(f.word(right));
    }

    private static CompilerAdvice index(Workspace w, String file, Syntax f, int open) {
        int name = open - 1;
        boolean row = f.word(name).equals("]");
        if (row) name = f.match[name] - 1;
        var hit = binding(w, file, f, name);
        if (hit == null) return NONE;
        var symbol = hit.symbol();
        var owner = w.files.get(hit.file());
        int decl = owner.indexAt(symbol.at());
        String type = symbol.type(), limit;
        if (owner.word(decl + 1).equals("[")) {
            if (row || !owner.word(decl + 3).equals("]") || !owner.word(decl + 2).matches("[1-9][0-9]{0,8}"))
                return NONE;
            limit = owner.word(decl + 2);
        } else if (type.matches("[iubd]?vec[234]") && !row)
            limit = type.substring(type.length() - 1);
        else if (type.matches("d?mat[234](?:x[234])?")) {
            int column = type.indexOf('t') + 1;
            limit = type.substring(row ? type.length() - 1 : column, (row ? type.length() - 1 : column) + 1);
        } else
            return NONE;
        return new CompilerAdvice("Valid " + (row ? "row " : "") + "indices for " + symbol.name() + " are 0–" +
                                      (Integer.parseInt(limit) - 1),
            Editing.Site.name(hit.file(), symbol), List.of());
    }

    private static CompilerAdvice extension(Workspace w, String file, Syntax f, int i, String message) {
        if (!w.needsSourceVersion(file) || !f.hasVersion() || w.mayExpand(f.word(i)) ||
            !w.resolve(file, f.code.get(i).start()).isEmpty())
            return NONE;
        var possible = new LinkedHashSet<String>();
        for (var entry : Catalog.entries(f.word(i)))
            for (String ext : entry.extensions().split(","))
                if (ext.startsWith("GL_")) possible.add(ext);
        var requested = new LinkedHashSet<String>();
        var compiler = java.util.regex.Pattern.compile("\\bGL_[a-zA-Z0-9_]+\\b").matcher(message);
        while (compiler.find())
            requested.add(compiler.group());
        if (!requested.isEmpty()) possible = requested;
        if (possible.isEmpty()) return NONE;
        int insert = -1;
        for (var token : f.code) {
            if (token.start() >= f.code.get(i).start()) break;
            if (token.kind() != Lexer.Kind.DIRECTIVE) continue;
            if (token.text().matches("#\\s*version\\s+.*")) insert = token.end();
            if (token.text().matches("(?s)#\\s*extension\\b.*") && w.active(file, token.start())) {
                var directive = java.util.regex.Pattern.compile("#\\s*extension\\s+(\\w+)\\s*:")
                    .matcher(token.text());
                if (!directive.lookingAt() || directive.group(1).equals("all")) return NONE;
                possible.remove(directive.group(1));
            }
        }
        if (insert < 0) return NONE;
        var result = new ArrayList<InspectionRepairs.Choice>();
        for (var ext : possible) {
            if (!w.preamble(file).containsKey(ext) || ext.contains("include") ||
                !ext.matches("GL_[A-Za-z0-9_]+"))
                continue;
            result.add(new InspectionRepairs.Choice("Require " + ext,
                new Editing.Change(file, insert, insert,
                    (f.source.contains("\r\n") ? "\r\n" : "\n") + "#extension " + ext + " : require")));
        }
        return new CompilerAdvice("", null, List.copyOf(result));
    }
}
