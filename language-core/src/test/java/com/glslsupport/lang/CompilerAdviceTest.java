package com.glslsupport.lang;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CompilerAdviceTest {
    static CompilerAdvice advice(String body, String target, String message) {
        var code = "#version 460 core\nvoid main(){vec2 v=vec2(0.);float a[16];mat2x3 m;" + body + "}";
        var w = new Workspace(Map.of("test.frag", new Syntax(code)), List.of(), Map.of());
        return CompilerAdvice.at(w, "test.frag", code.lastIndexOf(target), message);
    }
    @Test
    void equivalentComponentSetsAndInvalidDestinations() {
        var error = "vector swizzle selectors not from the same set";
        var fix = advice("v=v.xg;", "xg", error);
        assertEquals(List.of("xy", "rg", "st"), fix.choices().stream().map(c -> c.edit().text()).toList());
        assertNotNull(fix.declaration());
        for (String invalid : List.of("xz", "xb", "xq", "xr")) {
            var problem = advice("v." + invalid + "=v;", invalid, error);
            assertTrue(problem.choices().isEmpty());
            assertTrue(problem.explanation().contains("xy, rg, st"));
        }
        assertTrue(advice("v=v.xg;", "xg", "syntax error").choices().isEmpty());
        assertTrue(advice("v=missing.xg;", "xg", error).choices().isEmpty());
    }
    @Test
    void writesCannotAliasButReadsMayRepeat() {
        var message = "vector swizzle selectors not from the same set";
        for (String expression : List.of("++v.xr;", "--v.xr;", "v.xr++;", "v.xr%=v;", "v.xr<<=v;",
                 "v.xr|=v;", "v.xr^=v;", "v.xr&=v;", "v.xr>>=v;", "v.xr-=v;"))
            assertTrue(advice(expression, "xr", message).choices().isEmpty(), expression);
        assertEquals(List.of("xx", "rr", "ss"),
            advice("v=v.xr;", "xr", message).choices().stream().map(c -> c.edit().text()).toList());
        var duplicate = advice("v.xx=v;", "xx", "l-value of swizzle cannot have duplicate components");
        assertTrue(duplicate.choices().isEmpty());
        assertTrue(duplicate.explanation().contains("only once"));
    }
    @Test
    void compilerMacroConflictResolvesTheDefinitionInForce() {
        String code = "#version 460 core\n#define X 2\n#undef X\n#define X 3\n#define X 4\n";
        var graph = new Workspace(Map.of("test.frag", new Syntax(code)), List.of(), Map.of());
        var advice = CompilerAdvice.at(graph, "test.frag", code.indexOf("X 4"), "'#define' : Macro redefined");
        assertEquals(code.indexOf("X 3"), Objects.requireNonNull(advice.declaration()).start());
        assertTrue(advice.choices().isEmpty());
    }
    @Test
    void knownIndexBoundsOnly() {
        for (var c : Map.of("a[16];", 15, "m[2];", 1, "m[1][3];", 2, "v[2];", 1).entrySet()) {
            var info = advice(c.getKey(), "[", "index out of range");
            assertTrue(info.explanation().endsWith("0–" + c.getValue()), info.toString());
            assertNotNull(info.declaration());
            assertTrue(info.choices().isEmpty());
        }
        assertTrue(advice("s[10];", "[", "index out of range").explanation().isEmpty());
    }
    @Test
    void requireAnActualRequirementAndSupportedExtension() {
        String file = "test.frag";
        String message = "required extension not requested: GL_ARB_gpu_shader5";
        for (String extension :
            List.of("", "#extension all : disable\n", "#extension GL_ARB_gpu_shader5 : disable\n",
                "#if 0\n#extension GL_ARB_gpu_shader5 : enable\n#endif\n",
                "#extension GL_ARB_texture_query_lod : enable // all GL_ARB_gpu_shader5 functions\n")) {
            String code = "#version 330 core\n" + extension + "void main(){int v=bitfieldExtract(1,0,1);}";
            var w = new Workspace(Map.of(file, new Syntax(code)), List.of(), Map.of());
            var fixes = CompilerAdvice.at(w, file, code.indexOf("bitfieldExtract"), message).choices();
            assertEquals(!extension.contains(": disable"),
                fixes.stream().anyMatch(c -> c.title().equals("Require GL_ARB_gpu_shader5")));
        }
    }
}
