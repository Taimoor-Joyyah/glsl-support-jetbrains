package com.glslsupport.lang;

import static com.glslsupport.lang.Syntax.Kind.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

public final class Editing {
    private static final Set<String> ASSIGNMENTS =
        Set.of("=", "+=", "-=", "*=", "/=", "%=", "<<=", ">>=", "&=", "^=", "|=");
    private static final Set<String> EXITS = Set.of("return", "break", "continue", "discard",
        "terminateInvocation", "terminateRayEXT", "ignoreIntersectionEXT");
    private Editing() {}
    public record Change(String file, int start, int end, String text) {}
    public enum Rule {
        UNUSED_LOCAL("GlslUnusedLocal"), SHADOWING("GlslShadowing"), DUPLICATE_MACRO("GlslDuplicateMacro"),
        UNREACHABLE_CODE("GlslUnreachableCode"), MISSING_VERSION("GlslMissingVersion"),
        CLAMP_BOUNDS("GlslClampBounds"), SMOOTHSTEP_EDGES("GlslSmoothstepEdges"),
        INTEGER_DIVISION("GlslIntegerDivision"), MATH_DOMAIN("GlslMathDomain"), POW_DOMAIN("GlslPowDomain"),
        EMPTY_CONTROL_BODY("GlslEmptyControlBody"),
        UNUSED_PARAMETER("GlslUnusedParameter"),
        CONDITIONAL_MACRO("GlslConditionalMacro"),
        ASSIGNMENT_IN_CONDITION("GlslAssignmentInCondition"),
        ZERO_DIVISOR("GlslZeroDivisor"),
        ZERO_NORMALIZE("GlslZeroNormalize"),
        SINGULAR_INVERSE("GlslSingularInverse"),
        SHIFT_COUNT("GlslShiftCount"),
        BITFIELD_RANGE("GlslBitfieldRange"),
        UNSIGNED_ZERO_COMPARISON("GlslUnsignedZeroComparison"),
        DISCARDED_RESULT("GlslDiscardedResult"),
        SELF_ASSIGNMENT("GlslSelfAssignment"),
        OVERLAPPING_OUTPUTS("GlslOverlappingOutputs"),
        TEXEL_FETCH_BOUNDS("GlslTexelFetchBounds"),
        DIVERGENT_BARRIER("GlslDivergentBarrier"),
        DERIVATIVE_IN_BRANCH("GlslDerivativeInBranch");

