package com.glslsupport.lang;

import java.util.*;

/** Small, conservative expression typer for moving code. A last-token type is
 * insufficient, e.g. vec3 * float returns vec3 and dot(vec3, vec3) returns float. */
final class ShaderExpression {
    private final Workspace graph;
    private final String file;
    private final Syntax syntax;
    private static final Set<String> MATH = Set.of("radians", "degrees", "sin", "cos", "tan", "asin", "acos",
        "atan", "sinh", "cosh", "tanh", "pow", "exp", "log", "exp2", "log2", "sqrt", "inversesqrt", "abs",
        "sign", "floor", "trunc", "round", "roundEven", "ceil", "fract", "mod", "min", "max", "clamp",
        "mix", "step", "smoothstep", "length", "distance", "dot", "cross", "normalize", "faceforward",
        "reflect", "refract", "transpose", "determinant", "inverse", "any", "all", "not");

    ShaderExpression(Workspace graph, String file) {
        this.graph = graph;
        this.file = file;
        syntax = graph.files.get(file);
    }
    boolean pureCall(int name) {
        String word = syntax.word(name);
        return Catalog.has(word, "types") || MATH.contains(word) && Catalog.has(word, "functions")
            && graph.resolve(file, syntax.code.get(name).start()).isEmpty();
    }
    boolean writableArgument(int at) {
        for (int i = at - 1; i >= 0 && !Set.of(";", "{", "}").contains(syntax.word(i)); i--) {
            if (!syntax.word(i).equals("(") || syntax.match[i] < at || !syntax.ident(i - 1)) continue;
            var name = syntax.word(i - 1);
            if (Set.of("if", "while", "for", "switch", "return").contains(name) || pureCall(i - 1)) continue;
            var hits = graph.resolve(file, syntax.code.get(i - 1).start());
            if (hits.isEmpty()) {
                if (!Catalog.has(name, "functions") || Catalog.entries(name).stream()
                    .anyMatch(e -> e.parameters().matches(".*\\b(out|inout)\\b.*"))) return true;
            } else for (var hit : hits) {
                if (hit.symbol().kind() != Syntax.Kind.FUNCTION) return true;
                var model = graph.files.get(hit.file());
                int open = model.indexAt(hit.symbol().at()) + 1;
                if (model.match[open] < 0) return true;
                for (int j = open + 1; j < model.match[open]; j++)
                    if (Set.of("out", "inout").contains(model.word(j))) return true;
            }
        }
        return false;
    }
    String type(int first, int last) {
        return type(first, last, 0);
    }
    private static int rank(String token) {
        return switch (token) {
            case "||" -> 1;
            case "^^" -> 2;
            case "&&" -> 3;
            case "|" -> 4;
            case "^" -> 5;
            case "&" -> 6;
            case "==", "!=" -> 7;
            case "<", ">", "<=", ">=" -> 8;
            case "<<", ">>" -> 9;
            case "+", "-" -> 10;
            case "*", "/", "%" -> 11;
            default -> 0;
        };
    }
    private String type(int first, int last, int depth) {
        if (first > last || depth > 48) return "";
        if (first == last) return graph.typeAt(file, first, 0);
        var f = syntax;
        int split = -1, precedence = 100;
        for (int i = first; i <= last; i++) {
            var token = f.word(i);
            if (token.equals("(") || token.equals("[")) {
                if (f.match[i] <= i || f.match[i] > last) return "";
                i = f.match[i];
                continue;
            }
            int rank = rank(token);
            if (i > first && rank != 0 && rank <= precedence && (f.ident(i - 1) || f.code.get(i - 1).kind() == Lexer.Kind.NUMBER
                || Set.of(")", "]").contains(f.word(i - 1)))) {
                split = i;
                precedence = rank;
            }
        }
        if (split >= 0) {
            // A selection must be a subtree of the original expression. Replacing
            // the last two terms of a - b - c with a call would change the grouping.
            if (depth == 0 && (rank(f.word(first - 1)) >= precedence || rank(f.word(last + 1)) > precedence
                    || Set.of("!", "~").contains(f.word(first - 1)))) return "";
            String left = type(first, split - 1, depth + 1), right = type(split + 1, last, depth + 1);
            if (left.isEmpty() || right.isEmpty()) return "";
            if (precedence <= 3 || precedence == 7 || precedence == 8) return "bool";
            if (left.equals(right)) return left;
            if (left.matches("[diu]?vec[234]") && Workspace.swizzle(left, 1).equals(right)) return left;
            if (right.matches("[diu]?vec[234]") && Workspace.swizzle(right, 1).equals(left)) return right;
            if (f.word(split).equals("*")) {
                if (left.matches("d?mat[234]") && left.replace("mat", "vec").equals(right)) return right;
                if (right.matches("d?mat[234]") && right.replace("mat", "vec").equals(left)) return left;
            }
            return "";
        }
        if (Set.of("+", "-", "~", "!").contains(f.word(first))) return type(first + 1, last, depth + 1);
        if (f.word(first).equals("(") && f.match[first] == last) return type(first + 1, last - 1, depth + 1);
        if (f.word(last - 1).equals(".") && f.ident(last)) return graph.typeAt(file, last, 0);
        if (!f.ident(first) || !f.word(first + 1).equals("(") || f.match[first + 1] != last || !pureCall(first))
            return "";
        if (Catalog.has(f.word(first), "types")) return f.word(first);
        var args = new ArrayList<String>();
        for (int part = first + 2, i = part; i <= last; i++) {
            if (i == last || f.word(i).equals(",")) {
                args.add(type(part, i - 1, depth + 1));
                part = i + 1;
            } else if (f.word(i).equals("(") || f.word(i).equals("[")) i = f.match[i];
        }
        return Catalog.callResult(f.word(first), args);
    }
}
