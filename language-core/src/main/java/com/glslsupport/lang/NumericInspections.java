package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Deliberately small proof domain. Never approximate a compound expression by its last token. */
final class NumericInspections {
    private static final Set<String> FUNCTIONS =
        Set.of("clamp", "smoothstep", "sqrt", "inversesqrt", "log", "log2", "asin", "acos", "atan", "pow");
    private static final Pattern FLOAT =
        Pattern.compile("(?:(?:[0-9]+\\.[0-9]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|[0-9]+[eE][+-]?[0-9]+)[fF]?");
    private static final Pattern DECIMAL = Pattern.compile("[1-9][0-9]{0,9}");
    private final Workspace graph;
    private final String file;
    private final Syntax f;
    private final List<Editing.Finding> findings;
    private final boolean es, reducedPrecision;
    private final int version;
    private int macroEnd = -1;

    NumericInspections(Workspace graph, String file, List<Editing.Finding> findings) {
        this.graph = graph;
        this.file = file;
        this.f = graph.files.get(file);
        this.findings = findings;
        var preamble = graph.preamble(file);
        es = preamble.containsKey("GL_ES");
        reducedPrecision = es || preamble.containsKey("VULKAN");
        String number = preamble.getOrDefault("__VERSION__", "");
        version = number.matches("[0-9]{3}") ? Integer.parseInt(number) : 0;
    }

    void call(int i) {
        if (i <= macroEnd) return;
        String name = f.word(i);
        int close = f.match[i + 1], at = f.code.get(i).start();
        if (graph.mayExpand(name)) {
            // The preprocessor may discard an argument or change its meaning.
            macroEnd = close < 0 ? f.code.size() : close;
            return;
        }
        if (!FUNCTIONS.contains(name) || close <= i + 2 || close - i > 64 || f.word(i - 1).equals(".") ||
            !graph.active(file, at) || !graph.certain(file, at) ||
            !graph.certain(file, f.code.get(close).start()) || !Catalog.has(name, "functions") ||
            !graph.resolve(file, at).isEmpty())
            return;

        var args = new ArrayList<Argument>(3);
        int first = i + 2;
        for (int p = first; p <= close; p++) {
            if (p == close || f.word(p).equals(",")) {
                if (first == p || args.size() == 3) return;
                args.add(new Argument(first, p - 1));
                first = p + 1;
            } else if (f.code.get(p).kind() == Lexer.Kind.DIRECTIVE)
                return;
            else if (f.match[p] > p)
                p = f.match[p];
        }
        switch (name) {
            case "clamp", "smoothstep" -> bounds(name, args);
            case "pow", "atan" -> pair(name, args);
            default -> domain(name, args);
        }
    }

    private record Argument(int first, int last) {}
    private Argument ungroup(Argument arg) {
        int first = arg.first, last = arg.last;
        while (f.word(first).equals("(") && f.match[first] == last) {
            first++;
            last--;
        }
        return new Argument(first, last);
    }

    private String variableType(int i) {
        if (!f.ident(i) || graph.mayExpand(f.word(i))) return "";
        int at = f.code.get(i).start();
        var hits = graph.resolve(file, at);
        if (hits.size() != 1) return "";
        var hit = hits.getFirst();
        var symbol = hit.symbol();
        var owner = graph.files.get(hit.file());
        return (symbol.local() || symbol.kind() == Syntax.Kind.GLOBAL) &&
                !owner.word(owner.indexAt(symbol.at()) + 1).equals("[") &&
                (!file.equals(hit.file()) || symbol.at() <= at) && graph.certain(hit.file(), symbol.at())
            ? symbol.type()
            : "";
    }

