package com.glslsupport.lang;

import java.util.*;

public final class Formatting {
    private Formatting() {}

    public enum Brace { SAME_LINE, NEXT_LINE, SHIFTED, SHIFTED_TWICE, IF_WRAPPED }
    public enum Space {
        ASSIGNMENT, LOGICAL, EQUALITY, RELATIONAL, BITWISE, ADDITIVE, MULTIPLICATIVE, SHIFT,
        BEFORE_COMMA, AFTER_COMMA, BEFORE_SEMICOLON, AFTER_SEMICOLON,
        BEFORE_QUESTION, AFTER_QUESTION, BEFORE_COLON, AFTER_COLON,
        BEFORE_METHOD, BEFORE_CALL, IN_METHOD, IN_CALL, IN_GROUP, IN_BRACKETS
    }
    public record Indent(int size, int continuation, boolean tabs, int tabSize, boolean alignParameters,
                         boolean alignArguments, boolean indentCases) {}
    public record Blocks(Brace functions, Brace declarations, Brace statements, boolean newElse,
                         boolean newWhile, int blankDeclarations, int blankCode) {}
    public record Style(Indent indent, Blocks blocks, Set<Space> spaces, Set<String> spacedControls) {
        public Style {
            spaces = Set.copyOf(spaces);
            spacedControls = Set.copyOf(spacedControls);
        }
        public Style(int size, boolean tabs, boolean afterComma, boolean aroundAssignment, Set<String> controls) {
            this(new Indent(size, size, tabs, size, false, false, true),
                new Blocks(Brace.SAME_LINE, Brace.SAME_LINE, Brace.SAME_LINE, false, false, 1, 1),
                defaultSpaces(afterComma, aroundAssignment), controls);
        }
        private static Set<Space> defaultSpaces(boolean afterComma, boolean aroundAssignment) {
            var result = EnumSet.range(Space.LOGICAL, Space.SHIFT);
            result.addAll(EnumSet.range(Space.AFTER_SEMICOLON, Space.AFTER_COLON));
            if (afterComma) result.add(Space.AFTER_COMMA);
            if (aroundAssignment) result.add(Space.ASSIGNMENT);
            return result;
        }
        public static Style defaults(int size, boolean tabs) {
            return new Style(size, tabs, true, true, Set.of("if", "for", "while", "switch"));
        }
    }
    public record Edit(int start, int end, String replacement) {
        public String apply(String text) {
            return text.substring(0, start) + replacement + text.substring(end);
        }
    }
    public static Edit format(String source, int from, int to, int size, boolean tabs) {
        return format(source, from, to, Style.defaults(size, tabs));
    }
    public static Edit format(String source, int from, int to, Style style) {
        from = Math.clamp(from, 0, source.length());
        to = Math.clamp(to, from, source.length());
        int start = source.lastIndexOf('\n', from - 1) + 1;
        int end = to;
        if (to <= start || source.charAt(to - 1) != '\n') {
            int newline = source.indexOf('\n', to);
            end = newline < 0 ? source.length() : newline + 1;
        }
        var printer = new Printer(style, source.contains("\r\n") ? "\r\n" : "\n", end - start);
        // Replay the prefix for the exact nesting and alignment at the selection, without editing it.
        int previous = 0;
        for (int at = 0; at < end;) {
            var token = Lexer.next(source, at, source.length());
            at = token.end();
            if (token.kind() == Lexer.Kind.SPACE) continue;
            if (at > end || token.start() < start && at > start)
                return new Edit(start, end, source.substring(start, end));
            boolean emit = at > start;
            int lines = 0;
            for (int i = emit ? Math.max(start, previous) : previous; i < token.start(); i++)
                if (source.charAt(i) == '\n') lines++;
            if (!printer.accept(token, lines, emit))
                return new Edit(start, end, source.substring(start, end));
            previous = at;
        }
        if (end > start && source.charAt(end - 1) == '\n' &&
            (printer.out.isEmpty() || printer.out.charAt(printer.out.length() - 1) != '\n'))
            printer.out.append(printer.nl);
        return new Edit(start, end, printer.out.toString());
    }

