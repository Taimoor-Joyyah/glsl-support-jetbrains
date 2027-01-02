package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;

import java.util.*;
import java.util.function.IntPredicate;

/** Small, bounded syntax proofs. A partial operand or an ambiguous binding carries no evidence. */
final class ShaderInspections {
    private static final Set<String> PURE = Set.of("normalize", "inverse", "transpose", "abs", "sign", "floor",
        "ceil", "round", "fract", "sin", "cos", "tan", "sqrt", "inversesqrt", "exp", "log", "log2");
    private static final Set<String> START = Set.of("{", "}", ";", "");
    private static final Set<String> INT = Set.of("int", "uint");
    private static final Set<String> SIMPLE = Set.of("int", "uint", "float", "double", "bool", "vec2", "vec3",
        "vec4", "ivec2", "ivec3", "ivec4", "uvec2", "uvec3", "uvec4", "bvec2", "bvec3", "bvec4", "dvec2",
        "dvec3", "dvec4", "mat2", "mat3", "mat4");
    private final Workspace w;
    private final String file;
    private final Syntax f;
    private final List<Editing.Finding> found;
    private final IntPredicate active;
    private final NumericInspections math;
    private final ShaderConfig.Stage stage;
    private int macroEnd = -1;
    private Boolean multiLane;

    ShaderInspections(
        Workspace w, String file, List<Editing.Finding> found, IntPredicate active, NumericInspections math) {
        this.w = w;
        this.file = file;
        f = w.files.get(file);
        this.found = found;
        this.active = active;
        this.math = math;
        stage = w.stage(file);
    }
    private String word(int i) {
        return f.word(i);
    }
    private int start(int i) {
        return f.code.get(i).start();
    }
    private int end(int i) {
        return f.code.get(i).end();
    }
    private boolean live(int i) {
        return i >= 0 && i < f.code.size() && active.test(start(i));
    }
    private boolean plain(int a, int b) {
        if (a < 0 || b < a || b - a > 96 || !live(a) || !live(b)) return false;
        for (int i = a; i <= b; i++) {
            if (f.code.get(i).kind() == Lexer.Kind.DIRECTIVE || f.ident(i) && w.mayExpand(word(i)))
                return false;
        }
        return true;
    }
    private void report(Editing.Rule rule, int a, int b, String message) {
        found.add(new Editing.Finding(rule, start(a), end(b), message));
    }
    private void related(Editing.Rule rule, int a, int b, String message, int from, int to) {
        found.add(new Editing.Finding(
            rule, start(a), end(b), message, List.of(new Editing.Site(file, start(from), end(to)))));
    }
    private record Part(int a, int b) {}
    private Part strip(int a, int b) {
        while (a < b && word(a).equals("(") && f.match[a] == b) {
            a++;
            b--;
        }
        return new Part(a, b);
    }
    private List<Part> args(int open) {
        int close = f.match[open];
        if (close <= open || close - open > 96) return List.of();
        var result = new ArrayList<Part>();
        int first = open + 1;
        for (int i = first; i <= close; i++) {
            if (i == close || word(i).equals(",")) {
                if (first == i) return List.of();
                result.add(strip(first, i - 1));
                first = i + 1;
            } else if (f.match[i] > i)
                i = f.match[i];
        }
        return result;
    }
    private Workspace.Location variable(int i) {
        if (!f.ident(i) || word(i - 1).equals(".") || w.mayExpand(word(i))) return null;
        var hits = w.resolve(file, start(i));
        if (hits.size() != 1) return null;
        var hit = hits.getFirst();
        var s = hit.symbol();
        var owner = w.files.get(hit.file());
        if (!s.local() && s.kind() != Syntax.Kind.GLOBAL || !w.certain(hit.file(), s.at()) ||
            file.equals(hit.file()) && s.at() > start(i) || owner.word(owner.indexAt(s.at()) + 1).equals("["))
            return null;
        return hit;
    }
    private String type(int i) {
        var loc = variable(i);
        return loc == null ? "" : loc.symbol().type();
    }
    private Long integer(Part p) {
        int a = p.a;
        boolean neg = word(a).equals("-");
        if (neg || word(a).equals("+")) a++;
        if (a != p.b) return null;
        String v = word(a);
        if (v.length() > 11 || !v.matches("(?:0|[1-9][0-9]{0,9})[uU]?")) return null;
        boolean unsigned = v.endsWith("u") || v.endsWith("U");
        if (neg && unsigned) return null;
        long n = Long.parseLong(unsigned ? v.substring(0, v.length() - 1) : v);
        if (n > (unsigned ? 0xffffffffL : Integer.MAX_VALUE)) return null;
        return neg ? -n : n;
    }
    private String scalar(Part p) {
        if (p.a == p.b && f.ident(p.a)) return type(p.a);
        if (integer(p) != null) return word(p.b).matches(".*[uU]") ? "uint" : "int";
        return math.number(p.a, p.b) != null ? "float" : "";
    }

