package com.glslsupport.lang;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RefactoringAndHoverTest {
    private static final String ROOT = "main.vert";
    private static Workspace withHeader(String source, String header) {
        return new Workspace(Map.of(ROOT, new Syntax(source), "common.glsl", new Syntax(header)), List.of(),
            Map.of("MODE", "4"), ROOT, true);
    }
    @Test void skippedGuardIsNotAConflictingExpansion() {
        String header = "#ifndef CAMERA_GLSL\n#define CAMERA_GLSL\nuniform CameraData { vec3 eye; } camera;\n#endif\n";
        String root = "#include \"common.glsl\"\n#include \"common.glsl\"\nvoid main(){ camera.eye; }\n";
        var w = withHeader(root, header);
        var camera = w.resolve("common.glsl", header.indexOf("camera")).getFirst();
        assertTrue(w.certain("common.glsl", camera.symbol().at()));
        assertEquals(2, Editing.rename(w, camera, "viewData").size());
        for (String condition : List.of("#if !defined(CAMERA_GLSL)", "#if ! defined CAMERA_GLSL")) {
            var other = header.replace("#ifndef CAMERA_GLSL", condition);
            assertTrue(withHeader(root, other).certain("common.glsl", other.indexOf("camera")));
        }
        for (var other : List.of(header + "float outside;", header.replace("#endif", "#else\nfloat b;\n#endif"),
                header.replace("#endif", "#elif 1\nfloat b;\n#endif"))) {
            var conflict = withHeader(root, other);
            assertFalse(conflict.certain("common.glsl", other.indexOf("camera")));
        }
    }
    @Test void hoverUsesExactTranslationOrder() {
        String root = """
            #version 460 core
            int before = COUNT;
            #include "common.glsl"
            #if COUNT > 0
            int first = COUNT;
            #endif
            #undef MODE
            #define MODE 8
            int second = COUNT;
            #undef COUNT
            int after = COUNT;
            """;
        var graph = withHeader(root, "#define COUNT (MODE << 1)\n");
        assertNull(graph.macroAt(ROOT, root.indexOf("COUNT")));
        var first = graph.macroAt(ROOT, root.indexOf("COUNT >") + 2);
        assertEquals("#define COUNT (MODE << 1)", first.definition());
        assertEquals("common.glsl", first.file());
        assertEquals("(4 << 1)", first.expansion());
        assertEquals("8", first.value());
        assertEquals("8", graph.macroAt(ROOT, root.indexOf("MODE 8")).expansion());
        assertEquals("16", graph.macroAt(ROOT, root.indexOf("COUNT;", root.indexOf("second"))).value());
        assertNull(graph.macroAt(ROOT, root.lastIndexOf("COUNT")));
    }
    @Test void hoverExpandsCallsButDoesNotGuessMissingValues() {
        String root = """
            #version 460 core
            #define SCALE(x) ((x) * MODE)
            #define UNKNOWN (missing + 2)
            #define CYCLE CYCLE
            #if 0
            #define MODE 90
            #endif
            int a = SCALE(1 + 2), b = __VERSION__;
            int c = UNKNOWN, d = CYCLE;
            // SCALE(2)
            int e = SCALE(;
            """;
        var w = withHeader(root, "");
        assertEquals("12", w.macroAt(ROOT, root.indexOf("SCALE(1")).value());
        assertNull(w.macroAt(ROOT, root.indexOf("SCALE(x")).expansion());
        assertEquals("460", w.macroAt(ROOT, root.indexOf("__VERSION__")).expansion());
        assertNull(w.macroAt(ROOT, root.lastIndexOf("UNKNOWN")).value());
        assertNull(w.macroAt(ROOT, root.lastIndexOf("CYCLE")).expansion());
        assertNull(w.macroAt(ROOT, root.indexOf("SCALE(2)")));
        assertNull(w.macroAt(ROOT, root.lastIndexOf("SCALE")).expansion());
    }
    @Test void hoverDoesNotPickAnArbitraryRepeatedContext() {
        var w = withHeader("#include \"common.glsl\"\n#undef MODE\n#define MODE 5\n#include \"common.glsl\"\n", "MODE");
        assertNull(w.macroAt("common.glsl", 2));
    }
    @Test void macroParameterShadowsProjectDefinition() {
        String root = "#define ADD(MODE) (MODE + 1)\nint x = ADD(MODE);\n";
        var w = withHeader(root, "");
        assertNull(w.macroAt(ROOT, root.indexOf("MODE")));
        assertNull(w.macroAt(ROOT, root.indexOf("MODE +")));
        assertEquals("4", w.macroAt(ROOT, root.lastIndexOf("MODE")).expansion());
        assertEquals("5", w.macroAt(ROOT, root.lastIndexOf("ADD")).value());
    }
    private static List<Editing.Change> inline(String text) {
        var w = EditorTest.workspace(text);
        return Editing.inline(w, w.resolve(ROOT, text.indexOf("temp =")).getFirst());
    }
    @Test void inlineArithmeticAndReadOnlyCalls() {
        String source = "void main(){ float x = 2.; float temp = x * 2.; gl_Position=vec4(max(temp, 0.)); }";
        assertEquals("float(x * 2.)", inline(source).getFirst().text());
        String vector = "in VS_OUT { vec3 normal; } fs; void main(){ vec3 temp = normalize(fs.normal); vec2 v=temp.xy; }";
        assertEquals("vec3(normalize(fs.normal))", inline(vector).getFirst().text());
    }
    @Test void inlineRejectsMutationShadowingAndOutCalls() {
        for (String body : List.of("x++; temp;", "writeValue(x); temp;", "{float x=1.; temp;}", "writeValue(temp);",
            "modf(x, temp);", "temp += x;")) {
            String source = "void writeValue(out float v); void main(){float x=1.;float temp = x * 2.;" + body + "}";
            assertThrows(IllegalArgumentException.class, () -> inline(source), body);
        }
        assertThrows(IllegalArgumentException.class, () -> inline("void main(){vec3 temp = vec3(0.); temp.xy += vec2(1.);}"));
    }
    @Test void extractHandlesIndentedInitializersAndVectorMath() {
        String code = "vec3 shade(vec3 n, float scale){\n    vec3 result = normalize(n) * scale;\n    return result;\n}";
        var graph = EditorTest.workspace(code);
        var edits = Editing.extract(graph, ROOT, code.indexOf('\n'), code.indexOf("    return"), "lightVector");
        assertEquals("normalize(n) * scale", code.substring(edits.getFirst().start(), edits.getFirst().end()));
        assertEquals("lightVector(n, scale)", edits.getFirst().text());
        assertTrue(edits.getLast().text().contains("vec3 lightVector(in vec3 n, in float scale)"));
        int at = code.indexOf("return");
        var returned = Editing.extract(graph, ROOT, at, code.lastIndexOf(';') + 1, "readResult");
        assertEquals("readResult(result)", returned.getFirst().text());
    }
    @Test void extractLocalCalculationsReturnsOnlyTheEscapingLocal() {
        String text = "void main(){float a=1.; float b=a*2.; gl_Position=vec4(b);}";
        int first = text.indexOf("float"), last = text.indexOf("gl_Position");
        var edits = Editing.extract(EditorTest.workspace(text), ROOT, first, last, "compute");
        assertEquals("float b = compute();", edits.getFirst().text());
        assertTrue(edits.getLast().text().contains("return b;"));
        String both = text.replace("vec4(b)", "vec4(a+b)");
        assertThrows(IllegalArgumentException.class,
            () -> Editing.extract(EditorTest.workspace(both), ROOT, first, last, "compute"));
    }
    @Test void extractDoesNotChangeOperatorGroupingOrSplitACall() {
        String text = "void main(){float a=1.;float b=2.;float c=3.;float v=a-b-c;float q=max(a,b);}";
        for (String span : List.of("b-c", "max", "(a,b)")) {
            int at = text.indexOf(span);
            assertThrows(IllegalArgumentException.class,
                () -> Editing.extract(EditorTest.workspace(text), ROOT, at, at + span.length(), "compute"), span);
        }
    }
}
