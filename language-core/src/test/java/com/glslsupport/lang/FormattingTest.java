package com.glslsupport.lang;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FormattingTest {
    private static final Formatting.Style DEFAULT = Formatting.Style.defaults(4, false);

    private static List<String> tokens(String text) {
        return Lexer.tokens(text).stream().filter(t -> t.kind() != Lexer.Kind.SPACE)
            .map(t -> t.kind() + ":" + t.text()).toList();
    }
    private static String format(String input, Formatting.Style style) {
        String result = Formatting.format(input, 0, input.length(), style).apply(input);
        assertEquals(tokens(input), tokens(result), result);
        assertEquals(result, Formatting.format(result, 0, result.length(), style).apply(result));
        return result;
    }

    @Test void issue1KeepsParametersAndArgumentsAndAlignsClosingParentheses() {
        String expected = """
            #version 450

            float softboxReflection(
                vec3 R,
                vec2 halfSize,
                float softness
            ) {
                vec2 p = R.xy / R.z;
                vec2 mask = 1.0 - smoothstep(
                    halfSize - softness,
                    halfSize + softness,
                    abs(p)
                );

                return mask.x * mask.y;
            }
            """;
        assertEquals(expected, format(expected, DEFAULT));
        String flat = expected.replaceAll("(?m)^ +", "");
        assertEquals(expected, format(flat, DEFAULT));
        for (String argument : List.of("vec3 R,", "halfSize + softness,", "abs(p)", ");")) {
            int at = flat.indexOf(argument);
            var edit = Formatting.format(flat, at, at + argument.length(), DEFAULT);
            assertEquals(flat.replace("\n" + argument + "\n", "\n" + " ".repeat(
                argument.startsWith("vec") || argument.equals(");") ? 4 : 8) + argument + "\n"), edit.apply(flat));
        }
    }

    @Test void nestedCallsAndIndicesKeepContextThroughCommentsAndDirectives() {
        String expected = """
            void main() {
                x = mix(
                    get(
                        a[
                            i
                        ]
                    ), // branch
            #ifdef USE_B
                    b,
            #else
                    c,
            #endif
                    t
                );
            }
            """.replace("    ", "\t").replace("\n", "\r\n");
        assertEquals(expected, format(expected.replace("\t", ""), Formatting.Style.defaults(4, true)));
    }

    @Test void selectionNeverCutsDirectivesOrComments() {
        String text = "#define F(x) \\\r\n   ((x)+3)\r\n/* first\r\n   second */\r\n";
        for (String piece : List.of("#define", "((x)", "/*", "second")) {
            int at = text.indexOf(piece);
            assertEquals(text, Formatting.format(text, at, at + 1, DEFAULT).apply(text));
        }
        assertEquals(text, format(text, DEFAULT));
    }

    @Test void independentBracePlacementHandlesElseDoWhileStructsAndStandaloneLoops() {
        var style = new Formatting.Style(DEFAULT.indent(), new Formatting.Blocks(Formatting.Brace.NEXT_LINE,
            Formatting.Brace.NEXT_LINE, Formatting.Brace.SAME_LINE, true, true, 0, 0),
            DEFAULT.spaces(), DEFAULT.spacedControls());
        String raw = "struct S{vec2 p;} v;\n\n\nvoid main(){if(flag)\n{x();}else{y();}do{z();}while(flag);while(x){}while(y){}}";
        String expected = """
            struct S
            {
                vec2 p;
            } v;
            void main()
            {
                if (flag) {
                    x();
                }
                else {
                    y();
                }
                do {
                    z();
                }
                while (flag);
                while (x) {}
                while (y) {}
            }""";
        assertEquals(expected, format(raw, style));
        assertEquals("void f() {\n    do {\n        x();\n    } while (flag);\n}",
            format("void f()\n{\ndo{x();}\nwhile(flag);\n}", DEFAULT));
    }

    @Test void bracesCanShiftAndWrappedHeadersCanOptIntoANewLine() {
        for (var brace : Formatting.Brace.values()) {
            var style = new Formatting.Style(DEFAULT.indent(),
                new Formatting.Blocks(brace, brace, brace, false, false, 1, 1), DEFAULT.spaces(),
                DEFAULT.spacedControls());
            String expected = switch (brace) {
                case SAME_LINE -> "void f(\n    int a) {\n    x();\n}";
                case IF_WRAPPED, NEXT_LINE -> "void f(\n    int a)\n{\n    x();\n}";
                case SHIFTED -> "void f(\n    int a)\n    {\n    x();\n    }";
                case SHIFTED_TWICE -> "void f(\n    int a)\n    {\n        x();\n    }";
            };
            assertEquals(expected, format("void f(\nint a){x();}", style));
            if (brace == Formatting.Brace.IF_WRAPPED)
                assertEquals("void f() {}", format("void f()\n{}", style));
        }
    }

    @Test void alignOnlyWhenFirstArgumentIsOnHeaderAndUseRealTabStops() {
        var style = new Formatting.Style(new Formatting.Indent(2, 6, true, 4, true, true, true),
            DEFAULT.blocks(), DEFAULT.spaces(), DEFAULT.spacedControls());
        String expected = "float f(float a,\n\t\tfloat b) {\n  return mix(a,\n\t\t\t b,\n\t\t\t g(\n\t\t\t\t   t\n\t\t\t )\n  );\n}";
        assertEquals(expected, format("float f(float a,\nfloat b){return mix(a,\nb,\ng(\nt\n)\n);}", style));
    }

    @Test void compactAndExpandedOperatorsPreserveTokensAndForHeaders() {
        var compact = new Formatting.Style(DEFAULT.indent(), DEFAULT.blocks(), Set.of(), Set.of());
        String input = "void f(int a){for(int i=0;i<3;++i){x[i] = -a + +b*2; y = (x & 3) << 2; z = a!=0 && b==2 ? a : b;}}";
        assertEquals("""
            void f(int a) {
                for(int i=0;i<3;++i) {
                    x[i]=-a+ +b*2;
                    y=(x&3)<<2;
                    z=a!=0&&b==2?a:b;
                }
            }""", format(input, compact));
        var expanded = new Formatting.Style(DEFAULT.indent(), DEFAULT.blocks(),
            EnumSet.allOf(Formatting.Space.class), DEFAULT.spacedControls());
        assertEquals("void f ( int a , int b ) {\n    g ( x[ i ] , ( a + b ) );\n}",
            format("void f(int a,int b){g(x[i],(a+b));}", expanded));
        format("int i = + +x - -y; int j=x / *p; int k=1 < <2; x-=--i; y=a /* hi */ + b;", compact);
    }

    @Test void switchLabelsAreDistinctFromTernariesAndCanAlignAtSwitchDepth() {
        String raw = "void f(){switch(i){case 0:case 1:x=a?b:c;break;default:return;}}";
        String normal = format(raw, DEFAULT);
        assertTrue(normal.contains("        case 0:\n        case 1:\n            x = a ? b : c;"), normal);
        var style = new Formatting.Style(new Formatting.Indent(4, 4, false, 4, false, false, false),
            DEFAULT.blocks(), DEFAULT.spaces(), DEFAULT.spacedControls());
        assertTrue(format(raw, style).contains("\n    default:\n        return;"));
    }

    @Test void bracesNeverJoinLineCommentsOrPreprocessorLines() {
        String input = "\ufeff#version 450\nvoid f() // keep\n{\n#if A\nx();\n#endif\n} // f\n";
        assertEquals(input.replace("x();", "    x();"), format(input, DEFAULT));
    }
}