    private static final Set<String> CONTROLS = Set.of("if", "for", "while", "switch");
    private enum Kind { ROOT, BLOCK, FUNCTION, DECLARATION, INITIALIZER, METHOD, CALL, CONTROL, GROUP, INDEX }
    private static final class Frame {
        final Kind kind;
        final String owner;
        final long closing, body;
        final int line;
        long alignment = -1;
        boolean inCase, label;
        int ternaries;

        Frame(Kind kind, String owner, long closing, long body, int line) {
            this.kind = kind;
            this.owner = owner;
            this.closing = closing;
            this.body = body;
            this.line = line;
        }
        boolean expression() {
            return switch (kind) {
                case METHOD, CALL, CONTROL, GROUP, INDEX -> true;
                default -> false;
            };
        }
        boolean matches(String close) {
            return switch (close) {
                case ")" -> expression() && kind != Kind.INDEX;
                case "]" -> kind == Kind.INDEX;
                case "}" -> !expression() && kind != Kind.ROOT;
                default -> false;
            };
        }
    }

    private static final class Printer {
        private final Style style;
        private final Indent indent;
        private final Blocks blocks;
        private final String nl;
        private final StringBuilder out = new StringBuilder();
        private final Deque<Frame> stack = new ArrayDeque<>();
        private final long budget;
        private String prev = "", code = "", before = "";
        private boolean unary, afterLabel, boundary;
        private Frame closed;
        private int line;
        private long column, lineIndent;

        Printer(Style style, String nl, int length) {
            this.style = style;
            this.indent = style.indent();
            this.blocks = style.blocks();
            this.nl = nl;
            budget = Math.max(256 * 1024L, 32L * length);
            stack.push(new Frame(Kind.ROOT, "", 0, 0, 0));
        }

        private Kind paren(Frame parent) {
            if (CONTROLS.contains(code)) return Kind.CONTROL;
            if (code.equals("return") || code.equals("layout") || !identifier(code) && !code.equals("]"))
                return Kind.GROUP;
            if (parent.kind == Kind.ROOT && (identifier(before) || before.equals("]")))
                return Kind.METHOD;
            return Kind.CALL;
        }
        private Kind block(Frame parent) {
            if (code.equals("=") || parent.kind == Kind.INITIALIZER) return Kind.INITIALIZER;
            if (closed != null && closed.kind == Kind.METHOD) return Kind.FUNCTION;
            if (identifier(code) && !code.equals("else") && !code.equals("do")) return Kind.DECLARATION;
            return Kind.BLOCK;
        }
        private Brace brace(Kind kind) {
            return switch (kind) {
                case FUNCTION -> blocks.functions();
                case DECLARATION -> blocks.declarations();
                case BLOCK -> blocks.statements();
                default -> Brace.SAME_LINE;
            };
        }
        private long body(Frame parent) {
            if (parent.alignment >= 0) return parent.alignment;
            return parent.body + (parent.inCase && indent.indentCases() ? indent.size() : 0);
        }