        private final String id;
        Rule(String id) { this.id = id; }
        public String id() { return id; }
    }
    /** Source sites use half-open UTF-16 offsets in the workspace snapshot. */
    public record Site(String file, int start, int end) {
        static Site name(String file, Syntax.Symbol symbol) {
            return new Site(file, symbol.at(), symbol.at() + symbol.name().length());
        }
    }
    public record Finding(Rule rule, int start, int end, String message, List<Site> related) {
        public Finding {
            related = List.copyOf(related);
        }
        Finding(Rule rule, int start, int end, String message) {
            this(rule, start, end, message, List.of());
        }
    }
    public static String guard(String path) {
        String normalized = Workspace.path(path);
        var hash = new CRC32();
        hash.update(normalized.getBytes(StandardCharsets.UTF_8));
        String name = normalized.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "_").replaceAll("^_+|_+$", "");
        return "GLSLH_" + (name.isEmpty() ? "HEADER" : name) + "_"
            + Long.toHexString(hash.getValue()).toUpperCase(Locale.ROOT);
    }
    public static String header(String path) {
        String g = guard(path);
        return "#ifndef " + g + "\n#define " + g + "\n\n#endif // " + g + "\n";
    }
    public static boolean identifier(String name) {
        return name != null && name.matches("[A-Za-z_][A-Za-z0-9_]*") && !name.startsWith("gl_")
            && !name.contains("__") && !Catalog.has(name, "keywords") && !Catalog.has(name, "types");
    }
    private static void requireBinding(Workspace w, String file, int at) {
        if (!w.certain(file, at) || !w.active(file, at))
            throw new IllegalArgumentException("Uncertain or inactive reference in " + file + " at offset " + at);
    }
    public static List<Change> rename(Workspace w, Workspace.Location target, String name) {
        if (!identifier(name))
            throw new IllegalArgumentException("Choose an available GLSL identifier");
        requireBinding(w, target.file(), target.symbol().at());
        if (target.symbol().kind() == MACRO || w.mayExpand(target.symbol().name()) || w.mayExpand(name))
            throw new IllegalArgumentException("Macro expansion requires a manual rename");
        var refs = w.usages(target);
        if (refs.isEmpty())
            throw new IllegalArgumentException("No writable declaration");
        var result = new ArrayList<Change>();
        for (var ref : refs) {
            requireBinding(w, ref.file(), ref.start());
            for (var hit : w.resolve(ref.file(), ref.start()))
                if (!w.equivalent(target, hit))
                    throw new IllegalArgumentException("Ambiguous reference");
            for (String file : w.visible(ref.file()))
                for (var s : w.files.get(file).symbols) {
                    if (!s.name().equals(name) || !w.active(file, s.at()))
                        continue;
                    if (target.symbol().kind() == FIELD && s.kind() == FIELD
                        && !s.owner().equals(target.symbol().owner()))
                        continue;
                    if (s.local()
                        && (!file.equals(ref.file()) || ref.start() < s.scopeStart()
                            || ref.start() >= s.scopeEnd()))
                        continue;
                    throw new IllegalArgumentException("The new name conflicts with " + s.display());
                }
            result.add(new Change(ref.file(), ref.start(), ref.end(), name));
        }
        return List.copyOf(result);
    }
    public static List<Change> inline(Workspace w, Workspace.Location target) {
        var s = target.symbol();
        var f = w.files.get(target.file());
        if (s.kind() != LOCAL)
            throw new IllegalArgumentException("Select a local variable");
        requireBinding(w, target.file(), s.at());
        if (w.mayExpand(s.name()))
            throw new IllegalArgumentException("A macro may generate or reference this local");
        int at = f.indexAt(s.at());
        if (!f.word(at + 1).equals("="))
            throw new IllegalArgumentException("A single initializer is required");
        if (!Catalog.has(s.type(), "types")
            || f.symbols.stream().anyMatch(
                other -> !other.equals(s) && other.start() == s.start() && other.end() == s.end()))
            throw new IllegalArgumentException("Select a single built-in typed declaration");
        int end = f.indexAt(s.end() - 1);
        if (!f.word(end).equals(";") || end <= at + 2)
            throw new IllegalArgumentException("Complete the declaration");
        var expression = new ShaderExpression(w, target.file());
        var inputs = new HashSet<String>();
        int first = f.indexAt(s.start());
        if (!Set.of("{", ";", "}").contains(f.word(first - 1))
            && (first == 0 || f.code.get(first - 1).kind() != Lexer.Kind.DIRECTIVE))
            throw new IllegalArgumentException("Select a complete standalone declaration");
        for (int i = at + 2; i < end; i++) {
            String token = f.word(i);
            if (f.code.get(i).kind() == Lexer.Kind.DIRECTIVE || !w.active(target.file(), f.code.get(i).start())
                || Set.of("(", ")", "[", "]").contains(token) && (f.match[i] <= at + 1 || f.match[i] >= end))
                throw new IllegalArgumentException("Complete the initializer first");
            if (f.ident(i) && !Set.of("true", "false").contains(token)) {
                if (w.mayExpand(token))
                    throw new IllegalArgumentException("A macro may change the initializer");
                if (f.word(i + 1).equals("(")) {
                    if (!expression.pureCall(i))
                        throw new IllegalArgumentException("The initializer contains a call with unknown effects");
                } else if (!f.word(i - 1).equals(".")) {
                    var hits = w.resolve(target.file(), f.code.get(i).start());
                    if (hits.size() != 1 || hits.getFirst().equals(target))
                        throw new IllegalArgumentException("Cannot prove a stable value for " + token);
                    var hit = hits.getFirst();
                    var input = hit.symbol();
                    if (!input.local()) {
                        var decl = w.files.get(hit.file());
                        var prefix = decl.source.substring(input.start(), input.at());
                        if (input.kind() != GLOBAL || !prefix.matches("(?s).*\\b(const|uniform|in|attribute)\\b.*"))
                            throw new IllegalArgumentException("The initializer reads mutable state");
                    }
                    inputs.add(token);
                }
            }
            if ((ASSIGNMENTS.contains(token) || Set.of("++", "--", ",").contains(token))
                && !(token.equals(",")
                    && f.source.substring(f.code.get(at + 2).start(), f.code.get(i).start()).contains("(")))
                throw new IllegalArgumentException("The initializer must be a single read-only expression");
        }
        if (expression.type(at + 2, end - 1).isEmpty())
            throw new IllegalArgumentException("Select a complete initializer of known type");
        // Moving a read past a mutation, a possible out argument or a shadowing
        // declaration can change its value. Include loop back-edges in the check.
        for (int i = end + 1; !inputs.isEmpty() && i < f.code.size() && f.code.get(i).start() < s.scopeEnd(); i++) {
            if (!inputs.contains(f.word(i)) || f.word(i - 1).equals(".")
                || !w.active(target.file(), f.code.get(i).start())) continue;
            if (f.declaration(f.code.get(i).start()) != null || writableUse(f, i) || expression.writableArgument(i))
                throw new IllegalArgumentException("The input " + f.word(i) + " may change or be hidden");
        }
        String expr = f.source.substring(f.code.get(at + 2).start(), f.code.get(end - 1).end());
        var result = new ArrayList<Change>();
        for (var u : w.usages(target)) {
            if (u.start() == s.at())
                continue;
            requireBinding(w, u.file(), u.start());
            if (!u.file().equals(target.file()) || w.resolve(u.file(), u.start()).size() != 1)
                throw new IllegalArgumentException("Ambiguous reference to the local variable");
            int i = f.indexAt(u.start());
            if (writableUse(f, i))
                throw new IllegalArgumentException("The variable is modified or used as a writable value");
            if (expression.writableArgument(i))
                throw new IllegalArgumentException("An argument may be passed as out or inout");
            result.add(new Change(target.file(), u.start(), u.end(), s.type() + "(" + expr + ")"));
        }
        result.add(new Change(target.file(), s.start(), s.end(), ""));
        return result;
    }
    private static boolean writableUse(Syntax f, int i) {
        int left = i - 1, right = i + 1;
        while (true) {
            if (f.word(right).equals(".") && f.ident(right + 1)) right += 2;
            else if (f.word(right).equals("[") && f.match[right] > right) right = f.match[right] + 1;
            else if (left >= 0 && f.word(left).equals("(") && f.match[left] == right && !f.ident(left - 1)) {
                left--;
                right++;
            } else break;
        }
        return ASSIGNMENTS.contains(f.word(right)) || Set.of("++", "--", ".", "[").contains(f.word(right))
            || Set.of("++", "--").contains(f.word(left));
    }
    public static List<Change> extract(Workspace w, String file, int start, int end, String name) {
        var f = w.files.get(file);
        if (f == null || start < 0 || start >= end || end > f.source.length())
            throw new IllegalArgumentException("Select an expression or complete statements");
        String selection = f.source.substring(start, end);
        if (selection.isBlank()) throw new IllegalArgumentException("Select an expression or complete statements");
        if (!selection.equals(selection.strip()))
            return extract(w, file, start + selection.length() - selection.stripLeading().length(),
                start + selection.stripTrailing().length(), name);
        requireBinding(w, file, start);
        if (!identifier(name) || w.mayExpand(name) || Catalog.has(name, "functions")
            || w.visible(file).stream().anyMatch(path -> w.files.get(path).named(name).stream()
                    .anyMatch(decl -> w.active(path, decl.at()))))
            throw new IllegalArgumentException("Choose a fresh function name");
        var fn = f.symbols.stream()
                     .filter(s -> s.kind() == FUNCTION && s.start() < start && s.end() > end && w.active(file, s.at()))
                     .findFirst()
                     .orElseThrow(() -> new IllegalArgumentException("Select code inside a function"));
        boolean statements = selection.endsWith(";");
        var internal = new LinkedHashSet<Syntax.Symbol>();
        var vars = new LinkedHashMap<String, Syntax.Symbol>();
        var writes = new HashSet<String>();
        int first = f.indexAt(start), last = f.indexAt(end - 1);
        if (first >= f.code.size() || last >= f.code.size() || f.code.get(first).start() != start
            || f.code.get(last).end() != end || f.word(first - 1).equals("."))
            throw new IllegalArgumentException("Select complete tokens");
        int signature = f.indexAt(fn.at()) + 1;
        if (f.match[signature] < 0 || first <= f.match[signature] + 1
            || !f.word(f.match[signature] + 1).equals("{"))
            throw new IllegalArgumentException("Select code in a function body");
        // For a whole return or local declaration leave the binding/control flow
        // where it is, and replace only the returned value or initializer.
        if (f.word(last).equals(";")) {
            int rhs = -1;
            if (f.word(first).equals("return")) rhs = first + 1;
            for (var local : f.symbols)
                if (local.kind() == LOCAL && local.start() == start && local.end() == end
                    && f.word(f.indexAt(local.at()) + 1).equals("=")) {
                    if (rhs >= 0) throw new IllegalArgumentException("Select a single initializer");
                    rhs = f.indexAt(local.at()) + 2;
                }
            if (rhs >= 0 && rhs < last)
                return extract(w, file, f.code.get(rhs).start(), f.code.get(last - 1).end(), name);
        }
        if (!statements && f.word(first - 1).equals("(") && f.ident(first - 2)
            && f.match[first - 1] <= last)
            throw new IllegalArgumentException("Select the complete function call");
        if (!statements && f.word(first).equals("(") && f.ident(first - 1)
            && !Set.of("return", "if", "switch", "while").contains(f.word(first - 1)))
            throw new IllegalArgumentException("Select the complete function call");
        if (!statements && f.word(last + 1).equals("("))
            throw new IllegalArgumentException("Select the complete function call");
        var expression = new ShaderExpression(w, file);
        for (int i = first; i <= last; i++) {
            String t = f.word(i);
            requireBinding(w, file, f.code.get(i).start());
            if (Set.of("(", ")", "[", "]").contains(t) && (f.match[i] < first || f.match[i] > last))
                throw new IllegalArgumentException("Select complete expressions");
            if (ASSIGNMENTS.contains(t) && !f.ident(i - 1))
                throw new IllegalArgumentException("An indirect write needs an explicit parameter");
            if (Set.of("return", "break", "continue", "discard", "if", "else", "for", "while", "do", "switch", "{",
                       "}", "++", "--", "case", "default", "terminateInvocation", "terminateRayEXT", "ignoreIntersectionEXT")
                    .contains(t)
                || f.code.get(i).kind() == Lexer.Kind.DIRECTIVE)
                throw new IllegalArgumentException("The selection changes control flow or evaluation");
            if (f.ident(i) && f.word(i + 1).equals("(")) {
                if (!expression.pureCall(i) || w.mayExpand(t))
                    throw new IllegalArgumentException("A call may write through an argument");
                continue;
            }
            if (!f.ident(i))
                continue;
            if (w.mayExpand(t))
                throw new IllegalArgumentException("A macro may change the meaning of " + t);
            var hits = w.resolve(file, f.code.get(i).start());
            if (hits.isEmpty()) {
                if (!Catalog.has(t, "types") && !Catalog.has(t, "variables") && !Set.of("true", "false").contains(t)
                    && !(f.word(i - 1).equals(".") && Workspace.validSwizzle(w.typeAt(file, i - 2, 0), t)))
                    throw new IllegalArgumentException("Unresolved reference to " + t);
                continue;
            }
            if (hits.size() > 1)
                throw new IllegalArgumentException("Ambiguous reference to " + t);
            var s = hits.get(0).symbol();
            if (!s.local())
                continue;
            if (s.at() >= start && s.at() < end) {
                if (!statements || s.start() < start || s.end() > end || !Catalog.has(s.type(), "types"))
                    throw new IllegalArgumentException("Select the complete local declaration");
                internal.add(s);
                continue;
            }
            int decl = f.indexAt(s.at());
            if (f.word(decl + 1).equals("[") || f.word(decl - 1).equals("]"))
                throw new IllegalArgumentException("Array parameters require an explicit signature");
            if (f.named(s.type()).stream().anyMatch(type -> type.kind() == TYPE && type.at() > fn.start()
                    && type.at() < fn.end() && w.active(file, type.at())))
                throw new IllegalArgumentException("The local type is not visible to the extracted function");
            var previous = vars.putIfAbsent(s.name(), s);
            if (previous != null && !previous.equals(s))
                throw new IllegalArgumentException("The selection uses different declarations of " + t);
            int j = i + 1;
            while (f.word(j).equals(".") && f.ident(j + 1)) j += 2;
            if (f.word(j).equals("["))
                throw new IllegalArgumentException("Array parameters require an explicit signature");
            if (ASSIGNMENTS.contains(f.word(j)))
                writes.add(s.name());
        }
        Syntax.Symbol output = null;
        for (var local : internal) {
            if (vars.containsKey(local.name()))
                throw new IllegalArgumentException("A parameter would hide a selected local");
            var target = new Workspace.Location(file, local);
            if (w.usages(target).stream().noneMatch(use -> use.start() >= end)) continue;
            if (output != null || !f.word(f.indexAt(local.at()) + 1).equals("=")
                || !f.word(f.indexAt(local.start())).equals(local.type()))
                throw new IllegalArgumentException("Select at most one initialized local needed after the selection");
            output = local;
        }
        if (!statements) {
            if (writableUse(f, last) || Set.of("++", "--").contains(f.word(first - 1)))
                throw new IllegalArgumentException("The selection may be a writable value");
            if (expression.writableArgument(first))
                throw new IllegalArgumentException("An argument may be passed as out or inout");
        }
        String type = output != null ? output.type() : statements ? "void" : expression.type(first, last);
        if (!statements && (type.isEmpty() || !writes.isEmpty()))
            throw new IllegalArgumentException("Select an expression of known type or complete statements");
        if (statements && (first == 0 || !Set.of("{", "}", ";").contains(f.word(first - 1))))
            throw new IllegalArgumentException("Select a whole statement");
        var params = vars.values()
                         .stream()
                         .map(s -> (writes.contains(s.name()) ? "inout " : "in ") + s.type() + " " + s.name())
                         .toList();
        String body = statements ? selection : "return " + selection + ";";
        if (output != null) body += "\n    return " + output.name() + ";";
        String definition = type + " " + name + "(" + String.join(", ", params) + ") {\n    " + body + "\n}\n\n";
        String call = name + "(" + String.join(", ", vars.keySet()) + ")" + (statements ? ";" : "");
        if (output != null) call = type + " " + output.name() + " = " + call;
        return List.of(new Change(file, start, end, call), new Change(file, fn.start(), fn.start(), definition));
    }
    /** Compute a fresh result. IDE tools share Workspace.inspections instead. */
    public static List<Finding> inspect(Workspace w, String file) {
        return inspect(w, file, () -> {});
    }
    static List<Finding> inspect(Workspace w, String file, Runnable checkCancelled) {
        var f = w.files.get(file);
        if (f.code.isEmpty()) return List.of();
        var found = new ArrayList<Finding>();
        if (missingVersion(w, file, f)) {
            var first = f.code.getFirst();
            found.add(new Finding(Rule.MISSING_VERSION, first.start(), first.end(), "Missing #version directive"));
        }
        var used = new BitSet();
        var active = w.inspectionSites(file);
        var math = new NumericInspections(w, file, found);
        var checks = new ShaderInspections(w, file, found, active, math);
        found.addAll(w.conditionFindings(file));
        boolean controlFlow = false;
        for (int i = 0; i < f.code.size(); i++) {
            if ((i & 255) == 0) checkCancelled.run();
            var t = f.code.get(i);
            checks.visit(i);
            if (t.kind() == Lexer.Kind.WORD) {
                if (!controlFlow)
                    controlFlow = t.text().equals("if") || t.text().equals("while") || EXITS.contains(t.text());
                if (f.word(i + 1).equals("(")) math.call(i);
                markLocalUse(w, file, f, i, used);
            } else if (t.text().equals("/") && f.word(i - 2).equals("=")) math.integerDivision(i - 2);
        }
        int count = 0;
        for (var s : f.symbols) {
            if ((count++ & 255) == 0) checkCancelled.run();
            if (s.kind() != LOCAL && s.kind() != MACRO && s.kind() != PARAMETER) continue;
            if (!active.test(s.at())) continue;
            int end = s.at() + s.name().length();
            if (s.kind() == MACRO) {
                var prior = w.previousDefinition(file, s.start());
                if (prior != null)
                    found.add(new Finding(Rule.DUPLICATE_MACRO, s.at(), end,
                        "Duplicate macro definition '" + s.name() + "'", List.of(Site.name(prior.file(), prior.symbol()))));
                continue;
            }
            if (s.kind() == PARAMETER) {
                if (!used.get(s.at()) && !w.mayExpand(s.name()) && !mayReadInInclude(w, file, f, s)) checks.parameter(s);
                continue;
            }
            // During typing an unfinished scope or statement can still acquire uses.
            int scope = f.indexAt(s.scopeStart());
            if (!f.word(f.indexAt(s.end()) - 1).equals(";") ||
                f.word(scope).equals("{") && f.match[scope] < 0) continue;
            if (!used.get(s.at()) && !w.mayExpand(s.name()) && !mayReadInInclude(w, file, f, s))
                found.add(new Finding(Rule.UNUSED_LOCAL, s.at(), end, "Unused local '" + s.name() + "'"));
            var hidden = hiddenDeclaration(w, file, f, s);
            if (hidden != null)
                found.add(new Finding(Rule.SHADOWING, s.at(), end, "Declaration shadows '" + s.name() + "'",
                    List.of(Site.name(hidden.file(), hidden.symbol()))));
        }
        if (controlFlow)
            for (var span : deadCode(f, at -> w.active(file, at), checkCancelled)) {
                var cause = f.code.get(span.cause());
                if (w.certain(file, cause.start()) && w.certain(file, span.start()) && w.certain(file, span.end() - 1))
                    found.add(new Finding(Rule.UNREACHABLE_CODE, span.start(), span.end(), "Unreachable code",
                        List.of(new Site(file, cause.start(), cause.end()))));
            }
        checkCancelled.run();
        return List.copyOf(found);
    }

    private static boolean missingVersion(Workspace w, String file, Syntax f) {
        if (f.hasVersion() || !w.needsSourceVersion(file)) return false;
        var first = f.code.getFirst();
        if (first.kind() == Lexer.Kind.DIRECTIVE && "version".startsWith(first.text().substring(1).strip())) return false;
        if (ShaderConfig.Stage.fromPath(file).isPresent()) return true;
        return file.toLowerCase(Locale.ROOT).endsWith(".glsl") && f.named("main").stream().anyMatch(s ->
            s.kind() == FUNCTION && w.active(file, s.at()) && f.word(f.indexAt(s.end()) - 1).equals("}"));
    }

    private static void markLocalUse(Workspace w, String file, Syntax f, int i, BitSet used) {
        var t = f.code.get(i);
        var named = f.named(t.text());
        if (named.isEmpty() || f.word(i - 1).equals(".")) return;
        // A single local wins inside its lexical scope. Shadowed names need full binding resolution.
        if (named.size() == 1) {
            var local = named.getFirst();
            if (local.local() && local.at() < t.start() && t.start() < local.scopeEnd()
                && w.active(file, t.start())) used.set(local.at());
        } else if (f.declaration(t.start()) == null) {
            for (var hit : w.resolve(file, t.start()))
                if (hit.file().equals(file) && hit.symbol().local()) used.set(hit.symbol().at());
        }
    }

    private static boolean mayReadInInclude(Workspace w, String file, Syntax f, Syntax.Symbol s) {
        for (var inc : f.includes)
            if (inc.start() > s.at() && inc.start() < s.scopeEnd() && w.active(file, inc.start())) return true;
        return false;
    }

    private static Workspace.Location hiddenDeclaration(Workspace w, String file, Syntax f, Syntax.Symbol s) {
        var candidates = f.named(s.name());
        Syntax.Symbol hidden = null;
        for (var other : candidates) {
            if (other.at() >= s.at()) break;
            boolean exposed = other.kind() == FIELD && Workspace.exposedField(f, other);
            if (!exposed && !(other.local() || other.kind() == GLOBAL)) continue;
            if (!exposed && (other.scopeStart() >= s.scopeStart() || other.scopeEnd() <= s.at())) continue;
            if (!w.active(file, other.at()) || !w.certain(file, other.at())) continue;
            if (hidden == null || other.local() && (!hidden.local() || other.scopeStart() > hidden.scopeStart()))
                hidden = other;
        }
        return hidden != null ? new Workspace.Location(file, hidden) : w.earlierHeaderGlobal(file, s);
    }

    public static List<Syntax.Span> unreachable(Syntax f) {
        var conditions = new Conditions(f, Map.of());
        return unreachable(f, conditions::active);
    }
    public static List<Syntax.Span> unreachable(Syntax f, java.util.function.IntPredicate active) {
        return deadCode(f, active, () -> {}).stream()
            .map(s -> new Syntax.Span(s.start(), s.end(), "unreachable")).toList();
    }
    private record DeadCode(int start, int end, int cause) {}
    private static List<DeadCode> deadCode(Syntax f, java.util.function.IntPredicate active, Runnable checkCancelled) {
        var ranges = new ArrayList<DeadCode>();
        var code = new ArrayList<Integer>();
        var position = new int[f.code.size()];
        Arrays.fill(position, -1);
        for (int i = 0; i < f.code.size(); i++) {
            if ((i & 255) == 0) checkCancelled.run();
            var t = f.code.get(i);
            if (t.kind() == Lexer.Kind.DIRECTIVE || !active.test(t.start()))
                continue;
            position[i] = code.size();
            code.add(i);
        }
        for (int i = 1; i < code.size(); i++) {
            if ((i & 255) == 0) checkCancelled.run();
            int token = code.get(i);
            String word = f.word(token);
            if ((word.equals("if") || word.equals("while")) && i + 4 < code.size()
                && f.word(code.get(i + 1)).equals("(") && f.word(code.get(i + 3)).equals(")")
                && f.word(code.get(i + 4)).equals("{")) {
                int open = code.get(i + 4), close = f.match[open];
                if (close > open && position[close] >= 0) {
                    if (f.word(code.get(i + 2)).equals("false") && position[close] > i + 5)
                        ranges.add(new DeadCode(f.code.get(code.get(i + 5)).start(),
                            f.code.get(code.get(position[close] - 1)).end(), code.get(i + 2)));
                    int after = position[close] + 1;
                    if (word.equals("if") && f.word(code.get(i + 2)).equals("true") && after + 1 < code.size()
                        && f.word(code.get(after)).equals("else") && f.word(code.get(after + 1)).equals("{")) {
                        int other = code.get(after + 1), end = f.match[other];
                        if (end > other && position[end] > after + 2)
                            ranges.add(new DeadCode(f.code.get(code.get(after + 2)).start(),
                                f.code.get(code.get(position[end] - 1)).end(), code.get(i + 2)));
                    }
                }
            }
            if (!EXITS.contains(word)
                || !Set.of("{", "}", ";", ":").contains(f.word(code.get(i - 1))))
                continue;
            int end = i + 1;
            while (end < code.size() && !Set.of(";", "{", "}").contains(f.word(code.get(end)))) end++;
            if (end >= code.size() || !f.word(code.get(end)).equals(";"))
                continue;
            int first = end + 1, j = first;
            while (j < code.size() && !Set.of("}", "case", "default").contains(f.word(code.get(j)))) {
                int at = code.get(j), close = f.match[at];
                if (f.word(at).equals("{") && close > at && position[close] > j)
                    j = position[close];
                j++;
            }
            if (j > first) {
                ranges.add(new DeadCode(
                    f.code.get(code.get(first)).start(), f.code.get(code.get(j - 1)).end(), token));
                i = j - 1;
            }
        }
        ranges.sort(Comparator.comparingInt(DeadCode::start));
        var merged = new ArrayList<DeadCode>();
        for (var range : ranges) {
            if (range.end() <= range.start())
                continue;
            if (!merged.isEmpty() && range.start() <= merged.getLast().end()) {
                var prior = merged.removeLast();
                merged.add(new DeadCode(prior.start(), Math.max(prior.end(), range.end()), prior.cause()));
            } else
                merged.add(range);
        }
        return merged;
    }
}
