package com.glslsupport.lang;

import static org.junit.jupiter.api.Assertions.*;

import com.glslsupport.lang.Editing.Rule;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Each new inspection must specify its smallest counterexample and its complete set of source edits. */
class InspectionMatrixTest {
    private record Pair(String bad, String good, String marked, int edits) {
        Pair(String bad, String good, String marked) { this(bad, good, marked, 0); }
    }
    private static Pair example(Rule rule) {
        return switch (rule) {
            case UNUSED_LOCAL -> new Pair("float gain=1.;", "float gain=1.; x=gain;", "gain", 1);
            case SHADOWING -> new Pair("{float x=0.;x++;}", "{float y=0.;y++;}", "x");
            case DUPLICATE_MACRO -> new Pair("#define F 1\n#define F 1", "#define F 1\n#undef F\n#define F 1", "F", 1);
            case UNREACHABLE_CODE -> new Pair("return;\nx++;", "if(b)return;\nx++;", "x++;", 1);
            case MISSING_VERSION -> new Pair("void main(){}", "#version 460 core\nvoid main(){}", "void", 6);
            case CLAMP_BOUNDS -> new Pair("x=clamp(x,1.,0.);", "x=clamp(x,0.,0.);", "1.,0.", 1);
            case SMOOTHSTEP_EDGES -> new Pair("x=smoothstep(1.,0.,x);", "x=smoothstep(0.,1.,x);", "1.,0.", 2);
            case INTEGER_DIVISION -> new Pair("x=1/2;", "x=2/2;", "1/2", 2);
            case MATH_DOMAIN -> new Pair("x=log(0.);", "x=log(1.);", "0.");
            case POW_DOMAIN -> new Pair("x=pow(-1.,2.);", "x=pow(1.,2.);", "-1.");
            case EMPTY_CONTROL_BODY -> new Pair("if(b); {x++;}", "if(b) {x++;}", ";", 1);
            case UNUSED_PARAMETER -> new Pair("float f(float k){return 1.;}", "float f(float k){return k;}", "k");
            case CONDITIONAL_MACRO -> new Pair("#define MESH_VARIANT 1\n#if MESH_VARANT\n#endif",
                "#define MESH_VARIANT 1\n#ifdef MESH_VARANT\n#endif", "MESH_VARANT");
            case ASSIGNMENT_IN_CONDITION -> new Pair("if(b=true)x++;", "if((b=true))x++;", "=", 2);
            case ZERO_DIVISOR -> new Pair("x/=0.;", "x/=1.;", "0.");
            case ZERO_NORMALIZE -> new Pair("v=normalize(vec3(0.));", "v=normalize(vec3(1.));", "vec3(0.)");
            case SINGULAR_INVERSE -> new Pair("x=inverse(mat2(0.))[0][0];", "x=inverse(mat2(1.))[0][0];", "mat2(0.)");
            case SHIFT_COUNT -> new Pair("u<<=32u;", "u<<=31u;", "32u");
            case BITFIELD_RANGE -> new Pair("i=bitfieldExtract(i,31,2);", "i=bitfieldExtract(i,31,1);", "31,2");
            case UNSIGNED_ZERO_COMPARISON -> new Pair("b=u<0u;", "b=u<=0u;", "u<0u");
            case DISCARDED_RESULT -> new Pair("normalize(v);", "v=normalize(v);", "normalize(v)", 1);
            case SELF_ASSIGNMENT -> new Pair("v.xy=v.rg;", "v.xy=v.gr;", "v.rg");
            case OVERLAPPING_OUTPUTS -> new Pair("split(v.x,v.r);", "split(v.x,v.g);", "v.r");
            case TEXEL_FETCH_BOUNDS -> new Pair("x=texelFetch(tex,ivec2(-1,0),0).x;",
                "x=texelFetch(tex,ivec2(0,0),0).x;", "ivec2(-1,0)");
            case DIVERGENT_BARRIER -> new Pair("if(gl_LocalInvocationIndex==0u){barrier();}",
                "if(gl_WorkGroupID.x==0u){barrier();}", "barrier()");
            case DERIVATIVE_IN_BRANCH -> new Pair("if(gl_FragCoord.x<x){x=dFdx(x);}", "x=dFdx(x);", "dFdx");
        };
    }