    void integerDivision(int equals) {
        if (equals <= macroEnd || es || version < 120 || !f.word(equals + 4).equals(";") ||
            !f.ident(equals - 1))
            return;
        int at = f.code.get(equals).start();
        if (!graph.active(file, at) || !graph.certain(file, at)) return;
        String left = f.word(equals + 1), right = f.word(equals + 3);
        if (!DECIMAL.matcher(left).matches() || !DECIMAL.matcher(right).matches()) return;
        long a = Long.parseLong(left), b = Long.parseLong(right);
        if (a > Integer.MAX_VALUE || b > Integer.MAX_VALUE || a % b == 0) return;
        int name = equals - 1;
        var decl = f.declaration(f.code.get(name).start());
        if (decl == null ? !Set.of("{", "}", ";", "").contains(f.word(name - 1))
                         : !f.word(name - 1).equals("float"))
            return;
        if (!variableType(name).equals("float")) return;
        findings.add(new Editing.Finding(INTEGER_DIVISION, f.code.get(equals + 1).start(),
            f.code.get(equals + 3).end(), "Integer division gives " + (a / b) + " before conversion to float"));
    }

    private void report(Editing.Rule rule, Argument first, Argument last, String message) {
        findings.add(
            new Editing.Finding(rule, f.code.get(first.first).start(), f.code.get(last.last).end(), message));
    }

    private record Constants(String type, List<BigDecimal> values) {}
    private Constants constant(Argument input, boolean constructor, boolean needValue) {
        var arg = ungroup(input);
        int i = arg.first, last = arg.last;
        var value = literal(arg, needValue);
        if (value != null) return new Constants("float", List.of(value));
        if (version >= (es ? 300 : 130) && last >= i && last - i <= 1 && f.word(last).length() <= 11 &&
            f.word(last).matches("(?:0|[1-9][0-9]{0,9})[uU]?")) {
            boolean negative = f.word(i).equals("-");
            boolean unsigned = f.word(last).matches(".*[uU]");
            if (i != last && !negative && !f.word(i).equals("+") || unsigned &&negative) return null;
            long n = Long.parseLong(f.word(last).replaceAll("[uU]$", ""));
            if (n > (unsigned ? 0xffffffffL : Integer.MAX_VALUE) || needValue && reducedPrecision && n > 127) return null;
            return new Constants(unsigned ? "uint" : "int", List.of(BigDecimal.valueOf(negative ? -n : n)));
        }
        String type = f.word(i);
        if (!constructor || !type.matches("[iu]?vec[234]") || !f.word(i + 1).equals("(") ||
            f.match[i + 1] != last || graph.mayExpand(type) ||
            !graph.resolve(file, f.code.get(i).start()).isEmpty())
            return null;
        int width = type.charAt(type.length() - 1) - '0';
        String component = type.startsWith("u") ? "uint" : type.startsWith("i") ? "int" : "float";
        var ends = Workspace.arguments(f, i + 1);
        if (ends.size() != 1 && ends.size() != width || ends.getLast() != last - 1) return null;
        var values = new ArrayList<BigDecimal>();
        int next = i + 2;
        for (int end : ends) {
            var part = constant(new Argument(next, end), false, needValue);
            if (part == null || !component.equals(part.type)) return null;
            values.add(part.values.getFirst());
            next = end + 2;
        }
        if (values.size() == 1) return new Constants(type, Collections.nCopies(width, values.getFirst()));
        return new Constants(type, values);
    }

    private void bounds(String name, List<Argument> args) {
        if (args.size() != 3) return;
        boolean clamp = name.equals("clamp");
        var first = args.get(clamp ? 1 : 0);
        var last = args.get(clamp ? 2 : 1);
        var lower = constant(first, true, true);
        if (lower == null) return;
        var upper = constant(last, true, true);
        if (upper == null || !lower.type.equals(upper.type)) return;
        var x = ungroup(args.get(clamp ? 0 : 2));
        // Only the overload depends on x. Rounding x cannot change the ordering of the two bounds.
        var input = constant(x, true, false);
        String type = input != null ? input.type : x.first == x.last ? variableType(x.first) : "";
        int count = lower.values.size();
        if (!type.equals(lower.type) &&
            !(count == 1 && type.matches("[iu]?vec[234]") && Workspace.swizzle(type, 1).equals(lower.type)))
            return;
        boolean real = lower.type.equals("float") || lower.type.startsWith("vec");
        if (!clamp && !real) return;
        var bad = new ArrayList<String>();
        for (int k = 0; k < count; k++) {
            var lo = lower.values.get(k);
            var hi = upper.values.get(k);
            int order = lo.compareTo(hi);
            if (order < 0 || order == 0 && clamp) continue;
            if (real && order > 0 && Math.nextUp(hi.floatValue()) >= lo.floatValue()) continue;
            bad.add("xyzw".substring(k, k + 1));
        }
        if (bad.isEmpty()) return;
        var lo = lower.values.getFirst();
        var hi = upper.values.getFirst();
        String message = count > 1 ? name + " has invalid bounds in components " + String.join(", ", bad)
                         : clamp   ? "clamp minimum " + lo + " exceeds maximum " + hi
                         : lo.compareTo(hi) == 0
                             ? "smoothstep edges are both " + lo + ". The first edge must be smaller"
                             : "smoothstep first edge " + lo + " exceeds second edge " + hi;
        report(clamp ? CLAMP_BOUNDS : SMOOTHSTEP_EDGES, first, last, message);
    }