        boolean accept(Lexer.Token token, int lines, boolean emit) {
            String s = token.text();
            boolean comment = token.kind() == Lexer.Kind.COMMENT;
            boolean directive = token.kind() == Lexer.Kind.DIRECTIVE;
            Frame closing = stack.peek().matches(s) ? stack.pop() : null;
            Frame parent = stack.peek();
            boolean label = parent.owner.equals("switch") && (s.equals("case") || s.equals("default"));
            if (label) {
                parent.inCase = false;
                parent.label = true;
                parent.ternaries = 0;
            }
            boolean colon = s.equals(":") && parent.label && parent.ternaries == 0;
            Kind open = switch (s) {
                case "(" -> paren(parent);
                case "[" -> Kind.INDEX;
                case "{" -> block(parent);
                default -> null;
            };
            Brace placement = brace(open == null ? Kind.ROOT : open);
            boolean shifted = placement == Brace.SHIFTED || placement == Brace.SHIFTED_TWICE;
            long base = body(parent);
            long width = closing != null ? closing.closing : base;
            if (shifted) width += indent.size();
            if (label && !indent.indentCases()) width = Math.max(0, width - indent.size());
            if (directive) width = 0;
            boolean first = emit && out.isEmpty();
            if (!first && !prev.isEmpty()) {
                if (directive && !prev.equals("\ufeff") || boundary || prev.equals("{") && !s.equals("}") ||
                    s.equals("}") && !prev.equals("{") || afterLabel && !comment && !s.equals("{") ||
                    prev.equals(";") && !parent.expression() && !comment)
                    lines = Math.max(lines, 1);
                else if (s.equals("{") && open != Kind.INITIALIZER && !commentToken(prev) &&
                         (code.equals(")") || identifier(code)))
                    lines = switch (placement) {
                        case SAME_LINE -> 0;
                        case IF_WRAPPED -> closed != null && closed.line < line ? 1 : 0;
                        default -> 1;
                    };
                else if (prev.equals("}") && closed != null && !comment &&
                         (closed.kind == Kind.BLOCK || closed.kind == Kind.FUNCTION)) {
                    if (s.equals("else")) lines = blocks.newElse() ? 1 : 0;
                    else if (s.equals("while") && closed.owner.equals("do")) lines = blocks.newWhile() ? 1 : 0;
                    else if (!s.equals(";")) lines = Math.max(lines, 1);
                }
            }
            int blank = parent.kind == Kind.ROOT || parent.kind == Kind.DECLARATION ?
                blocks.blankDeclarations() : blocks.blankCode();
            lines = (int)Math.min(lines, (long)Math.max(0, blank) + (first ? 0 : 1));
            boolean prefix = prefix(code, s);
            if (lines != 0 || first || prev.isEmpty()) {
                line += Math.max(lines, 1);
                lineIndent = column = Math.max(0, width);
                if (emit) {
                    out.repeat(nl, lines);
                    int tab = Math.max(1, indent.tabSize());
                    long tabs = indent.tabs() ? column / tab : 0, spaces = column - tabs * tab;
                    // Bound the expansion of deeply nested or damaged buffers.
                    if (tabs + spaces + out.length() > budget) return false;
                    out.repeat('\t', (int)tabs).repeat(' ', (int)spaces);
                }
            } else if (space(s, open, closing, parent, prefix, colon)) {
                if (emit) out.append(' ');
                column++;
            }
            if (parent.line == line && prev.equals("(") && !comment && !directive &&
                (parent.kind == Kind.METHOD && indent.alignParameters() ||
                 parent.kind == Kind.CALL && indent.alignArguments()))
                parent.alignment = column;
            if (emit) out.append(s);
            int last = s.lastIndexOf('\n');
            if (last >= 0) {
                line++;
                column = s.length() - last - 1;
            } else column += s.length();
            boundary = directive || s.startsWith("//");
            prev = s;
            if (comment || directive) return true;

            if (open != null) {
                if (s.equals("{")) {
                    String owner = closed != null ? closed.owner : code;
                    long inner = base + indent.size() * (placement == Brace.SHIFTED_TWICE ? 2L : 1L);
                    stack.push(new Frame(open, owner, width, inner, line));
                } else {
                    stack.push(new Frame(open, code, lineIndent, lineIndent + indent.continuation(), line));
                }
            }
            if (parent.label && s.equals("?")) parent.ternaries++;
            if (parent.label && s.equals(":")) {
                if (colon) {
                    parent.label = false;
                    parent.inCase = true;
                } else parent.ternaries--;
            }
            afterLabel = colon;
            closed = closing;
            unary = prefix;
            before = code;
            code = s;
            return true;
        }