    @ParameterizedTest
    @EnumSource(Rule.class)
    void rangesControlsSuppressionAndEdits(Rule rule) {
        var pair = example(rule);
        String file = "着色器/🌤" + (rule == Rule.DIVERGENT_BARRIER ? ".comp" : ".frag");
        var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.fromPath(file).orElseThrow(), 0, 0, "", Map.of());
        String prefix = "// éclair 🐢\n";
        String head = switch (rule) {
            case MISSING_VERSION -> "";
            case UNUSED_PARAMETER, DUPLICATE_MACRO, CONDITIONAL_MACRO -> "#version 460 core\n";
            case DIVERGENT_BARRIER -> "#version 460 core\nlayout(local_size_x=8) in;\nvoid main(){\n";
            default -> "#version 460 core\n" + ShaderInspectionTest.HEAD.replace("\r", "");
        };
        String tail = switch (rule) {
            case MISSING_VERSION, UNUSED_PARAMETER, DUPLICATE_MACRO, CONDITIONAL_MACRO -> "\n";
            case UNREACHABLE_CODE, DIVERGENT_BARRIER -> "\n}\n";
            default -> ShaderInspectionTest.FOOT;
        };
        for (String nl : List.of("\n", "\r\n")) {
            String source = (prefix + head + pair.bad + tail).replace("\n", nl);
            var graph = workspace(file, source, cfg);
            var issue = single(graph, file, rule);
            assertEquals(pair.marked, source.substring(issue.start(), issue.end()));
            assertFalse(issue.message().isBlank());
            for (var related : issue.related()) {
                assertEquals(file, related.file());
                assertTrue(related.start() < related.end() && related.end() <= source.length());
            }
            var choices = InspectionRepairs.choices(graph, file, issue, cfg);
            assertEquals(pair.edits, choices.size(), choices::toString);
            assertEquals(pair.edits, choices.stream().map(InspectionRepairs.Choice::title).distinct().count());
            for (var choice : choices) {
                String result = InspectionRepairsTest.applied(source, choice.edit());
                assertFalse(has(workspace(file, result, cfg), file, rule), choice::title);
            }
            var marker = InspectionSuppressions.suppress(file, graph.files.get(file), issue);
            assertNotNull(marker);
            String marked = InspectionRepairsTest.applied(source, marker);
            var muted = workspace(file, marked, cfg);
            assertTrue(InspectionSuppressions.suppressed(muted.files.get(file), single(muted, file, rule)));
            var remove = InspectionSuppressions.remove(file, muted.files.get(file), marked.indexOf(rule.id()));
            assertNotNull(remove);
            assertEquals(source, InspectionRepairsTest.applied(marked, remove));
            String good = (prefix + head + pair.good + tail).replace("\n", nl);
            assertFalse(has(workspace(file, good, cfg), file, rule), good);
        }
        // A missing version belongs to the translation unit, regardless of inactive statements.
        if (rule != Rule.MISSING_VERSION) {
            for (String guard : List.of("#if 0\n", "#if UNKNOWN(\n")) {
                String text = prefix + head + guard + pair.bad + "\n#endif\n" + tail;
                assertFalse(has(workspace(file, text, cfg), file, rule), text);
            }
        }
        for (int i = 0; i < pair.bad.length(); i++) {
            String partial = prefix + head + pair.bad.substring(0, i);
            var w = workspace(file, partial, cfg);
            for (var issue : Editing.inspect(w, file)) {
                assertTrue(issue.start() >= 0 && issue.end() <= partial.length() && issue.start() < issue.end());
                for (var choice : InspectionRepairs.choices(w, file, issue, cfg))
                    assertTrue(choice.edit().start() >= 0 && choice.edit().end() <= partial.length());
            }
        }
    }

    private static Workspace workspace(String file, String source, ShaderConfig.Effective cfg) {
        return new Workspace(Map.of(file, new Syntax(source)), List.of(), cfg, file);
    }
    private static boolean has(Workspace w, String file, Rule rule) {
        return Editing.inspect(w, file).stream().anyMatch(it -> it.rule() == rule);
    }
    private static Editing.Finding single(Workspace w, String file, Rule rule) {
        var matches = Editing.inspect(w, file).stream().filter(it -> it.rule() == rule).toList();
        assertEquals(1, matches.size(), () -> w.files.get(file).source + "\n" + Editing.inspect(w, file));
        return matches.getFirst();
    }
}
