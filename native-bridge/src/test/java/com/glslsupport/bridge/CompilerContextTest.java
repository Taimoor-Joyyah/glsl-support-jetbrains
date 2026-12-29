package com.glslsupport.bridge;

import com.glslsupport.lang.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

class CompilerContextTest {
    @BeforeAll
    static void load() {
        NativeCompiler.load(Path.of(System.getProperty("glsl.native")));
    }

    @Test
    void disabledIncludeProducesOneErrorEvenWhenItsSymbolsAreUsed() {
        String path = "s/scene.vert";
        var unit = new NativeCompiler.Unit(path,
            "#version 450\n#include \"common.glslh\"\nvoid main(){gl_Position=vec4(value);}", BridgeTest.C);
        var request = new NativeCompiler.Request(0, NativeCompiler.Operation.CHECK, List.of(unit),
            Map.of("s/common.glslh", "const float value = 1.;"), List.of());
        var result = NativeCompiler.compile(request);
        assertFalse(result.success());
        var errors = result.diagnostics(path);
        assertEquals(1, errors.size(), result.log());
        assertEquals(2, errors.getFirst().line());
        assertTrue(errors.getFirst().message().contains("GLSL #include support is disabled"));
    }

    @Test
    void aSeparatePreprocessorErrorRemainsVisible() {
        String log = """
            ERROR: a.vert:2:2: '#include' : GLSL #include support is disabled
            ERROR: a.vert:2:8: '' : compilation terminated
            ERROR: b.vert:2:8: '' : missing #endif
            """;
        var result = new NativeCompiler.Result(false, log, "", "", new int[0]);
        assertEquals(List.of("a.vert", "b.vert"),
            result.diagnostics("a.vert").stream().map(NativeCompiler.Diagnostic::file).toList());
        assertEquals(log, result.log());
    }

    @Test
    void explicitExtensionsCannotGrantAccessButCanRestrictIt() {
        String path = "s/scene.vert";
        for (boolean allowArb : List.of(false, true)) {
            String source = "#version 460\n#extension GL_GOOGLE_include_directive : disable\n"
                + (allowArb ? "#extension GL_ARB_shading_language_include : enable\n" : "")
                + "#include \"common.glslh\"\nvoid main(){gl_Position=vec4(value);}";
            var unit = new NativeCompiler.Unit(path, source, BridgeTest.C);
            for (boolean enabled : List.of(false, true)) {
                var request = new NativeCompiler.Request(0, NativeCompiler.Operation.CHECK, List.of(unit),
                    Map.of("s/common.glslh", "const float value = 1.;"), List.of(), enabled);
                var result = NativeCompiler.compile(request);
                assertEquals(allowArb && enabled, result.success(), result.log());
                if (!enabled) assertTrue(result.log().contains("GLSL #include support is disabled"));
            }
        }
    }