    void visit(int i) {
        if (i <= macroEnd) return;
        String op = word(i);
        switch (op) {
            case "if" -> {
                if (word(i + 1).equals("(")) condition(i);
            }
            case "=" -> {
                if (f.ident(i + 1)) self(i);
            }
            case "/", "%", "/=", "%=", "<<", ">>", "<<=", ">>=" -> arithmetic(i);
            case "<", ">=", ">", "<=" -> unsigned(i);
            default -> {
                if (f.ident(i) && word(i + 1).equals("(") && !word(i - 1).equals(".")) call(i);
            }
        }
    }

    void parameter(Syntax.Symbol s) {
        int n = f.indexAt(s.at()), open = f.indexAt(s.scopeStart()), close = f.match[open];
        if (close <= n || !word(close + 1).equals("{") || f.match[close + 1] < 0 || open < 2 ||
            !plain(open - 1, close) || s.owner().equals("main"))
            return;
        int i = n - 1;
        while (i > open && !word(i).equals(",")) {
            if (word(i).equals("out") || word(i).equals("inout")) return;
            i--;
        }
        for (int j = open - 2; j >= Math.max(0, open - 16) && !START.contains(word(j)); j--)
            if (word(j).equals("subroutine")) return;
        report(UNUSED_PARAMETER, n, n, "Unused input parameter '" + s.name() + "' in " + s.owner());
    }
    private void condition(int i) {
        int close = f.match[i + 1];
        if (close <= i + 2 || !plain(i, close)) return;
        if (word(close + 1).equals(";") && word(close + 2).equals("{") && f.match[close + 2] > close &&
            !word(f.match[close + 2] + 1).equals("else") && live(f.match[close + 2]) &&
            f.source.substring(end(close), start(close + 2)).matches("\\s*;\\s*") &&
            START.contains(word(i - 1)))
            related(EMPTY_CONTROL_BODY, close + 1, close + 1,
                "Empty if body. The following block runs unconditionally", i, close);
        if (close == i + 5 && word(i + 3).equals("=") && type(i + 2).equals("bool") &&
            (Set.of("true", "false").contains(word(i + 4)) || type(i + 4).equals("bool")))
            report(ASSIGNMENT_IN_CONDITION, i + 3, i + 3,
                "Assignment in an if condition. Did you mean to compare?");
    }

