package com.glslsupport.lang;

import static com.glslsupport.lang.Editing.Rule.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class InspectionRepairsTest {
    static final String V = "#version 460 core\n", F = "main.frag";
    static final ShaderConfig.Effective CFG =
        new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, 0, 0, "", Map.of());
    static Workspace graph(String s) {
        return new Workspace(Map.of(F, new Syntax(s)), List.of(), CFG, F);
    }
    static Editing.Finding find(Workspace w, Editing.Rule rule) {
        return Editing.inspect(w, F).stream().filter(it -> it.rule() == rule).findFirst().orElseThrow();
    }
    static String applied(String source, Editing.Change edit) {
        return source.substring(0, edit.start()) + edit.text() + source.substring(edit.end());
    }
    @Test
    void generateMainRespectsTheActiveTranslationUnit() {
        for (String body : List.of("", "void main();", "#if 0\nvoid main(){}\n#endif", "float value;\r\n")) {
            var text = V + body;
            var fix = InspectionRepairs.entryPoint(graph(text), F);
            assertNotNull(fix, body);
            var result = applied(text, fix.edit());
            assertTrue(result.startsWith(text));
            assertTrue(result.endsWith(body.endsWith("\r\n") ? "void main() {\r\n}\r\n" : "void main() {\n}\n"));
            assertNull(InspectionRepairs.entryPoint(graph(result), F));
        }
        for (String body : List.of("void main() {}", "void main(", "void other(){", "/* open", "#define main start",
                "int main;", "void other(){float y;"))
            assertNull(InspectionRepairs.entryPoint(graph(V + body), F), body);
        var headers = Map.of(F, new Syntax(V + "#include \"entry.glslh\"\n"),
            "entry.glslh", new Syntax("void main(){}"));
        var w = new Workspace(headers, List.of(), CFG, F);
        assertNull(InspectionRepairs.entryPoint(w, F));
        assertNull(InspectionRepairs.entryPoint(w, "entry.glslh"));
    }
    @ParameterizedTest
    @CsvSource(delimiter = '|',
        value = {"CLAMP_BOUNDS | x=clamp(x,1.,0.); | x=clamp(x,0., 1.);",
            "SMOOTHSTEP_EDGES | x=2.*smoothstep(1.,0.,x); | x=2.*(1.0 - smoothstep(0., 1., x));",
            "SMOOTHSTEP_EDGES | x=smoothstep(1.,1.,x); | x=step(1., x);",
            "INTEGER_DIVISION | x=3/2; | x=3.0 / 2.0;", "INTEGER_DIVISION | x=3/2; | x=float(3/2);",
            "EMPTY_CONTROL_BODY | if(b); {x++;} | if(b) {x++;}",
            "ASSIGNMENT_IN_CONDITION | if(b=true) x++; | if((b=true)) x++;",
            "ASSIGNMENT_IN_CONDITION | if(b=true) x++; | if(b==true) x++;",
            "DISCARDED_RESULT | normalize(v); | v = normalize(v);", "UNUSED_LOCAL | float temp=0.; | ''",
            "UNUSED_LOCAL | float temp=advance(); | advance();", "UNREACHABLE_CODE | return; x++; | ''"})
    void exactReplacement(Editing.Rule rule, String statement, String result) {
        String header =
            V +
            "float advance(){return 1.;}\nvoid main(){float x=1.; vec3 v=vec3(x); bool b=true; x; v; b;\n";
        if (rule == UNREACHABLE_CODE) {
            header += "return;\n";
            statement = "x++;";
        }
        String code = header + statement + "\n}";
        var w = graph(code);
        var choices = InspectionRepairs.choices(w, F, find(w, rule), CFG);
        String expected = header + result + "\n}";
        assertTrue(choices.stream().anyMatch(c -> expected.equals(applied(code, c.edit()))), choices::toString);
        for (var c : choices) {
            String after = applied(code, c.edit());
            assertTrue(Editing.inspect(graph(after), F).stream().noneMatch(v -> v.rule() == rule), after);
        }
    }

    @Test
    void directiveSequenceAndVersion() {
        String repeated = V + "#define MODE 2\n#define MODE 2\n#define MODE 2\n";
        for (int n = 2; n > 0; n--) {
            var w = graph(repeated);
            assertEquals(n, Editing.inspect(w, F).size());
            // Delete from the bottom to preserve adjacency while re-evaluating the chain.
            var choice = InspectionRepairs.choices(w, F, Editing.inspect(w, F).getLast(), CFG).getFirst();
            repeated = applied(repeated, choice.edit());
            assertEquals(4, repeated.lines().count());
        }
        assertTrue(Editing.inspect(graph(repeated), F).isEmpty());
        String license = "// copyright\r\nvoid main(){}\r\n";
        var w = graph(license);
        var options = InspectionRepairs.choices(w, F, find(w, MISSING_VERSION), CFG);
        assertTrue(options.stream().anyMatch(
            c -> applied(license, c.edit()).startsWith("// copyright\r\n#version 330 core\r\n")));
        assertTrue(options.stream().anyMatch(
            c -> applied(license, c.edit()).startsWith("#version 300 es\r\n// copyright")));
        assertTrue(InspectionRepairs
                .choices(w, F, find(w, MISSING_VERSION),
                    new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, 0, 310, "es", Map.of()))
                .isEmpty());
    }
    @Test
    void rejectUnprovenEdits() {
        for (String code : List.of("#define X 1\n#define X 2\n", "#define X 1\n\n#define X 1\n",
                 "void main(){\nfloat w=1.; // comment\n}", "void main(){\nfloat x=0., y=1.;\n}",
                 "void main(){if(false){discard;}else{discard;}}",
                 "void main(){float x=0.; x=clamp(x,1. /*hi*/,0.);}", "void main(){float x=1.; x=1/*a*//2;}")) {
            var w = graph(V + code);
            var found = Editing.inspect(w, F);
            assertFalse(found.isEmpty(), code);
            for (var issue : found)
                assertTrue(InspectionRepairs.choices(w, F, issue, CFG).isEmpty(), issue::toString);
        }
    }
    @Test
    void suppressionBindsOneStatementAndPreservesLines() {
        String text = V + "void main(){float x=1.; x=1/2; x=3/2;}";
        var w = graph(text);
        var change = InspectionSuppressions.suppress(F, w.files.get(F), find(w, INTEGER_DIVISION));
        String after = applied(text, change);
        assertEquals(text.lines().count(), after.lines().count());
        var next = graph(after);
        var syntax = next.files.get(F);
        var findings = Editing.inspect(next, F);
        assertEquals(List.of(true, false),
            findings.stream().map(it -> InspectionSuppressions.suppressed(syntax, it)).toList());
        assertNull(InspectionSuppressions.suppress(F, syntax, findings.getFirst()));
        assertEquals(text, applied(after, InspectionSuppressions.remove(F, syntax, after.indexOf("Glsl"))));
    }
    @Test
    void suppressionNeverInterferesWithSplicedDirectives() {
        for (var newline : List.of("\n", "\r\n")) {
            var code = "#define SCALE(x) \\" + newline + "(x)" + newline + "void main(){}";
            var w = graph(code);
            assertNull(InspectionSuppressions.suppress(F, w.files.get(F), find(w, MISSING_VERSION)));
        }
    }
    @Test
    void removingACommentNeverMergesTokens() {
        for (String gap : List.of("", " ")) {
            String code = V + "void main(){float/*noinspection GlslUnusedLocal*/" + gap + "temp;}";
            var change = InspectionSuppressions.remove(F, new Syntax(code), code.indexOf("Glsl"));
            assertEquals(V + "void main(){float temp;}", applied(code, change));
        }
    }
    @Test
    void missingVersionSuppressionLeavesLineNumbersIntact() {
        String code = "// shader\r\nvoid main(){int line=__LINE__;}\r\n";
        var w = graph(code);
        var op = InspectionSuppressions.suppress(F, w.files.get(F), find(w, MISSING_VERSION));
        var after = applied(code, op);
        var changed = graph(after);
        assertTrue(InspectionSuppressions.suppressed(changed.files.get(F), find(changed, MISSING_VERSION)));
        assertEquals(code.lines().count(), after.lines().count());
        assertEquals(
            code, applied(after, InspectionSuppressions.remove(F, new Syntax(after), after.indexOf("Glsl"))));
    }
    @Test
    void previousLineScopeAndLegacy() {
        for (String mid : List.of("\n", "\r\n", "\n\n", "\n#if 1\n", "\n// intervening\n")) {
            String code = V + "void main(){\n//noinspection GlslSupportAnalysis" + mid + "float unused=1/2;\n" +
                          (mid.contains("#if") ? "#endif\n" : "") + "}";
            var w = graph(code);
            var f = w.files.get(F);
            assertEquals(mid.equals("\n") || mid.equals("\r\n"),
                InspectionSuppressions.suppressed(f, find(w, UNUSED_LOCAL)));
            assertFalse(InspectionSuppressions.suppressed(f, find(w, INTEGER_DIVISION)));
        }
        var text = V + "#define A 1\n//noinspection OtherRule\n#define A 1\n";
        var w = graph(text);
        String after =
            applied(text, InspectionSuppressions.suppress(F, w.files.get(F), find(w, DUPLICATE_MACRO)));
        assertTrue(after.contains("OtherRule,GlslDuplicateMacro"));
        assertEquals(
            text, applied(after, InspectionSuppressions.remove(F, new Syntax(after), after.indexOf("Glsl"))));
    }
}