    @ParameterizedTest
    @EnumSource(NativeCompiler.Operation.class)
    void togglingIncludesIsConsistentForEveryOperation(NativeCompiler.Operation operation) {
        String path = "s/main.vert";
        for (int target : List.of(0, 13)) {
            var config = new ShaderConfig.Effective(ShaderConfig.Stage.VERTEX, target, 0, "", Map.of("MODE", "2"));
            var unit = new NativeCompiler.Unit(path, """
                #version 450
                // #include "comment.glslh"
                #if MODE == 1
                #include "inactive.glslh"
                #endif
                #if defined(GL_GOOGLE_include_directive)
                #include "value.glslh"
                #endif
                void main(){gl_Position=vec4(1);}
                """, config);
            var headers = Map.of("s/value.glslh", "#define HEADER_REACHED 1\n");
            for (boolean enabled : List.of(false, true, false, true)) {
                var request = new NativeCompiler.Request(target, operation, List.of(unit), headers, List.of(), enabled);
                var result = NativeCompiler.compile(request);
                assertEquals(enabled, result.success(), result.log());
                if (!enabled) {
                    var errors = result.diagnostics(path);
                    assertEquals(1, errors.size(), result.log());
                    assertEquals(7, errors.getFirst().line(), result.log());
                    assertTrue(errors.getFirst().message().contains("GLSL #include support is disabled"), result.log());
                    if (operation == NativeCompiler.Operation.LINK) {
                        var issues = PipelineDiagnostics.collect(request, result, List.of());
                        assertEquals(1, issues.size(), result.log());
                        assertEquals(7, issues.getFirst().locations().getFirst().line());
                    }
                    assertEquals(0, result.words().length);
                    assertTrue(result.layout().isEmpty());
                }
                if (operation == NativeCompiler.Operation.TRACE) {
                    assertEquals(enabled, result.trace().stream().anyMatch(e -> e.name().equals("HEADER_REACHED")));
                    assertTrue(result.trace().stream().anyMatch(e -> e.kind().equals("branch") && e.value().equals("taken")));
                    var trace = PreprocessorTrace.entries(request, result, config.defines(), Map.of());
                    assertTrue(trace.values().stream().anyMatch(
                        e -> e.directive().equals("#include support") && e.value().equals(enabled ? "Enabled" : "Disabled")));
                }
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
        "'', 0, '', 0, 110",
        "100, 0, '', 0, 100",
        "130, 0, '', 0, 130",
        "140, 0, '', 0, 140",
        "150, 0, '', 0, 150",
        "300 es, 0, '', 0, 300",
        "310 es, 0, '', 0, 310",
        "320 es, 0, '', 0, 320",
        "460 core, 0, '', 0, 460",
        "460 compatibility, 0, '', 0, 460",
        "460 compatibility, 310, es, 0, 310",
        "100, 460, core, 0, 460",
        "450, 0, '', 13, 450",
        "'', 460, core, 14, 460"
    })
    void editorAndNativePreprocessorAgree(String directive, int override, String profile, int target, int version) {
        var stage = ShaderConfig.Stage.VERTEX;
        var config = new ShaderConfig.Effective(stage, target, override, profile, Map.of());
        String path = "s/profiles.vert";
        var source = new StringBuilder();
        if (!directive.isEmpty()) source.append("#version ").append(directive).append('\n');
        var names = new TreeSet<>(List.of("GL_core_profile", "GL_compatibility_profile", "GL_GOOGLE_include_directive",
            "GL_ES", "GL_VERTEX_SHADER", "GL_FRAGMENT_SHADER", "VULKAN", "GL_SPIRV"));
        // Exercise every listed capability at desktop and ES version boundaries.
        for (String v : List.of("460 core", "320 es"))
            names.addAll(BridgeTest.C.editorDefines("#version " + v + "\n").keySet());
        names.remove("__VERSION__");
        var tests = new ArrayList<String>();
        tests.add("#if __VERSION__ == " + version);
        for (var name : names) tests.add("#ifdef " + name);
        var offsets = new ArrayList<Integer>();
        for (var condition : tests) {
            source.append(condition).append('\n');
            offsets.add(source.length());
            source.append("const int test").append(offsets.size()).append("=1;\n#endif\n");
        }
        source.append("void main(){}");
        String text = source.toString();
        var unit = new NativeCompiler.Unit(path, text, config);
        var request = new NativeCompiler.Request(target, NativeCompiler.Operation.TRACE, List.of(unit), Map.of(), List.of());
        var result = NativeCompiler.compile(request);
        assertTrue(result.success(), result.log());
        var branches = result.trace().stream().filter(e -> e.kind().equals("branch")).toList();
        assertEquals(tests.size(), branches.size(), result.log());
        var editor = new Workspace(Map.of(path, new Syntax(text)), List.of(), config, path, false);
        var defines = config.editorDefines(text);
        assertEquals(Integer.toString(version), defines.get("__VERSION__"));
        for (int i = 0; i < tests.size(); i++) {
            boolean taken = branches.get(i).value().equals("taken");
            String test = tests.get(i);
            assertEquals(taken, editor.active(path, offsets.get(i)), test);
            assertEquals(taken, i == 0 || defines.containsKey(test.substring("#ifdef ".length())), test);
        }
        var rows = PreprocessorTrace.entries(request, result, Map.of(), Map.of());
        assertTrue(rows.values().stream().anyMatch(
            e -> e.directive().equals("__VERSION__") && e.value().startsWith(version + " · ")));
        assertTrue(rows.values().stream().anyMatch(e -> e.value().contains("GL_GOOGLE_include_directive=1")));
    }
}
