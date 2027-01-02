package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;
import static com.glslsupport.lang.InspectionRepairsTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class InspectionReviewTest {
    private static List<Editing.Finding> issues(String src, Editing.Rule rule) {
        return Editing.inspect(graph(src), F).stream().filter(i -> i.rule() == rule).toList();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "ZERO_DIVISOR | x += x / -0.0; | x /= 0.0 + x;",
        "ZERO_DIVISOR | x = 1.0 + (x) / 0.0; | x = 1.0 + x / (0.0 + x);",
        "ZERO_DIVISOR | x = v.x / 0.0; | x = v.x / 0.01;",
        "SHIFT_COUNT | u = u << 32 | u = u << 32 - 1",
        "SHIFT_COUNT | u = (u) >> 40u; | u = (u+1u) >> (40u - 9u);",
        "BITFIELD_RANGE | bits = bitfieldExtract(bits, 31, 2); | bits = bitfieldExtract(bits, 31, 1);",
        "BITFIELD_RANGE | bits = bitfieldInsert(bits,bits, -1, 1); | bits = bitfieldInsert(bits,u, -1, 1);",
        "POW_DOMAIN | x = pow(-1.0, (x)); | x = pow(-1.0, missing);",
        "POW_DOMAIN | x = pow((-1.0), x); | x = pow(-1.0, v);",
        "SINGULAR_INVERSE | m = inverse(mat2(vec2(0.),vec2(1.,2.))); | m = inverse(mat2(vec2(0.,1.),vec2(1.,0.)));",
        "SELF_ASSIGNMENT | v.rg = v; | v.gr = v;",
        "SELF_ASSIGNMENT | v = v.xy; | v = v.yx;",
        "DERIVATIVE_IN_BRANCH | if(gl_FragCoord.x>x){x++; x=dFdy(x);} | if(gl_FragCoord.x>x){x++;} x=dFdy(x);",
        "DERIVATIVE_IN_BRANCH | if(gl_FragCoord.y>x){x=fwidth(x);} | if(b){x=dFdx(gl_FragCoord.x);}",
        "DERIVATIVE_IN_BRANCH | if(gl_FragCoord.x>x){x=dFdxFine(x);} | if(b){x=dFdxFine(x);}"
    })
    void expressionBoundariesAndShapes(Editing.Rule rule, String bad, String good) {
        String prefix = V + "void main(){float x=2.; uint u=1u; uvec2 bits; vec2 v; mat2 m; bool b=true;\n";
        String suffix = rule == SHIFT_COUNT && bad.endsWith("32") ? " | 1u;\n}" : "\n}";
        assertEquals(1, issues(prefix + bad + suffix, rule).size(), bad);
        assertTrue(issues(prefix + good + suffix, rule).isEmpty(), good);
        assertTrue(issues(prefix + "#if 0\n" + bad + "\n#endif" + suffix, rule).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"vec2(0.5)", "vec2(0.1,0.9)", "((vec2(1.0)))", "(-1.0)", "((x))"})
    void boundsEditFindsTheOuterCallWithoutChangingItsArgument(String arg) {
        String text = V + "void main(){float x=1.;clamp(" + arg + ", (1.0), -1.0);}";
        var w = graph(text);
        var options = InspectionRepairs.choices(w, F, find(w, CLAMP_BOUNDS), CFG);
        assertEquals(1, options.size(), text);
        String result = applied(text, options.getFirst().edit());
        assertEquals(text.replace("(1.0), -1.0", "-1.0, (1.0)"), result);
        assertTrue(issues(result, CLAMP_BOUNDS).isEmpty());
    }

    @Test void generatedMainRequiresCompatiblePrototypeAndClosedSource() {
        for (String invalid : List.of("void main(int x);", "void main(float);", "void main(void x);",
                "#if 1\nvoid f();", "void main() /* no terminator */", "void main(){"))
            assertNull(InspectionRepairs.entryPoint(graph(V + invalid), F), invalid);
        assertNotNull(InspectionRepairs.entryPoint(graph(V + "void main(void);"), F));
    }

    @Test void partialLocalsAndTheirUnfinishedScopesAreNotRemovable() {
        for (String body : List.of("float temp", "float temp=1.;", "{float temp=1.;", "float temp=1.}"))
            assertTrue(issues(V + "void main(){\n" + body, UNUSED_LOCAL).isEmpty(), body);
        assertEquals(1, issues(V + "void main(){\nfloat temp=1.;\n}", UNUSED_LOCAL).size());
    }

    @Test void swizzleWritesAreCheckedThroughGroupingAndFunctionArguments() {
        String error = "vector swizzle selectors not from the same set";
        for (String body : List.of("(v.xr)=v;", "++((v.xr));", "((v.xr))--;", "f(v.xr);", "f(v, (v.xr));",
                "v.xr.xy=v;", "vec2 arr[2];arr.xr=v;"))
            assertTrue(CompilerAdviceTest.advice(body, "xr", error).choices().isEmpty(), body);
        assertEquals(3, CompilerAdviceTest.advice("v=((v.xr));", "xr", error).choices().size());
        assertEquals(3, CompilerAdviceTest.advice("(v.xg)=v;", "xg", error).choices().size());
    }

    @Test void workgroupControlFlowChecksTheActualEnclosingBranch() {
        String header = V + "layout(local_size_x=4) in;\nvoid main(){uint lane=0u;";
        for (String body : List.of("if(0u==gl_LocalInvocationIndex) barrier();",
                "if(gl_LocalInvocationIndex==0u){lane++;barrier();}",
                "if(0u==gl_LocalInvocationIndex){return;} barrier();",
                "if(gl_LocalInvocationIndex==0u){barrier();barrier();}")) {
            var problems = ShaderInspectionTest.inspect("a.comp", header + body + "}");
            assertEquals(body.contains("barrier();barrier") ? 2 : 1,
                problems.stream().filter(p -> p.rule() == DIVERGENT_BARRIER).count(), body);
        }
        for (String body : List.of("if(gl_LocalInvocationIndex==0u) lane++;barrier();",
                "if(gl_LocalInvocationIndex==0u){lane++;}barrier();", "if(lane==0u){lane++;barrier();}",
                "if(gl_LocalInvocationIndex==0u){lane++;}if(lane==0u){barrier();}"))
            assertFalse(ShaderInspectionTest.inspect("a.comp", header + body + "}").stream()
                .anyMatch(p -> p.rule() == DIVERGENT_BARRIER), body);
    }

    @Test void anIncludeInsideAFunctionCanReadLocalsAndParameters() {
        String text = V + "#extension GL_GOOGLE_include_directive : require\n" +
            "void f(float value){\nfloat gain=1.;\n#include \"read.glslh\"\n}\n";
        var w = new Workspace(Map.of(F, new Syntax(text), "read.glslh",
            new Syntax("float total = gain + value;\n")), List.of(), CFG, F, true);
        assertTrue(Editing.inspect(w, F).isEmpty());
        var inactive = graph(text.replace("#include \"read.glslh\"", "#if 0\n#include \"read.glslh\"\n#endif"));
        assertEquals(Set.of(UNUSED_LOCAL, UNUSED_PARAMETER),
            new HashSet<>(Editing.inspect(inactive, F).stream().map(Editing.Finding::rule).toList()));
    }

    @Test void versionChoicesHonorAnExplicitProfileAndKeepTheByteOrderMarkFirst() {
        String text = "\ufeff// license\r\nvoid main(){}\r\n";
        var w = graph(text);
        for (String profile : List.of("core", "es")) {
            var cfg = new ShaderConfig.Effective(CFG.stage(), 0, 0, profile, Map.of());
            var choices = InspectionRepairs.choices(w, F, find(w, MISSING_VERSION), cfg);
            assertFalse(choices.isEmpty());
            for (var option : choices) {
                String after = applied(text, option.edit());
                assertTrue(after.startsWith("\ufeff"), after);
                assertTrue(after.contains(" " + profile + "\r\n"), after);
                assertTrue(issues(after, MISSING_VERSION).isEmpty());
            }
        }
    }

    @Test void hiddenGlobalMustHaveBeenIncludedBeforeTheLocal() {
        String ext = V + "#extension GL_GOOGLE_include_directive : require\n";
        String local = "void main(){float gain=2.; gain++;}\n", include = "#include \"common.glslh\"\n";
        for (String code : List.of(include + local, local + include, "#if 0\n" + include + "#endif\n" + local)) {
            var w = new Workspace(Map.of(F, new Syntax(ext + code), "common.glslh",
                new Syntax("uniform float gain;\n")), List.of(), CFG, F, true);
            var warnings = Editing.inspect(w, F).stream().filter(i -> i.rule() == SHADOWING).toList();
            assertEquals(code.startsWith(include) ? 1 : 0, warnings.size(), code);
            if (!warnings.isEmpty()) assertEquals("common.glslh", warnings.getFirst().related().getFirst().file());
        }
    }

    @Test void suppressionRoundTripsWithoutMovingTheByteOrderMark() {
        for (String text : List.of("\ufeffvoid main(){}", "\ufeff// note\r\nvoid main(){}")) {
            var w = graph(text);
            var edit = InspectionSuppressions.suppress(F, w.files.get(F), find(w, MISSING_VERSION));
            String changed = applied(text, edit);
            assertTrue(changed.startsWith("\ufeff"));
            var muted = graph(changed);
            assertTrue(InspectionSuppressions.suppressed(muted.files.get(F), find(muted, MISSING_VERSION)));
            assertEquals(text, applied(changed, InspectionSuppressions.remove(F, muted.files.get(F),
                changed.indexOf("Glsl"))));
        }
    }

    @Test void suppressionStartsAtTheStatementAndDoesNotLeakPastIt() {
        for (String statement : List.of("x = flag ? 0. : sqrt(-1.);", "for(; sqrt(-1.) < x; ++x) {}",
                "for(int i=0; i<3; x=sqrt(-1.)) {}")) {
            String code = V + "void main(){float x=0.;bool flag=false;switch(0){case 0:" +
                statement + "x=log(-1.);break;}}";
            var w = graph(code);
            String changed = applied(code, InspectionSuppressions.suppress(F, w.files.get(F), find(w, MATH_DOMAIN)));
            assertTrue(changed.contains("case 0:/*noinspection GlslMathDomain*/ " + statement), changed);
            var found = issues(changed, MATH_DOMAIN);
            assertEquals(2, found.size());
            var syntax = new Syntax(changed);
            assertTrue(InspectionSuppressions.suppressed(syntax, found.getFirst()));
            assertFalse(InspectionSuppressions.suppressed(syntax, found.getLast()));
        }
    }

    @Test void relaxedPrecisionMattersForEdgesButNotTheOperandType() {
        for (int target : List.of(0, 11)) {
            String header = target == 0 ? "#version 310 es\nprecision mediump float;\n" : V;
            var cfg = new ShaderConfig.Effective(CFG.stage(), target, 0, "", Map.of());
            for (String call : List.of("clamp(vec2(0.1,0.8),1.0,0.0)", "smoothstep(1.0,0.0,0.1)",
                    "clamp(0.5,0.10002,0.10001)", "smoothstep(0.10002,0.10001,0.5)")) {
                var w = new Workspace(Map.of(F, new Syntax(header + "void main(){" + call + ";}")),
                    List.of(), cfg, F);
                assertEquals(call.contains("0.10002") ? 0 : 1, Editing.inspect(w, F).size(), call);
            }
        }
    }
}
