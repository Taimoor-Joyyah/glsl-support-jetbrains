package com.glslsupport.bridge;

import static com.glslsupport.lang.Editing.Rule.*;
import static org.junit.jupiter.api.Assertions.*;

import com.glslsupport.lang.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class InspectionContextTest {
    @BeforeAll
    static void load() {
        NativeCompiler.load(Path.of(System.getProperty("glsl.native")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"460 core", "460 compatibility", "300 es", "310 es", "320 es", "virtual"})
    void controlFlowAndDirectiveAlternatives(String version) {
        String file = "actions.frag";
        boolean virtual = version.equals("virtual");
        var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, 0, virtual ? 460 : 0,
            virtual ? "core" : "", Map.of());
        String before = (virtual ? "" : "#version " + version + "\n")
            + (version.endsWith("es") ? "precision highp float;\n" : "") + """
            #define PASS 1
            #define PASS 1
            float advance(){return 1.;}
            void main(){
                bool b=false;
                float temp=advance();
                if(b=true){b=false;}
                if(b); {b=false;}
                return;
                b=true;
            }
            """;
        var w = new Workspace(Map.of(file, new Syntax(before)), List.of(), cfg, file);
        var repairs = new HashSet<String>();
        for (var finding : Editing.inspect(w, file)) {
            for (var choice : InspectionRepairs.choices(w, file, finding, cfg)) {
                assertTrue(repairs.add(choice.title()));
                var edit = choice.edit();
                String after = before.substring(0, edit.start()) + edit.text() + before.substring(edit.end());
                verify(file, after, cfg);
            }
        }
        assertEquals(Set.of("Remove repeated definition", "Keep call as statement", "Compare instead",
            "Parenthesize intentional assignment", "Attach block to condition", "Remove unreachable statements"), repairs);
    }

    @ParameterizedTest
    @ValueSource(strings = {"entry.frag", "entry.vert", "entry.comp", "entry.geom"})
    void stageSpecificMainAndVersionOptions(String file) {
        var stage = ShaderConfig.Stage.fromPath(file).orElseThrow();
        String body = switch (stage) {
            case COMPUTE -> "layout(local_size_x=1) in;\n";
            case GEOMETRY -> "layout(points) in;\nlayout(points,max_vertices=1) out;\n";
            default -> "";
        };
        for (int target : List.of(0, 10, 11, 12, 13, 14)) {
            var cfg = new ShaderConfig.Effective(stage, target, 0, "", Map.of());
            String code = body + "void main();\n";
            var graph = new Workspace(Map.of(file, new Syntax(code)), List.of(), cfg, file);
            var missing = Editing.inspect(graph, file).stream().filter(f -> f.rule() == MISSING_VERSION)
                .findFirst().orElseThrow();
            var versions = InspectionRepairs.choices(graph, file, missing, cfg);
            assertFalse(versions.isEmpty());
            for (var choice : versions) {
                String source = choice.edit().text() + code;
                var w = new Workspace(Map.of(file, new Syntax(source)), List.of(), cfg, file);
                var main = Objects.requireNonNull(InspectionRepairs.entryPoint(w, file));
                verify(file, source + main.edit().text(), cfg);
            }
        }
    }

    private static void verify(String file, String after, ShaderConfig.Effective cfg) {
        for (var operation : List.of(NativeCompiler.Operation.CHECK, NativeCompiler.Operation.LINK)) {
            var request = new NativeCompiler.Request(cfg.vulkan(), operation,
                List.of(new NativeCompiler.Unit(file, after, cfg)), Map.of(), List.of());
            var result = NativeCompiler.compile(request);
            assertTrue(result.success(), () -> after + "\n" + result.log());
        }
    }

    // The compiler accepts both branches. The inspection must distinguish the
    // mistakes from an intentional integer kernel size and a descending fade.
    @ParameterizedTest
    @ValueSource(ints = {0, 13})
    void shaderMathByVariant(int target) {
        String file = "filter.frag";
        String source = """
            #version 460 core
            layout(location = 0) in float distanceToEdge;
            layout(location = 0) out float weight;
            void main() {
            #if BROKEN
                float scale = 1 / 2;
                float t = clamp(distanceToEdge, 1.0, 0.0);
                weight = smoothstep(1.0, 1.0, t) * scale + sqrt(-1.0) + pow(-1.0, 1.0);
            #else
                ivec2 extent = ivec2(5, 3);
                ivec2 halfExtent = extent / 2;
                float t = clamp(distanceToEdge, 0.0, 1.0);
                weight = (1.0 - smoothstep(0.5, 1.0, t)) * float(halfExtent.x)
                    + sqrt(max(t, 0.0)) + pow(t, 2.0);
            #endif
            }
            """;
        var syntax = new Syntax(source);
        for (String mode : List.of("0", "1", "0")) {
            var config =
                new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, target, 0, "", Map.of("BROKEN", mode));
            var result =
                NativeCompiler.compile(new NativeCompiler.Request(target, NativeCompiler.Operation.CHECK,
                    List.of(new NativeCompiler.Unit(file, source, config)), Map.of(), List.of()));
            assertTrue(result.success(), result.log());
            assertTrue(result.diagnostics(file).isEmpty(), result.log());
            var graph = new Workspace(Map.of(file, syntax), List.of(), config, file);
            var rules = graph.inspections(file, () -> {}).stream().map(Editing.Finding::rule).toList();
            assertEquals(mode.equals("1") ? List.of(INTEGER_DIVISION, CLAMP_BOUNDS, SMOOTHSTEP_EDGES,
                                                MATH_DOMAIN, POW_DOMAIN)
                                          : List.of(),
                rules);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10, 11, 12, 13, 14})
    void compileAllNumericRepairsAndSuppression(int target) {
        var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, target, 0, "", Map.of());
        String file = "repairs.frag";
        String before = """
            #version 460 core
            layout(location=0) out vec4 color;
            void main(){
                float x=1 / 2;
                vec3 n=vec3(1.0);
                float unused=1.0;
                normalize(n);
                x=clamp(x,1.0,0.0);
                n.xy=clamp(vec2(0.1,0.8), (1.0), -1.0);
                x=2.0*smoothstep(1.0,0.0,x);
                x=smoothstep(0.5,0.5,x);
                color=vec4(n,x);
            }
            """;
        var w = new Workspace(Map.of(file, new Syntax(before)), List.of(), cfg, file);
        int repairs = 0;
        for (var issue : Editing.inspect(w, file)) {
            var options = InspectionRepairs.choices(w, file, issue, cfg);
            assertFalse(options.isEmpty(), issue.toString());
            repairs += options.size();
            var changes = new ArrayList<>(options.stream().map(InspectionRepairs.Choice::edit).toList());
            changes.add(InspectionSuppressions.suppress(file, w.files.get(file), issue));
            for (var change : changes) {
                String after =
                    before.substring(0, change.start()) + change.text() + before.substring(change.end());
                var result =
                    NativeCompiler.compile(new NativeCompiler.Request(target, NativeCompiler.Operation.CHECK,
                        List.of(new NativeCompiler.Unit(file, after, cfg)), Map.of(), List.of()));
                assertTrue(result.success(), after + "\n" + result.log());
            }
        }
        assertEquals(9, repairs);
    }
}