    // Only read the whole right operand. In particular x / 0.0 + y and x << (32 - 1) differ.
    private void arithmetic(int i) {
        if (i == 0 || !live(i)) return;
        boolean shift = word(i).startsWith("<<") || word(i).startsWith(">>");
        int last = i + 1;
        if (word(last).equals("("))
            last = f.match[last];
        else if (word(last).equals("-") || word(last).equals("+"))
            last++;
        if (last < i + 1 || !plain(i - 1, last)) return;
        String next = word(last + 1);
        // In x /= 0 + y the entire sum is the divisor. In x / 0 + y only the zero is.
        if (word(i).endsWith("=") && !Set.of(";", ",", ")", "]", ":").contains(next)) return;
        if (!Set.of(";", ",", ")", "]", "}", ":", "?", "==", "!=", "<", ">", "<=", ">=", "&&", "||",
                    "^^", "&", "|", "^", "<<", ">>").contains(next) &&
            (shift || !Set.of("+", "-", "*", "/", "%").contains(next)))
            return;
        Part rhs = strip(i + 1, last);
        Long amount = integer(rhs);
        if (shift) {
            if (amount == null || amount >= 0 && amount < 32) return;
        } else {
            var value = math.number(rhs.a, rhs.b);
            if (!(amount != null && amount == 0 || value != null && value.signum() == 0)) return;
        }
        int a = i - 1;
        if (word(a).equals(")")) a = f.match[a];
        else if (word(a - 1).equals(".")) a -= 2;
        if (a < 0 || !plain(a, i - 1)) return;
        String before = word(a - 1);
        if (!Set.of("(", "{", ";", ",", "=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<=", ">>=",
                    "return", "[", "?", ":", "&", "|", "^", "==", "!=").contains(before) &&
            (shift || !Set.of("+", "-").contains(before))) return;
        Part lhs = strip(a, i - 1);
        String left = scalar(lhs);
        if (lhs.b == lhs.a + 2) {
            var dest = destination(lhs);
            if (dest != null) left = dest.type;
        }
        if (shift) {
            if (INT.contains(left))
                report(SHIFT_COUNT, i + 1, last, "Shift count " + amount + " is outside 0–31 for " + left);
        } else if (left.equals(scalar(rhs)) &&
                   (INT.contains(left) || left.equals("float") && !word(i).startsWith("%"))) {
            report(ZERO_DIVISOR, i + 1, last, left + " operator '" + word(i) + "' has a zero divisor");
        }
    }
    private void unsigned(int i) {
        boolean reverse = word(i).equals(">") || word(i).equals("<=");
        int zero = reverse ? i - 1 : i + 1, name = reverse ? i + 1 : i - 1;
        if (!word(zero).equalsIgnoreCase("0u") || !plain(i - 1, i + 1) ||
            !Set.of("(", "=", "return", "&&", "||", ",", "?").contains(word(i - 2)) ||
            !Set.of(")", ";", "&&", "||", ",", "?").contains(word(i + 2)) || !type(name).equals("uint"))
            return;
        report(UNSIGNED_ZERO_COMPARISON, i - 1, i + 1,
            "An unsigned value cannot be negative. This comparison is always " +
                (word(i).length() == 1 ? "false" : "true"));
    }
    private record Destination(Workspace.Location loc, String lanes, String type) {}
    private Destination destination(Part p) {
        if (p.a > p.b) return null;
        var loc = variable(p.a);
        if (loc == null || !SIMPLE.contains(loc.symbol().type())) return null;
        String type = loc.symbol().type();
        if (p.b == p.a) {
            String lanes = type.matches("[iubd]?vec[234]") ? "0123".substring(0, type.charAt(type.length() - 1) - '0') : "";
            return new Destination(loc, lanes, type);
        }
        if (p.b != p.a + 2 || !word(p.a + 1).equals(".") || !Workspace.validSwizzle(type, word(p.b)))
            return null;
        StringBuilder lanes = new StringBuilder();
        for (char c : word(p.b).toCharArray())
            lanes.append("xyzwrgbastpq".indexOf(c) % 4);
        if (lanes.chars().distinct().count() != lanes.length()) return null;
        return new Destination(loc, lanes.toString(), Workspace.swizzle(type, lanes.length()));
    }
    private void self(int i) {
        int a = word(i - 2).equals(".") ? i - 3 : i - 1, b = word(i + 2).equals(".") ? i + 3 : i + 1;
        if (!word(a).equals(word(i + 1)) || !START.contains(word(a - 1)) || !word(b + 1).equals(";") ||
            !plain(a, b))
            return;
        var lhs = destination(new Part(a, i - 1));
        if (lhs != null && lhs.loc.symbol().kind() == Syntax.Kind.LOCAL &&
            lhs.equals(destination(new Part(i + 1, b))))
            related(SELF_ASSIGNMENT, i + 1, b, "Assignment writes the same local components back to themselves",
                a, i - 1);
    }
    private void call(int i) {
        int close = f.match[i + 1];
        String name = word(i);
        if (w.mayExpand(name)) {
            macroEnd = close < 0 ? f.code.size() : close;
            return;
        }
        if (close < i + 2 || close - i > 96 || !live(i) || f.declaration(start(i)) != null) return;
        boolean builtin = PURE.contains(name) || switch (name) {
            case "bitfieldExtract", "bitfieldInsert", "texelFetch", "mod", "barrier", "dFdx", "dFdy", "fwidth",
                "dFdxFine", "dFdyFine", "fwidthFine", "dFdxCoarse", "dFdyCoarse", "fwidthCoarse" ->
                true;
            default -> false;
        };
        if (!builtin && !f.named(name).stream().anyMatch(s -> s.kind() == Syntax.Kind.FUNCTION) &&
            w.visible(file).size() == 1)
            return;
        if (!plain(i, close)) return;
        var hits = w.resolve(file, start(i));
        if (!hits.isEmpty()) {
            if (hits.size() == 1 && hits.getFirst().symbol().kind() == Syntax.Kind.FUNCTION)
                outputs(i, hits.getFirst());
            return;
        }
        if (!builtin || !Catalog.has(name, "functions")) return;
        var parts = args(i + 1);
        switch (name) {
            case "bitfieldExtract", "bitfieldInsert" -> bitfield(name, parts);
            case "texelFetch" -> fetch(parts);
            case "mod" -> {
                if (parts.size() == 2 && scalar(parts.getFirst()).equals("float")) {
                    var b = parts.getLast();
                    var v = math.number(b.a, b.b);
                    if (v != null && v.signum() == 0) report(ZERO_DIVISOR, b.a, b.b, "mod has a zero divisor");
                }
            }
            case "barrier" -> {
                if (stage == ShaderConfig.Stage.COMPUTE && close == i + 2 && word(close + 1).equals(";"))
                    gated(i, true);
            }
            case "dFdx", "dFdy", "fwidth", "dFdxFine", "dFdyFine", "fwidthFine",
                "dFdxCoarse", "dFdyCoarse", "fwidthCoarse" -> {
                if (stage == ShaderConfig.Stage.FRAGMENT && parts.size() == 1) gated(i, false);
            }
            default -> {
                if (parts.size() != 1) return;
                var p = parts.getFirst();
                if (name.equals("normalize") || name.equals("inverse")) zeroConstructor(name, p);
                if (!START.contains(word(i - 1)) || !word(close + 1).equals(";") || p.a != p.b) return;
                var dest = destination(p);
                if (dest == null) return;
                String t = dest.type;
                boolean matrix = name.equals("inverse") || name.equals("transpose");
                if (matrix ? t.startsWith("mat") : t.equals("float") || t.startsWith("vec"))
                    report(DISCARDED_RESULT, i, close, "The return value of " + name + " is discarded");
            }
        }
    }
    private void zeroConstructor(String name, Part p) {
        boolean vector = name.equals("normalize");
        if (!word(p.a).matches(vector ? "vec[234]" : "mat([234])(?:x\\1)?") || !word(p.a + 1).equals("(") ||
            f.match[p.a + 1] != p.b)
            return;
        int width = word(p.a).charAt(3) - '0';
        var values = args(p.a + 1);
        if (!vector && values.size() == width) {
            boolean zeroColumn = false;
            for (var value : values) {
                if (!word(value.a).equals("vec" + width) || !word(value.a + 1).equals("(") ||
                    f.match[value.a + 1] != value.b) return;
                var components = args(value.a + 1);
                if (components.size() != 1 && components.size() != width) return;
                boolean allZero = true;
                for (var part : components) {
                    var v = math.number(part.a, part.b);
                    var n = integer(part);
                    if (v == null && n == null) return;
                    allZero &= v != null ? v.signum() == 0 : n == 0;
                }
                zeroColumn |= allZero;
            }
            if (zeroColumn)
                report(SINGULAR_INVERSE, p.a, p.b, "A matrix with a zero column has no inverse");
            return;
        }
        if (values.size() != 1 && values.size() != (vector ? width : width * width)) return;
        boolean column = false, zero = true;
        for (int j = 0; j < values.size(); j++) {
            Part arg = values.get(j);
            var v = math.number(arg.a, arg.b);
            if (v == null && integer(arg) == null) return;
            zero &= v != null ? v.signum() == 0 : integer(arg) == 0;
            if (!vector && (j + 1) % width == 0) {
                column |= zero;
                zero = true;
            }
        }
        if (vector && zero) report(ZERO_NORMALIZE, p.a, p.b, "A zero vector has no direction to normalize");
        if (!vector && (column || values.size() == 1 && zero))
            report(SINGULAR_INVERSE, p.a, p.b, "A matrix with a zero column has no inverse");
    }
    private void bitfield(String name, List<Part> parts) {
        int n = name.equals("bitfieldInsert") ? 4 : 3;
        if (parts.size() != n) return;
        var offset = parts.get(n - 2);
        var bits = parts.get(n - 1);
        Long a = integer(offset), b = integer(bits);
        if (a == null || b == null || a >= 0 && b >= 0 && a + b <= 32 || !scalar(offset).equals("int") ||
            !scalar(bits).equals("int"))
            return;
        String base = scalar(parts.getFirst());
        if (!INT.contains(base) && !base.matches("[iu]vec[234]") ||
            n == 4 && !scalar(parts.get(1)).equals(base)) return;
        report(
            BITFIELD_RANGE, offset.a, bits.b, "Offset " + a + " and width " + b + " must fit a 32-bit value");
    }
    private void fetch(List<Part> parts) {
        if (parts.size() != 3) return;
        Part s = parts.get(0), uv = parts.get(1), level = parts.get(2);
        if (s.a != s.b || !Set.of("sampler2D", "isampler2D", "usampler2D").contains(type(s.a)) ||
            !word(uv.a + 1).equals("(") || f.match[uv.a + 1] != uv.b || !scalar(level).equals("int"))
            return;
        var sub = args(uv.a + 1);
        if (word(uv.a).equals("textureSize") && sub.size() == 2 && sub.getFirst().a == sub.getFirst().b &&
            word(s.a).equals(word(sub.getFirst().a)) && w.resolve(file, start(uv.a)).isEmpty() &&
            integer(level) != null && integer(level) >= 0 && integer(level).equals(integer(sub.getLast())))
            report(TEXEL_FETCH_BOUNDS, uv.a, uv.b,
                "textureSize returns the extent. The final texel is at extent minus one");
        if (word(uv.a).equals("ivec2") && (sub.size() == 1 || sub.size() == 2) &&
            sub.stream().allMatch(p -> scalar(p).equals("int")) &&
            sub.stream().anyMatch(p -> integer(p) != null && integer(p) < 0))
            report(TEXEL_FETCH_BOUNDS, uv.a, uv.b, "A negative texel coordinate is outside the 2D texture");
    }

