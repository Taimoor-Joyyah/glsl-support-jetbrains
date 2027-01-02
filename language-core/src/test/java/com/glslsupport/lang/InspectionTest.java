package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class InspectionTest {
    private static final String FILE = "scene.frag";
    private static final String VERSION = "#version 460 core\n";
    private static Workspace shader(String source) {
        return shader(source, Map.of(), Map.of(), 0, "");
    }
    private static Workspace shader(String source, Map<String, String> headers, Map<String, String> defines,
                                    int version, String profile) {
        var files = new LinkedHashMap<String, Syntax>();
        files.put(FILE, new Syntax(source));
        headers.forEach((path, text) -> files.put(path, new Syntax(text)));
        var config = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, 0, version, profile, defines);
        return new Workspace(files, List.of(), config, FILE, !headers.isEmpty());
    }
    private static List<Editing.Finding> inspect(String body) {
        return Editing.inspect(shader(VERSION + "void main(){ " + body + " }"), FILE);
    }
    private static String text(String source, Editing.Finding finding) {
        return source.substring(finding.start(), finding.end());
    }

    @Test void executableTokensOnlyAndNeverTheLiveBranch() {
        String source = VERSION + """
            void main() {
                if (false) {
                    // the first token is on the next line
                    dead(); more();
                } else { live(); }
                if (false) { /* nothing here */ }
                if (true) { live(); } else {
                    other();
                }
                if (ok) return;
                live();
                switch (mode) { case 1: break; skipped(); default: live(); }
            }
            """;
        var findings = Editing.inspect(shader(source), FILE);
        assertEquals(List.of("dead(); more();", "other();", "skipped();"),
            findings.stream().map(r -> text(source, r)).toList());
        assertEquals(List.of("false", "true", "break"), findings.stream().map(r -> {
            assertEquals(UNREACHABLE_CODE, r.rule());
            var control = r.related().getFirst();
            return source.substring(control.start(), control.end());
        }).toList());
    }

    @Test void nestedShadowKeepsTheClosestActiveInput() {
        String source = VERSION + """
            #if MESH == 3
            in mat4 transform;
            #endif
            void main() {
                mat4 transform = mat4(1.0);
                { mat4 transform = mat4(0.0); transform; }
                transform;
            }
            """;
        for (String mode : List.of("1", "2", "3")) {
            var w = shader(source, Map.of(), Map.of("MESH", mode), 0, "");
            var findings = Editing.inspect(w, FILE);
            int input = source.indexOf("transform"), local = source.indexOf("transform =");
            assertEquals(mode.equals("3") ? List.of(input, local) : List.of(local), findings.stream().map(r -> {
                assertEquals("GlslShadowing", r.rule().id());
                assertEquals("transform", text(source, r));
                return r.related().getFirst().start();
            }).toList());
        }
    }

    @Test void macroRedefinitionFollowsTranslationOrderAcrossHeaderBoundaries() {
        String main = VERSION + "#define MODE 1\n#include \"switch.glsl\"\n#define MODE 1\nvoid main(){}";
        String path = "switch.glsl";
        for (String header : List.of("#undef MODE\n", "#undef MODE\n#define MODE 1\n", "#if 0\n#undef MODE\n#endif\n")) {
            var w = shader(main, Map.of(path, header), Map.of(), 0, "");
            var found = Editing.inspect(w, FILE);
            if (header.equals("#undef MODE\n")) {
                assertTrue(found.isEmpty(), found.toString());
                continue;
            }
            assertEquals(1, found.size());
            var issue = found.getFirst();
            assertEquals(DUPLICATE_MACRO, issue.rule());
            assertEquals(main.lastIndexOf("MODE"), issue.start());
            var prior = issue.related().getFirst();
            assertEquals(header.contains("#define") ? path : FILE, prior.file());
            assertEquals("MODE", w.files.get(prior.file()).source.substring(prior.start(), prior.end()));
        }
    }

    @Test void versionRequiresAnActualRootAndNoOverride() {
        String source = "// 🙂 license\r\nvoid main() {}";
        var finding = Editing.inspect(shader(source), FILE).getFirst();
        assertEquals(MISSING_VERSION, finding.rule());
        assertEquals("void", text(source, finding));
        for (String blank : List.of("", "// only comments\n", "#version", "#ver", "#version 310 es\nvoid main(){}"))
            assertTrue(Editing.inspect(shader(blank), FILE).isEmpty(), blank);
        assertTrue(Editing.inspect(shader(source, Map.of(), Map.of(), 310, "es"), FILE).isEmpty());
        var graph = shader(VERSION + "#include \"body.frag\"\n", Map.of("body.frag", source), Map.of(), 0, "");
        assertTrue(Editing.inspect(graph, "body.frag").isEmpty());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "CLAMP_BOUNDS | int t=1; t=clamp(t,8,2); x=float(t); | 8,2",
        "CLAMP_BOUNDS | uint t=1u; t=clamp(t,8u,2u); x=float(t); | 8u,2u",
        "CLAMP_BOUNDS | vec2 p=vec2(x); x=clamp(p,1.,0.).x; | 1.,0.",
        "CLAMP_BOUNDS | vec2 p=vec2(x); x=clamp(p,vec2(0.,1.),vec2(1.,0.)).x; | vec2(0.,1.),vec2(1.,0.)",
        "SMOOTHSTEP_EDGES | vec2 p=vec2(x); x=smoothstep(vec2(0.),vec2(0.,1.),p).x; | vec2(0.),vec2(0.,1.)",
        "CLAMP_BOUNDS      | x=clamp(x, 1.0, 0.0);                | 1.0, 0.0",
        "CLAMP_BOUNDS      | x=clamp(x, +1.e0f, (-0.5));          | +1.e0f, (-0.5)",
        "SMOOTHSTEP_EDGES  | x=smoothstep(1., .25, x);            | 1., .25",
        "SMOOTHSTEP_EDGES  | x=smoothstep(.5, 0.50, x);           | .5, 0.50",
        "ZERO_DIVISOR     | x=1 / 0;                             | 0",
        "INTEGER_DIVISION  | x=1 / 2;                             | 1 / 2",
        "INTEGER_DIVISION  | float w = 3/2; x=w;                  | 3/2",
        "MATH_DOMAIN       | x=sqrt(-0.125);                      | -0.125",
        "MATH_DOMAIN       | x=inversesqrt(0.0);                  | 0.0",
        "MATH_DOMAIN       | x=log(-0.0);                         | -0.0",
        "MATH_DOMAIN       | x=log2(-1.0);                        | -1.0",
        "MATH_DOMAIN       | x=asin(2.0);                         | 2.0",
        "MATH_DOMAIN       | x=acos(-1.5);                        | -1.5",
        "MATH_DOMAIN       | x=atan(0.0, -0.0);                   | 0.0, -0.0",
        "POW_DOMAIN        | x=pow(-1.0, 2.0);                    | -1.0",
        "POW_DOMAIN        | x=pow(0.0, 0.0);                     | 0.0, 0.0"
    })
    void scalarCases(Editing.Rule rule, String statement, String highlight) {
        String source = VERSION + "/* 😀 */\r\nvoid main(){float x=0.0; " + statement + " }";
        var findings = Editing.inspect(shader(source), FILE);
        assertEquals(1, findings.size(), findings.toString());
        var issue = findings.getFirst();
        assertEquals(rule, issue.rule());
        assertEquals(highlight, text(source, issue));
        assertEquals(source.indexOf(statement) + statement.indexOf(highlight), issue.start());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "x=clamp(x, 0.5, 0.5);", "x=1.0-smoothstep(0.8, 1.0, x);", "x=clamp(x, 0.0, 1.0);",
        "x=smoothstep(1.00000001, 1.00000002, x);", "x=clamp(x, 1e90, 0.0);", "x=sqrt(-1e-100);",
        "x=smoothstep(x*0.25,x*0.5,x);", "x=sqrt(max(0.0, x));", "x=pow(max(x, 0.0), 2.0);",
        "x=sqrt(-0.0);", "x=acos(-1.0)+asin(1.0)+atan(0.0);", "x=pow(0.0, 1.0);",
        "x=clamp(missing, 1.0, 0.0);", "x=clamp(x, 1.0, );", "x=clamp(x, 1.0, 0.0,);",
        "x=clamp(x,1.0,0.0", "x=clamp(x, 1., 0. + x);", "x=sqrt(-1.0 + x);", "x=sqrt(-1.0LF);",
        "x=clamp(vec2(x), 1.0, 0.0).r;", "x=clamp(x, 1.0, 1.0e);", "x=pow(-2., );",
        "x=float(1 / 2);", "x=010 / 3;", "x=1u / 2u;", "x=4 / 2;", "x=1 / 2 * 3;",
        "x=0x10 / 3;", "x=2147483648 / 3;", "x=-1 / 2;", "x=1.0 / 2;", "x=1 / 2",
        "ivec2 size=ivec2(3); size=size/2; x=float(size.x);", "int k=1 / 2; x=float(k);",
        "x=gl_FragCoord.x; // sqrt(-1.0)\n", "x=1.;\n#if 0\nx=pow(-1.0, 2.0);\n#endif\n"
    })
    void intentionalUncertainAndIncomplete(String statement) {
        assertEquals(List.of(), inspect("float x=1.; " + statement + "\nx;"));
    }

    @Test void contextAndMacroGuards() {
        String body = "void main(){float x=0.; x=clamp(x,1.0,0.0);}";
        for (String header : List.of("float clamp(float a,float b,float c){return a;}",
                                    "#define clamp(a,b,c) a\n", "#define PASTE(a,b) a ## b\n")) {
            var w = shader(VERSION + "#include \"helper.glsl\"\n" + body, Map.of("helper.glsl", header), Map.of(), 0, "");
            assertEquals(List.of(), Editing.inspect(w, FILE), header);
        }
        for (String broken : List.of("#include \"missing.glsl\"\n", "#if INVALID(\n#endif\n")) {
            var w = shader(VERSION + broken + body.replace("}", " return; x++;}"));
            assertEquals(List.of(), Editing.inspect(w, FILE));
        }
        String source = VERSION + "void main(){float x=1.; x=1/2;}";
        assertEquals(List.of(), Editing.inspect(shader(source, Map.of(), Map.of(), 310, "es"), FILE));
        assertEquals(1, Editing.inspect(shader(source), FILE).size());
    }

    @Test void cachedPassIsImmutableCancellableAndScopedToTheWorkspace() {
        String code = VERSION + "#if DARK\nvoid main(){float unused;}\n#else\nvoid main(){}\n#endif\n";
        var dark = shader(code, Map.of(), Map.of("DARK", "1"), 0, "");
        var light = shader(code, Map.of(), Map.of("DARK", "0"), 0, "");
        var checks = new AtomicInteger();
        assertThrows(CancellationException.class, () -> dark.inspections(FILE, () -> {
            if (checks.incrementAndGet() == 2) throw new CancellationException();
        }));
        var result = dark.inspections(FILE, () -> {});
        assertSame(result, dark.inspections(FILE, () -> {}));
        assertEquals("GlslUnusedLocal", result.getFirst().rule().id());
        assertThrows(UnsupportedOperationException.class, result::clear);
        assertTrue(light.inspections(FILE, () -> {}).isEmpty());
        assertSame(result, dark.inspections(FILE, () -> {}));
    }

    @Test void repeatedHeaderWithDifferentBranchesRetainsAllUses() {
        String file = "shared.glsl";
        String header = """
            void NAME() {
                float value = 1.0;
                #if READ
                value = sqrt(-1.0);
                #endif
            }
            """;
        String root = VERSION + """
            #define NAME a
            #define READ 1
            #include "shared.glsl"
            #undef READ
            #undef NAME
            #define NAME b
            #define READ 0
            #include "shared.glsl"
            void main(){a(); b();}
            """;
        var graph = shader(root, Map.of(file, header), Map.of(), 0, "");
        assertTrue(graph.active(file, header.indexOf("sqrt")));
        assertFalse(graph.certain(file, header.indexOf("sqrt")));
        assertTrue(Editing.inspect(graph, file).isEmpty());
    }

    @Test void unfinishedAndMacroWrappedArgumentsDoNotLeakFindings() {
        String header = "#define DROP(x) 0.0\n";
        String code = VERSION + header + "void main(){float amount=DROP(sqrt(-1.0)); amount;}";
        assertTrue(Editing.inspect(shader(code), FILE).isEmpty());
        String call = "smoothstep(0.5, 0.25, 0.0)";
        for (int end = 0; end < call.length(); end++) {
            String text = VERSION + "void main(){ " + call.substring(0, end);
            assertTrue(Editing.inspect(shader(text), FILE).isEmpty(), text);
        }
        String huge = "sqrt(-1.0e" + "9".repeat(4000) + ");";
        assertTrue(inspect(huge).isEmpty());
        var issues = inspect("float x=1.; x=clamp(x,,); x=sqrt(-1.0);");
        assertEquals(List.of(MATH_DOMAIN), issues.stream().map(Editing.Finding::rule).toList());
    }
}