    private void pair(String name, List<Argument> args) {
        if (args.size() != 2) return;
        var first = args.getFirst();
        var last = args.getLast();
        var x = literal(first);
        var y = literal(last);
        if (x == null) return;
        if (y == null) {
            var exponent = ungroup(last);
            if (name.equals("pow") && x.signum() < 0 && exponent.first == exponent.last &&
                variableType(exponent.first).equals("float"))
                report(POW_DOMAIN, first, first, "pow is undefined for a negative base");
            return;
        }
        if (name.equals("atan")) {
            if (x.signum() == 0 && y.signum() == 0)
                report(MATH_DOMAIN, first, last, "atan is undefined when both arguments are zero");
        } else if (x.signum() < 0)
            report(POW_DOMAIN, first, first, "pow is undefined for a negative base");
        else if (x.signum() == 0 && y.signum() <= 0)
            report(POW_DOMAIN, first, last, "pow requires a positive exponent for a zero base");
    }

    private void domain(String name, List<Argument> args) {
        if (args.size() != 1) return;
        var arg = args.getFirst();
        var value = literal(arg);
        if (value == null) return;
        String requirement = switch (name) {
            case "sqrt" -> value.signum() < 0 ? "a nonnegative argument" : null;
            case "log", "log2", "inversesqrt" -> value.signum() <= 0 ? "a positive argument" : null;
            case "acos", "asin" ->
                Math.abs(value.floatValue()) > Math.nextUp(1.0f) ? "an argument in [-1, 1]" : null;
            default -> null;
        };
        if (requirement != null)
            report(MATH_DOMAIN, arg, arg, name + " requires " + requirement + ", got " + value);
    }

    BigDecimal number(int first, int last) {
        return literal(new Argument(first, last));
    }

    private BigDecimal literal(Argument arg) {
        return literal(arg, true);
    }

    private BigDecimal literal(Argument arg, boolean needValue) {
        arg = ungroup(arg);
        int index = arg.first;
        boolean negative = f.word(index).equals("-");
        if (negative || f.word(index).equals("+")) index++;
        if (index != arg.last || f.code.get(index).kind() != Lexer.Kind.NUMBER) return null;
        String token = f.word(index);
        if (token.length() > 48 || !FLOAT.matcher(token).matches()) return null;
        if (token.endsWith("f") || token.endsWith("F")) {
            if (version < (es ? 300 : 120)) return null;
            token = token.substring(0, token.length() - 1);
        }
        try {
            BigDecimal value = new BigDecimal(token);
            if (value.scale() < -80 || value.scale() > 80) return null;
            float rounded = value.floatValue();
            if (!Float.isFinite(rounded) || value.signum() != 0 && rounded < Float.MIN_NORMAL) return null;
            // For ES and relaxed precision use only small values exactly representable even at lowp.
            if (needValue && reducedPrecision &&
                (value.compareTo(BigDecimal.ONE) > 0 ||
                    value.multiply(BigDecimal.valueOf(256)).stripTrailingZeros().scale() > 0))
                return null;
            return negative ? value.negate() : value;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