    private void outputs(int i, Workspace.Location hit) {
        var fn = hit.symbol();
        if (fn.parameters().size() < 2 || !w.certain(hit.file(), fn.at())) return;
        var parts = args(i + 1);
        if (parts.size() != fn.parameters().size()) return;
        var owner = w.files.get(hit.file());
        int open = owner.indexAt(fn.at()) + 1, close = owner.match[open];
        if (close <= open || close - open > 96) return;
        var outputs = new LinkedHashMap<Part, Destination>();
        int j = 0;
        boolean writable = false;
        for (int k = open + 1; k <= close; k++) {
            var token = owner.code.get(k);
            if (token.kind() == Lexer.Kind.DIRECTIVE || owner.ident(k) && w.mayExpand(owner.word(k)) ||
                owner.word(k).equals("["))
                return;
            if (Set.of("out", "inout").contains(owner.word(k))) writable = true;
            if (k != close && !owner.word(k).equals(",")) continue;
            if (j >= parts.size()) return;
            Part part = parts.get(j);
            var dest = destination(part);
            if (!fn.parameters().get(j).equals(dest == null ? scalar(part) : dest.type)) return;
            if (writable && dest != null) outputs.put(part, dest);
            writable = false;
            j++;
        }
        if (j != parts.size()) return;
        for (var a : outputs.entrySet())
            for (var b : outputs.entrySet()) {
                Part p = a.getKey(), q = b.getKey();
                var lhs = a.getValue();
                var rhs = b.getValue();
                if (p.a >= q.a || !lhs.loc.equals(rhs.loc)) continue;
                if (lhs.lanes.isEmpty() || rhs.lanes.isEmpty() ||
                    lhs.lanes.chars().anyMatch(c -> rhs.lanes.indexOf(c) >= 0)) {
                    related(OVERLAPPING_OUTPUTS, q.a, q.b,
                        "Output arguments of " + fn.display() + " overlap. Copy-back order is unspecified", p.a,
                        p.b);
                    return;
                }
            }
    }

