package com.glslsupport.bridge;

import static com.glslsupport.bridge.NativeCompiler.*;
import static org.junit.jupiter.api.Assertions.*;

import com.glslsupport.lang.ShaderConfig;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Compiler evidence for the 1.6 inspections. Keep CHECK distinct from SPIR-V export. */
class GlslangRequirementsTest {
    @BeforeAll
    static void load() {
        NativeCompiler.load(Path.of(System.getProperty("glsl.native")));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 10, 11, 12, 13, 14})
    void locationBindingAndBlockRequirements(int target) {
        boolean vulkan = target != 0;
        for (var op : List.of(Operation.CHECK, Operation.SPIRV)) {
            boolean spirv = vulkan || op == Operation.SPIRV;
            for (String decl : List.of("in vec2 uv;", "out vec4 color;")) {
                check(target, op, decl, spirv ? "requires location" : null);
                check(target, op, "layout(location=0) " + decl, null);
            }
            for (String block : List.of("uniform Params { float x; };", "buffer Data { float x[]; };")) {
                check(target, op, block, spirv ? "require layout(binding" : null);
                check(target, op, "layout(binding=0) " + block, null);
            }
            check(target, op, "uniform sampler2D tex;", vulkan ? "requires layout(binding" : null);
            check(target, op, "layout(binding=0) uniform sampler2D tex;", null);
            String outside = "non-opaque uniforms outside a block";
            check(target, op, "uniform float x;", vulkan ? outside : spirv ? "need a layout(location" : null);
            check(target, op, "layout(location=0) uniform float x;", vulkan ? outside : null);
            check(target, op, "layout(std140, binding=0) uniform Params { float x; };", null);
            check(target, op, "struct S { vec4 v; };", null);
        }
    }

    private static void check(int target, Operation op, String declaration, String error) {
        var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, target, 0, "", Map.of());
        var unit = new Unit("sample.frag", "#version 450 core\n" + declaration + "\nvoid main(){}\n", cfg);
        var result = NativeCompiler.compile(new Request(target, op, List.of(unit), Map.of(), List.of()));
        String detail = target + " " + op + " " + declaration + "\n" + result.log();
        assertEquals(error == null, result.success(), detail);
        if (error != null)
            assertTrue(result.log().lines().anyMatch(l -> l.contains("sample.frag:2:") && l.contains(error)), detail);
    }
}