        private boolean space(String s, Kind open, Frame closing, Frame parent, boolean prefix, boolean colon) {
            var spaces = style.spaces();
            if (prev.equals("\ufeff")) return false;
            if (commentToken(prev) || commentToken(s)) return true;
            if (fuses(prev, s)) return true;
            if (s.equals(","))
                return spaces.contains(Space.BEFORE_COMMA);
            if (s.equals(";"))
                return parent.owner.equals("for") && spaces.contains(Space.BEFORE_SEMICOLON);
            if (s.equals(")") || s.equals("]"))
                return !prev.equals("(") && !prev.equals("[") && closing != null && inside(closing.kind);
            if (prev.equals("(") || prev.equals("[")) return inside(parent.kind);
            if (s.equals("}") && prev.equals("{") || s.equals(".") || prev.equals(".")) return false;
            if (prev.equals(",")) return spaces.contains(Space.AFTER_COMMA);
            if (prev.equals(";")) return spaces.contains(Space.AFTER_SEMICOLON);
            if (s.equals("?")) return spaces.contains(Space.BEFORE_QUESTION);
            if (prev.equals("?")) return spaces.contains(Space.AFTER_QUESTION);
            if (s.equals(":")) return !colon && spaces.contains(Space.BEFORE_COLON);
            if (prev.equals(":")) return afterLabel || spaces.contains(Space.AFTER_COLON);
            if (unary) return false;
            Space left = binary(prev), right = prefix ? null : binary(s);
            if (left != null) return spaces.contains(left);
            if (right != null) return spaces.contains(right);
            if (s.equals("++") || s.equals("--")) return prefix;
            if (s.equals("(")) return switch (open) {
                case METHOD -> spaces.contains(Space.BEFORE_METHOD);
                case CALL -> spaces.contains(Space.BEFORE_CALL);
                case CONTROL -> style.spacedControls().contains(code);
                default -> !code.equals("layout");
            };
            return !s.equals("[");
        }
        private boolean inside(Kind kind) {
            return switch (kind) {
                case METHOD -> style.spaces().contains(Space.IN_METHOD);
                case CALL -> style.spaces().contains(Space.IN_CALL);
                case GROUP -> style.spaces().contains(Space.IN_GROUP);
                case INDEX -> style.spaces().contains(Space.IN_BRACKETS);
                default -> false;
            };
        }
    }

    private static boolean identifier(String text) {
        return !text.isEmpty() && Character.isJavaIdentifierStart(text.charAt(0));
    }
    private static boolean commentToken(String text) {
        return text.startsWith("//") || text.startsWith("/*");
    }
    private static boolean prefix(String code, String s) {
        return switch (s) {
            case "!", "~" -> true;
            case "-", "+", "++", "--" -> binary(code) != null || switch (code) {
                case "", "return", "case", "(", "[", "{", "!", "~", ";", ":", "?", "," -> true;
                default -> false;
            };
            default -> false;
        };
    }
    private static Space binary(String s) {
        return switch (s) {
            case "=", "+=", "-=", "*=", "/=", "%=", "<<=", ">>=", "&=", "|=", "^=" -> Space.ASSIGNMENT;
            case "&&", "||", "^^" -> Space.LOGICAL;
            case "==", "!=" -> Space.EQUALITY;
            case "<", ">", "<=", ">=" -> Space.RELATIONAL;
            case "&", "|", "^" -> Space.BITWISE;
            case "+", "-" -> Space.ADDITIVE;
            case "*", "/", "%" -> Space.MULTIPLICATIVE;
            case "<<", ">>" -> Space.SHIFT;
            default -> null;
        };
    }
    // Preserve token boundaries even with all optional spaces disabled.
    private static boolean fuses(String prev, String s) {
        char first = s.charAt(0), last = prev.charAt(prev.length() - 1);
        if (last == '/' && (first == '/' || first == '*')) return true;
        if (first == last && "+-&|^<>".indexOf(first) >= 0) return true;
        if (first == '=' && "+-*/%<>=!&|^".indexOf(last) >= 0 && !prev.endsWith("=")) return true;
        if (first == '.' && Character.isDigit(prev.charAt(0)) || last == '.' && Character.isDigit(first)) return true;
        return false;
    }
}