    private boolean multipleInvocations() {
        if (multiLane != null) return multiLane;
        boolean multiple = false;
        for (int k = 0; k < f.code.size(); k++) {
            if (!word(k).equals("layout") || !word(k + 1).equals("(") || !live(k)) continue;
            int end = f.match[k + 1];
            if (end <= k + 1 || !word(end + 1).equals("in") || !word(end + 2).equals(";")) continue;
            if (!plain(k, end)) return multiLane = false;
            for (Part p : args(k + 1)) {
                if (!word(p.a).startsWith("local_size_")) continue;
                if (!word(p.a).matches("local_size_[xyz]") || p.b != p.a + 2 || !word(p.a + 1).equals("="))
                    return multiLane = false;
                Long n = integer(new Part(p.b, p.b));
                if (n == null || n < 1) return multiLane = false;
                multiple |= n > 1;
            }
        }
        return multiLane = multiple;
    }
    private void gated(int i, boolean barrier) {
        // Admit only a directly enclosing if, or the immediately preceding conditional return.
        int close = i - 1;
        boolean early = false;
        if (barrier && word(i - 1).equals(";") && word(i - 2).equals("return")) {
            close = i - 3;
            early = true;
        } else if (barrier && word(i - 1).equals("}") && word(i - 2).equals(";") &&
                   word(i - 3).equals("return") && word(i - 4).equals("{")) {
            close = i - 5;
            early = true;
        } else {
            // Inside a braced arm, earlier ordinary statements do not end the guard.
            // Across a semicolon, never attribute an unbraced if to a later statement.
            boolean crossedStatement = false;
            while (close >= 0 && i - close < 96 && !word(close).equals("{")) {
                String token = word(close);
                if (token.equals("}") || token.equals("else") || token.equals("case") ||
                    token.equals("default") || token.equals("return") || token.equals("discard")) return;
                if (token.equals(";")) crossedStatement = true;
                if (token.equals(")") && f.match[close] > 0) {
                    int open = f.match[close];
                    if (word(open - 1).equals("if")) {
                        if (crossedStatement) return;
                        break;
                    }
                    close = open;
                }
                close--;
            }
        }
        if (!early && word(close).equals("{")) close--;
        if (!word(close).equals(")")) return;
        int open = f.match[close];
        if (open < 1 || !word(open - 1).equals("if") || !plain(open - 1, i)) return;
        if (barrier) {
            boolean reversed = word(open + 1).equalsIgnoreCase("0u");
            int lane = open + (reversed ? 3 : 1), zero = open + (reversed ? 1 : 3);
            if (close != open + 4 || !word(lane).equals("gl_LocalInvocationIndex") ||
                !word(open + 2).equals("==") || !word(zero).equalsIgnoreCase("0u") ||
                !START.contains(word(open - 2)) || !w.resolve(file, start(lane)).isEmpty() || !multipleInvocations())
                return;
            related(DIVERGENT_BARRIER, i, i + 2,
                early ? "Lane zero returns before this workgroup barrier"
                      : "Only lane zero reaches this workgroup barrier",
                open + 1, close - 1);
        } else {
            for (int j = open + 1; j < close; j++)
                if (word(j).equals("gl_FragCoord") && w.resolve(file, start(j)).isEmpty()) {
                    related(DERIVATIVE_IN_BRANCH, i, i,
                        "Derivative inside a fragment-dependent branch may be undefined", open + 1, close - 1);
                    break;
                }
        }
    }
}
