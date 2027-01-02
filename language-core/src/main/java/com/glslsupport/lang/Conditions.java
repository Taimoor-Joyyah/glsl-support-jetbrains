package com.glslsupport.lang;

import java.util.*;
import java.util.regex.*;

public final class Conditions {
    private record Branch(boolean parent, boolean taken) {}
    record Macro(List<String> parameters, String body) {
        static Macro definition(String tail) {
            if (!tail.startsWith("(")) return new Macro(null, tail.strip());
            int end = tail.indexOf(')');
            if (end < 0) return new Macro(null, "");
            String params = tail.substring(1, end).strip();
            return new Macro(params.isEmpty() ? List.of() : List.of(params.split("\\s*,\\s*")),
                tail.substring(end + 1).strip());
        }
    }
    // Keep one change per directive, shared across the nested include stack. A hover
    // must see the definitions at the cursor, even after the file redefines a name.
    private record Definition(String name, Macro macro, String path, int at, Definition previous) {}
    /** One preprocessor state follows translation order through nested includes. */
    static final class State {
        final Map<String, Macro> values = new HashMap<>();
        final Map<String, Workspace.Location> definitions = new HashMap<>();
        final Map<String, String> initial;
        Definition latest;
        boolean certain = true;
        private boolean google = true, arb;
        boolean includeExtension() {
            return google || arb;
        }
        void extension(String name, boolean enabled) {
            if (name.equals("GL_GOOGLE_include_directive") || name.equals("all")) google = enabled;
            if (name.equals("GL_ARB_shading_language_include") || name.equals("all")) arb = enabled;
        }
        State(Map<String, String> initial, String source) {
            if (!initial.containsKey("__VERSION__")) {
                var defaults = new LinkedHashMap<>(initial);
                CompilerMacros.add(defaults, source, 0, "", null);
                initial = defaults;
            }
            this.initial = initial;
            initial.forEach((k,v) -> values.put(k, new Macro(null, v)));
        }
    }
    private static final Pattern DIRECTIVE = Pattern.compile("#\\s*(\\w+)\\s*(.*)", Pattern.DOTALL);
    private static final Pattern NOT_DEFINED =
        Pattern.compile("!\\s*defined\\s*(?:\\(\\s*([A-Za-z_]\\w*)\\s*\\)|\\s+([A-Za-z_]\\w*))");
    // A second inclusion of a fully guarded file contributes no tokens. An #else,
    // trailing code, or conditional subset must still be checked as a separate expansion.
    static boolean guarded(Syntax file, State state) {
        if (file.code.size() < 3) return false;
        var open = DIRECTIVE.matcher(file.word(0));
        if (!open.matches()) return false;
        String name = open.group(2).split("//", 2)[0].strip();
        if (open.group(1).equals("if")) {
            var test = NOT_DEFINED.matcher(name);
            if (!test.matches()) return false;
            name = test.group(1) == null ? test.group(2) : test.group(1);
        } else if (!open.group(1).equals("ifndef")) return false;
        if (!state.values.containsKey(name)) return false;
        var define = DIRECTIVE.matcher(file.word(1));
        if (!define.matches() || !define.group(1).equals("define")
            || !define.group(2).split("\\s", 2)[0].equals(name)) return false;
        int depth = 1;
        for (int i = 2; i < file.code.size(); i++) {
            if (file.code.get(i).kind() != Lexer.Kind.DIRECTIVE) continue;
            var directive = DIRECTIVE.matcher(file.word(i));
            if (!directive.matches()) continue;
            switch (directive.group(1)) {
                case "if", "ifdef", "ifndef" -> depth++;
                case "else", "elif" -> { if (depth == 1) return false; }
                case "endif" -> { if (--depth == 0) return i == file.code.size() - 1; }
            }
        }
        return false;
    }
    private static final Pattern EXTENSION =
        Pattern.compile("(GL_GOOGLE_include_directive|GL_ARB_shading_language_include|all)\\s*:\\s*(require|enable|warn|disable)");
    private final List<int[]> inactive = new ArrayList<>();
    final List<Editing.Finding> conditionFindings = new ArrayList<>();
    private static final Pattern SWITCH = Pattern.compile(
        "#\\s*(?:if|elif)\\s+!?\\s*([A-Za-z_]\\w{2,63})(?:\\s*(?:==|!=|>=?|<=?)\\s*[0-9]+)?\\s*");
    // Called only for a branch that actually evaluates the condition.
    private boolean condition(Lexer.Token token, String expression, State state) {
        boolean result = evaluate(expression, state);
        if (!state.certain || token.text().length() > 256) return result;
        var match = SWITCH.matcher(token.text());
        if (!match.matches()) return result;
        String name = match.group(1), alternative = null;
        if (reserved(name) || state.values.containsKey(name)) return result;
        for (var defined : state.values.keySet()) {
            if (reserved(defined) || !oneEdit(name, defined)) continue;
            if (alternative != null) return result;
            alternative = defined;
        }
        if (alternative != null) {
            var prior = state.definitions.get(alternative);
            conditionFindings.add(new Editing.Finding(Editing.Rule.CONDITIONAL_MACRO,
                token.start() + match.start(1), token.start() + match.end(1),
                "Unknown condition macro '" + name + "'. Did you mean '" + alternative + "'?",
                prior == null ? List.of() : List.of(Editing.Site.name(prior.file(), prior.symbol()))));
        }
        return result;
    }
    private static boolean reserved(String name) {
        return name.startsWith("GL_") || name.startsWith("gl_") || name.contains("__")
            || name.equals("defined") || name.equals("VULKAN");
    }
    private static boolean oneEdit(String a, String b) {
        if (a.length() < b.length()) return oneEdit(b, a);
        if (a.length() - b.length() > 1 || a.equals(b)) return false;
        int i = 0;
        while (i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        if (a.length() > b.length()) return a.regionMatches(i + 1, b, i, b.length() - i);
        return a.regionMatches(i + 1, b, i + 1, b.length() - i - 1)
            || i + 1 < b.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
                && a.regionMatches(i + 2, b, i + 2, b.length() - i - 2);
    }
    // The live definition travels through includes. Keep the predecessor at each
    // redefinition, even when a later #undef removes it from the live map.
    private final Map<Integer, Workspace.Location> redefinitions = new HashMap<>();
    Workspace.Location previousDefinition(int directive) {
        return redefinitions.get(directive);
    }
    private final NavigableMap<Integer, Definition> changes = new TreeMap<>();
    private final Map<String,String> predefined;
    private final NavigableMap<Integer,Boolean> extensionChanges = new TreeMap<>();
    public boolean includeExtension(int pos) {
        var entry = extensionChanges.floorEntry(pos);
        return entry == null || entry.getValue();
    }
    public Conditions(Syntax file, Map<String, String> initial) {
        this(file, "", new State(initial, file.source), i -> {});
    }
    Conditions(Syntax file, String path, State state, java.util.function.Consumer<Syntax.Include> enter) {
        var values = state.values;
        predefined = state.initial;
        changes.put(0, state.latest);
        if (!state.includeExtension()) extensionChanges.put(0, false);
        var branches = new ArrayDeque<Branch>();
        boolean active = true;
        int start = -1;
        int includeIndex = 0;
        for (var t : file.code) {
            if (t.kind() != Lexer.Kind.DIRECTIVE)
                continue;
            var matcher = DIRECTIVE.matcher(t.text());
            if (!matcher.matches())
                continue;
            String directive = matcher.group(1),
                   arg = matcher.group(2).replaceAll("\\\\\\R", "").strip().replaceAll("(?s)/\\*.*?\\*/", " ").split("//", 2)[0].strip();
            String name = arg.isEmpty() ? "" : arg.split("[\\s(]", 2)[0];
            var prior = state.latest;
            switch (directive) {
                case "extension" -> {
                    var extension = EXTENSION.matcher(arg);
                    if (active && extension.matches())
                        state.extension(extension.group(1), !extension.group(2).equals("disable"));
                }
                case "include" -> {
                    int before = includeIndex;
                    while (
                        includeIndex < file.includes.size() && file.includes.get(includeIndex).start() < t.end()) {
                        var include = file.includes.get(includeIndex++);
                        if (active)
                            enter.accept(include);
                    }
                    if (active && includeIndex == before) state.certain = false;
                }
                case "if", "ifdef", "ifndef" -> {
                    boolean cond = active && (directive.equals("if") ? condition(t, arg, state)
                                                          : values.containsKey(name) != directive.equals("ifndef"));
                    branches.push(new Branch(active, cond));
                    active = active && cond;
                }
                case "elif", "else" -> {
                    if (!branches.isEmpty()) {
                        var b = branches.pop();
                        boolean cond = b.parent && !b.taken && (directive.equals("else") || condition(t, arg, state));
                        branches.push(new Branch(b.parent, b.taken || cond));
                        active = b.parent && cond;
                    } else state.certain = false;
                }
                case "endif" -> {
                    if (!branches.isEmpty())
                        active = branches.pop().parent;
                    else state.certain = false;
                }
                case "define" -> {
                    if (active && !name.isEmpty()) {
                        var symbol = file.declaration(t.start() + matcher.start(2));
                        if (symbol != null && symbol.kind() == Syntax.Kind.MACRO && symbol.name().equals(name)) {
                            var old = state.definitions.put(name, new Workspace.Location(path, symbol));
                            if (old != null) redefinitions.put(t.start(), old);
                        } else state.definitions.remove(name);
                        var macro = Macro.definition(arg.substring(name.length()));
                        values.put(name, macro);
                        state.latest = new Definition(name, macro, path, t.start(), prior);
                    }
                }
                case "undef" -> {
                    if (active) {
                        state.definitions.remove(name);
                        values.remove(name);
                        state.latest = new Definition(name, null, path, t.start(), prior);
                    }
                }
            }
            if (prior != state.latest) changes.put(t.end(), state.latest);
            if (includeExtension(t.end()) != state.includeExtension())
                extensionChanges.put(t.end(), state.includeExtension());
            if (active && start >= 0) {
                inactive.add(new int[] {start, t.start()});
                start = -1;
            } else if (!active && start < 0)
                start = t.end();
        }
        if (start >= 0)
            inactive.add(new int[] {start, file.source.length()});
        if (!branches.isEmpty()) state.certain = false;
    }
    public boolean active(int pos) {
        int first = 0, end = inactive.size();
        while (first < end) {
            int mid = (first + end) >>> 1;
            var range = inactive.get(mid);
            if (pos < range[0])
                end = mid;
            else if (pos >= range[1])
                first = mid + 1;
            else
                return false;
        }
        return true;
    }
    public List<int[]> ranges() {
        return List.copyOf(inactive);
    }
    Workspace.MacroInfo macroAt(Syntax file, int offset) {
        int i = file.indexAt(offset);
        if (i >= file.code.size() || offset < file.code.get(i).start()) return null;
        List<Lexer.Token> code = file.code;
        var token = code.get(i);
        boolean declaration = false;
        if (token.kind() == Lexer.Kind.DIRECTIVE) {
            code = Lexer.tokens(token.text().substring(1)).stream().filter(t -> !t.trivia()).toList();
            int pos = offset - token.start() - 1;
            i = 1;
            while (i < code.size() && code.get(i).end() <= pos) i++;
            if (i >= code.size() || code.get(i).start() > pos || code.getFirst().text().equals("include"))
                return null;
            if (code.getFirst().text().equals("define")) {
                declaration = i == 1;
                if (!declaration && code.get(1).end() == code.get(2).start() && code.get(2).text().equals("("))
                    for (int j = 3; j < code.size() && !code.get(j).text().equals(")"); j++)
                        if (code.get(j).text().equals(code.get(i).text())) return null;
            }
        }
        if (code.get(i).kind() != Lexer.Kind.WORD) return null;
        String name = code.get(i).text();
        var head = changes.floorEntry(declaration ? token.end() : offset).getValue();
        var def = head;
        while (def != null && !def.name.equals(name)) def = def.previous;
        var macro = def != null ? def.macro : predefined.containsKey(name) ? new Macro(null, predefined.get(name)) : null;
        if (macro == null) return null;
        String signature = name + (macro.parameters == null ? "" : "(" + String.join(", ", macro.parameters) + ")");
        String definition = ("#define " + signature + " " + macro.body).stripTrailing();
        String expansion = null, value = null;
        try {
            var input = new ArrayList<String>();
            input.add(name);
            if (macro.parameters != null) {
                if (declaration || i + 1 == code.size() || !code.get(i + 1).text().equals("("))
                    return new Workspace.MacroInfo(name, definition, def.path, def.at, null, null);
                int nesting = 0;
                do {
                    if (++i >= code.size() || input.size() > 16384) throw new IllegalArgumentException();
                    String next = code.get(i).text();
                    input.add(next);
                    if (next.equals("(")) nesting++;
                    if (next.equals(")")) nesting--;
                } while (nesting > 0);
            }
            var values = new HashMap<String, Macro>();
            for (var d = head; d != null; d = d.previous)
                if (!values.containsKey(d.name)) values.put(d.name, d.macro);
            predefined.forEach((k,v) -> {
                if (!values.containsKey(k)) values.put(k, new Macro(null, v));
            });
            values.values().removeIf(Objects::isNull);
            var expanded = new Expansion(values).expand(input, Set.of(), 0);
            if (expanded.stream().noneMatch(values::containsKey) && !expanded.contains("##")) {
                expansion = String.join(" ", expanded).replaceAll("\\( +", "(").replaceAll(" +([,)])", "$1");
                // An unknown identifier is zero in #if, but not in shader code.
                if (expanded.size() > 1 && expanded.stream().noneMatch(t -> t.matches("[a-zA-Z_]\\w*|.*[uUlL]$"))) {
                    var expr = new Expr(expanded);
                    int result = expr.conditional();
                    if (expr.at == expanded.size()) value = Integer.toString(result);
                }
            }
        } catch (IllegalArgumentException | IndexOutOfBoundsException | ArithmeticException ignored) {
            // An incomplete call or a non-integral expansion can still show its definition.
        }
        return new Workspace.MacroInfo(name, definition, def == null ? null : def.path, def == null ? -1 : def.at,
            expansion, value);
    }
    private static boolean evaluate(String expr, State state) {
        try {
            var expanded = new Expansion(state.values).expand(tokens(expr), Set.of(), 0);
            // Keep parsing extended syntax while typing, but it is not a glslang #if operator.
            if (expanded.contains("?") || expanded.contains("^^")) state.certain = false;
            var evaluator = new Expr(expanded);
            int value = evaluator.conditional();
            if (evaluator.at != expanded.size()) throw new IllegalArgumentException("Incomplete condition");
            return value != 0;
        } catch (RuntimeException ignored) {
            // Retain a usable editing branch, but never authorize changes using a guessed binding.
            state.certain = false;
            return false;
        }
    }
    private static List<String> tokens(String expression) {
        return Lexer.tokens(expression).stream().filter(t -> !t.trivia()).map(Lexer.Token::text).toList();
    }
    private static final class Expansion {
        final Map<String,Macro> definitions;
        int budget = 16384;
        Expansion(Map<String,Macro> definitions) { this.definitions = definitions; }
        List<String> expand(List<String> input, Set<String> hidden, int depth) {
            if (depth > 64) throw new IllegalArgumentException("Nested macro expansion");
            var out = new ArrayList<String>();
            for (int i = 0; i < input.size(); i++) {
                if (--budget < 0) throw new IllegalArgumentException("Macro expansion limit");
                String name = input.get(i);
                if (name.equals("defined")) {
                    boolean parens = input.get(++i).equals("(");
                    if (parens) i++;
                    String tested = input.get(i);
                    if (!tested.matches("[A-Za-z_]\\w*") || depth != 0)
                        throw new IllegalArgumentException("Invalid defined operand");
                    if (parens && !input.get(++i).equals(")")) throw new IllegalArgumentException();
                    out.add(definitions.containsKey(tested) ? "1" : "0");
                    continue;
                }
                var macro = definitions.get(name);
                if (macro == null || hidden.contains(name) || macro.parameters() != null &&
                    (i + 1 == input.size() || !input.get(i + 1).equals("("))) {
                    out.add(name);
                    continue;
                }
                var body = tokens(macro.body());
                if (macro.parameters() != null) {
                    var args = new ArrayList<List<String>>();
                    int start = i + 2, nesting = 0;
                    i += 2;
                    for (; i < input.size(); i++) {
                        String token = input.get(i);
                        if (nesting == 0 && (token.equals(",") || token.equals(")"))) {
                            if (start < i || !macro.parameters().isEmpty()) args.add(input.subList(start, i));
                            if (token.equals(")")) break;
                            start = i + 1;
                        } else if (token.equals("(")) nesting++;
                        else if (token.equals(")")) nesting--;
                    }
                    if (i == input.size() || args.size() != macro.parameters().size())
                        throw new IllegalArgumentException("Incomplete macro call");
                    var substitution = new ArrayList<String>();
                    for (String token : body) {
                        int parameter = macro.parameters().indexOf(token);
                        if (parameter < 0) substitution.add(token);
                        else substitution.addAll(expand(args.get(parameter), hidden, depth + 1));
                    }
                    body = substitution;
                }
                var next = new HashSet<>(hidden);
                next.add(name);
                out.addAll(expand(body, next, depth + 1));
            }
            return out;
        }
    }
    private static final class Expr {
        final List<String> t;
        int at;
        int nesting;
        static final List<List<String>> ops = List.of(List.of("||"), List.of("^^"), List.of("&&"), List.of("|"),
            List.of("^"), List.of("&"), List.of("==", "!="), List.of("<", ">", "<=", ">="), List.of("<<", ">>"),
            List.of("+", "-"), List.of("*", "/", "%"));
        Expr(List<String> tokens) { t = tokens; }
        int conditional() {
            if (++nesting > 64) throw new IllegalArgumentException("Nested conditional");
            int value = expression(0);
            if (peek().equals("?")) {
                at++;
                int yes = conditional();
                if (!t.get(at++).equals(":")) throw new IllegalArgumentException();
                int no = conditional();
                value = value != 0 ? yes : no;
            }
            nesting--;
            return value;
        }
        String peek() {
            return at < t.size() ? t.get(at) : "";
        }
        // glslang evaluates preprocessing expressions as signed 32-bit integers. Unlike Java,
        // out-of-range shift counts do not wrap and INT_MIN divided by -1 yields zero.
        int expression(int level) {
            if (level == ops.size())
                return atom();
            int v = expression(level + 1);
            while (ops.get(level).contains(peek())) {
                String op = t.get(at++);
                int b = expression(level + 1);
                v = switch (op) {
                    case "||" -> v != 0 || b != 0 ? 1 : 0;
                    case "^^" -> (v != 0) ^ (b != 0) ? 1 : 0;
                    case "&&" -> v != 0 && b != 0 ? 1 : 0;
                    case "|" -> v | b;
                    case "^" -> v ^ b;
                    case "&" -> v & b;
                    case "==" -> v == b ? 1 : 0;
                    case "!=" -> v != b ? 1 : 0;
                    case "<" -> v < b ? 1 : 0;
                    case ">" -> v > b ? 1 : 0;
                    case "<=" -> v <= b ? 1 : 0;
                    case ">=" -> v >= b ? 1 : 0;
                    case "<<" -> b < 0 || b >= 32 ? 0 : v << b;
                    case ">>" -> b < 0 || b >= 32 ? v >> 31 : v >> b;
                    case "+" -> v + b;
                    case "-" -> v - b;
                    case "*" -> v * b;
                    case "/" -> v == Integer.MIN_VALUE && b == -1 ? 0 : v / b;
                    default -> v % b;
                };
            }
            return v;
        }
        int atom() {
            int start = at;
            while (List.of("!", "~", "-", "+").contains(peek())) at++;
            int end = at;
            String s = t.get(at++);
            int value;
            if (s.equals("(")) {
                value = conditional();
                if (!t.get(at++).equals(")")) throw new IllegalArgumentException();
            } else if (Character.isDigit(s.charAt(0))) {
                long integer = Long.decode(s.replaceAll("[uUlL]+$", ""));
                if (integer > 0xffffffffL) throw new IllegalArgumentException("Out of range integer");
                value = (int) integer;
            } else {
                if (!s.matches("[A-Za-z_]\\w*") || s.equals("__FILE__") || s.equals("__LINE__"))
                    throw new IllegalArgumentException("Unsupported preprocessing token");
                value = 0;
            }
            while (end > start)
                value = switch (t.get(--end)) {
                    case "!" -> value == 0 ? 1 : 0;
                    case "~" -> ~value;
                    case "-" -> -value;
                    default -> value;
                };
            return value;
        }
    }
}
