package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class ShaderInspectionTest {
    static final String V = "#version 460 core\n";
    static final String F = "scene.frag";
    static List<Editing.Finding> inspect(String file, String source) {
        var cfg =
            new ShaderConfig.Effective(ShaderConfig.Stage.fromPath(file).orElseThrow(), 0, 0, "", Map.of());
        return new Workspace(Map.of(file, new Syntax(source)), List.of(), cfg, file).inspections(file, () -> {
        });
    }
    static List<Editing.Rule> rules(String code) {
        return inspect(F, V + code).stream().map(Editing.Finding::rule).toList();
    }
    static final String HEAD = "/* 🐢 */\r\nuniform sampler2D tex;\nuniform sampler2D other;\n"
                               + "void split(out float a,inout float b){a=b;}\n"
                               + "void main(){float x=2.; uint u=1u; int i=1; vec3 v=vec3(1.); bool b=false;\n";
    static final String FOOT = "\nx;u;i;v;b;\n}\n";

    @ParameterizedTest
    @CsvSource(delimiter = '|',
        value = {"EMPTY_CONTROL_BODY | if (b); { x++; } | ;",
            "ASSIGNMENT_IN_CONDITION | if (b = true) { x++; } | =", "ZERO_DIVISOR | i /= 0; | 0",
            "ZERO_DIVISOR | i = i % (0); | (0)", "ZERO_DIVISOR | x = x / -0.0; | -0.0",
            "ZERO_DIVISOR | i = i / 0 + 1; | 0", "ZERO_DIVISOR | i %= (0); | (0)",
            "ZERO_DIVISOR | x = mod(x,0.0); | 0.0", "SHIFT_COUNT | u <<= 32u; | 32u",
            "SHIFT_COUNT | i = i >> -1; | -1", "BITFIELD_RANGE | i=bitfieldExtract(i,31,2); | 31,2",
            "BITFIELD_RANGE | i=bitfieldInsert(i,i,-1,1); | -1,1",
            "BITFIELD_RANGE | i=bitfieldInsert(i,i,2147483647,1); | 2147483647,1",
            "UNSIGNED_ZERO_COMPARISON | if(u < 0u) x++; | u < 0u",
            "UNSIGNED_ZERO_COMPARISON | b = 0u <= u; | 0u <= u",
            "ZERO_NORMALIZE | v = normalize(vec3(0.0)); | vec3(0.0)",
            "ZERO_NORMALIZE | v = normalize(vec3(-0.0,0.0,0.0)); | vec3(-0.0,0.0,0.0)",
            "SINGULAR_INVERSE | x=inverse(mat3(0.))[0][0]; | mat3(0.)",
            "SINGULAR_INVERSE | x=inverse(mat2(1.,2.,0.,0.))[0][0]; | mat2(1.,2.,0.,0.)",
            "SELF_ASSIGNMENT | v.xy = v.rg; | v.rg", "SELF_ASSIGNMENT | x = x; | x",
            "DISCARDED_RESULT | normalize(v); | normalize(v)", "OVERLAPPING_OUTPUTS | split(v.x,v.r); | v.r",
            "TEXEL_FETCH_BOUNDS | x=texelFetch(tex,textureSize(tex,0),0).x; | textureSize(tex,0)",
            "TEXEL_FETCH_BOUNDS | x=texelFetch(tex,ivec2(0,-1),0).x; | ivec2(0,-1)",
            "DERIVATIVE_IN_BRANCH | if (gl_FragCoord.x < x) { x=dFdx(x); } | dFdx"})
    void positives(Editing.Rule rule, String code, String range) {
        String text = V + HEAD + code + FOOT;
        var issues = inspect(F, text);
        assertEquals(List.of(rule), issues.stream().map(Editing.Finding::rule).toList(), issues::toString);
        var issue = issues.getFirst();
        assertEquals(range, text.substring(issue.start(), issue.end()));
        if (rule == SELF_ASSIGNMENT) assertTrue(issue.start() > text.indexOf(code));
        for (String disabled : List.of("#if 0\n", "#if UNKNOWN(\n"))
            assertTrue(inspect(F, V + HEAD + disabled + code + "\n#endif" + FOOT).isEmpty());
        for (int j = 0; j < code.length(); j++) {
            var prefix = V + HEAD + code.substring(0, j);
            for (var partial : inspect(F, prefix))
                assertTrue(partial.start() >= 0 && partial.start() < partial.end() &&
                           partial.end() <= prefix.length());
        }
    }
    @ParameterizedTest
    @ValueSource(
        strings = {"if(b) { x++; }", "if(b); /* intentional */ { x++; }", "while(b); { x++; }",
            "if ((b=true)) {x++;}", "if (b == false) x++;", "if (bool temp = b) temp;", "x = x / (0.0+x);",
            "i /= 0 + 1;", "i %= (0) + i;", "x /= 0.0 - 1.0;", "u <<= 32u - 1u;",
            "i = i / 01;", "i = i % (1);", "i = i/(0+i);", "x = mod(x,1.0);", "u >>= 31u;", "u = u << 32 - 1;",
            "i = i << (i+32);", "i=bitfieldExtract(i,32,0);", "i=bitfieldInsert(i,i,31,1);", "b=u > 0u;",
            "b = u <= 0u;", "b = int(u)<0;", "v=normalize(vec3(0.,0.,1.));", "v=normalize(v);",
            "x=inverse(mat2(1.0))[0][0];", "x=inverse(mat2(0.,1.,1.,0.))[0][0];", "v.xy=v.yx;", "v.x=v.x+1.;",
            "split(v.x,v.y);", "normalize(v++);", "x = texelFetch(tex,textureSize(other,0),0).x;",
            "x=texelFetch(tex,textureSize(tex,1),0).x;", "x=texelFetch(tex,textureSize(tex,0)-1,0).x;",
            "if(b){x=dFdx(x);}", "if(gl_FragCoord.x>x){x++;} x=dFdx(x);", "x = sqrt(x);",
            "if (b) { x=mod(x,); }", "x = 1. / 0.0e1x;", "x=texelFetch(tex,ivec2(0,i),0).x;"})
    void staysQuiet(String body) {
        assertEquals(List.of(), rules(HEAD + body + FOOT), body);
    }
    @Test
    void inputsOnly() {
        assertEquals(List.of(UNUSED_PARAMETER), rules("float f(float p) {return 1.;}"));
        for (String code : List.of("float f(float p);", "void f(out float p){}", "void f(inout float p){}",
                 "void f(float p){p;}", "void f(float p){", "subroutine(T) void f(float p){}",
                 "#define READ p\nvoid f(float p){READ;}"))
            assertEquals(List.of(), rules(code), code);
    }
    @Test
    void evaluatedConditionsOnly() {
        String start = "#define MESH_VARIANT 1\n", typo = "MESH_VARANT";
        for (String prefix : List.of("#if ", "#if 0\n#elif ")) {
            var source = V + start + prefix + typo + " == 1\n#endif\n";
            var actual = inspect(F, source);
            assertEquals(1, actual.size());
            var issue = actual.getFirst();
            assertEquals(CONDITIONAL_MACRO, issue.rule());
            assertEquals(typo, source.substring(issue.start(), issue.end()));
            assertEquals(1, issue.related().size());
        }
        for (String prefix : List.of("#ifdef ", "#ifndef ", "#if defined ", "#if 1\n#elif ",
                 "#undef MESH_VARIANT\n#if ", "#define MESH_VARANT 1\n#if ", "#define MESH_VARANT2 2\n#if "))
            assertEquals(List.of(), rules(start + prefix + typo + "\n#endif\n"), prefix);
        assertEquals(List.of(), rules(start + "#if 0\n#if " + typo + "\n#endif\n#endif\n"));
    }
    @Test
    void groupSizeAndControlFlow() {
        String gate = "if(gl_LocalInvocationIndex==0u)";
        for (String size : List.of("local_size_x=8", "local_size_x=1", "local_size_y=4", "local_size_x_id=0")) {
            for (String branch : List.of(gate + "{barrier();}", gate + " barrier();",
                     gate + " return; barrier();", gate + "{return;} barrier();", gate + "{} barrier();",
                     "barrier();", gate + " memoryBarrier();", "if(gl_WorkGroupID.x==0u) barrier();")) {
                var issues =
                    inspect("shader.comp", V + "layout(" + size + ") in;\nvoid main(){" + branch + "}");
                boolean warn = (size.endsWith("8") || size.endsWith("4")) && branch.startsWith(gate) &&
                               !branch.contains("{}") && branch.contains("barrier");
                assertEquals(warn ? List.of(DIVERGENT_BARRIER) : List.of(),
                    issues.stream().map(Editing.Finding::rule).toList(), size + branch);
                if (warn) assertEquals(1, issues.getFirst().related().size());
            }
        }
    }
}
