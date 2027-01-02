package com.glslsupport.lang;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class ShaderContextTest {
    private static final String FILE = "src/main.vert";
    private static final ShaderConfig.Effective CONFIG =
        new ShaderConfig.Effective(ShaderConfig.Stage.VERTEX, 0, 0, "core", Map.of());

    @Test void creatingTheFirstMissingHeaderRequiresAProvenContext() {
        var main = new Syntax("#if 0\n#include \"inactive.glslh\"\n#endif\n"
            + "#include \"first.glslh\"\n#include \"second.glslh\"\n");
        var files = new HashMap<>(Map.of(FILE, main));
        for (boolean enabled : List.of(false, true)) {
            var w = new Workspace(files, List.of(), CONFIG, FILE, enabled);
            assertFalse(w.canCreateInclude(FILE, main.includes.get(0)));
            assertEquals(enabled, w.canCreateInclude(FILE, main.includes.get(1)));
            assertFalse(w.canCreateInclude(FILE, main.includes.get(2)));
            assertFalse(w.certain(FILE, 0));
        }
        files.put("src/first.glslh", new Syntax(Editing.header("first.glslh")));
        var repaired = new Workspace(files, List.of(), CONFIG, FILE, true);
        assertFalse(repaired.canCreateInclude(FILE, main.includes.get(1)));
        assertTrue(repaired.canCreateInclude(FILE, main.includes.get(2)));
        for (var preamble : List.of("#extension all : disable\n", "#if BROKEN(\n#endif\n")) {
            var f = new Syntax(preamble + "#include \"x.glslh\"\n");
            var blocked = new Workspace(Map.of(FILE, f), List.of(), CONFIG, FILE, true);
            assertFalse(blocked.canCreateInclude(FILE, f.includes.getFirst()));
        }
    }
    @Test void includesMustBeExplicitAndUseTheRightSearchOrder() {
        String source = """
            #extension GL_GOOGLE_include_directive : require
            #if 0
            #include "missing.glslh"
            #endif
            #include "a.glslh"
            #include <b.glslh>
            void main(){ localName; firstName; }
            """;
        var shader = new Syntax(source);
        var files = Map.of(FILE, shader, "src/a.glslh", new Syntax("float localName;"),
            "first/a.glslh", new Syntax("float shadowed;"), "src/b.glslh", new Syntax("float wrong;"),
            "first/b.glslh", new Syntax("float firstName;"), "second/b.glslh", new Syntax("float lastName;"));
        var roots = List.of("first", "second");
        var off = new Workspace(files, roots, CONFIG, FILE);
        assertFalse(off.includesEnabled());
        assertEquals(List.of(FILE), off.visible(FILE));
        assertEquals(Set.of(FILE), off.inputPaths());
        assertNull(off.include(FILE, shader.includes.get(1)));
        assertTrue(off.resolve(FILE, source.indexOf("localName")).isEmpty());
        assertFalse(off.certain(FILE, source.indexOf("localName")));
        var on = new Workspace(files, roots, CONFIG, FILE, true);
        assertEquals(List.of("src", "first", "second"), Workspace.includeDirectories(FILE, false, roots));
        assertEquals(roots, Workspace.includeDirectories(FILE, true, roots));
        assertEquals(List.of(FILE, "src/a.glslh", "first/b.glslh"), on.visible(FILE));
        assertNull(on.include(FILE, shader.includes.get(0)));
        assertEquals("first/b.glslh", on.include(FILE, shader.includes.get(2)));
        assertTrue(on.certain(FILE, source.indexOf("firstName")));
        assertEquals("src/a.glslh", on.resolve(FILE, source.indexOf("localName")).getFirst().file());
        assertEquals("first/b.glslh", on.resolve(FILE, source.indexOf("firstName")).getFirst().file());
    }

    @Test void sourceCanRestrictExtensionAndMissingCandidatesAreWatched() {
        String source = """
            #extension GL_GOOGLE_include_directive : disable
            #include "a.glslh"
            #extension GL_GOOGLE_include_directive : enable
            #include "b.glslh"
            """;
        var shader = new Syntax(source);
        var files = Map.of(FILE, shader, "lib/a.glslh", new Syntax("float a;"),
            "lib/b.glslh", new Syntax("float b;"));
        var w = new Workspace(files, List.of("lib"), CONFIG, FILE, true);
        assertEquals(List.of(FILE, "lib/b.glslh"), w.visible(FILE));
        assertNull(w.include(FILE, shader.includes.getFirst()));
        assertTrue(w.inputPaths().contains("src/b.glslh"));
    }

    @Test void versionAndProfileComeFromRootOrOverride() {
        String check = """
            #if GL_GOOGLE_include_directive && GL_GOOGLE_cpp_style_line_directive
            float capable;
            #endif
            #if __VERSION__ == 110 && !defined(GL_core_profile)
            float legacy;
            #endif
            #if __VERSION__ == 460 && GL_core_profile && GL_compatibility_profile && GL_VERTEX_SHADER
            float desktop;
            #endif
            #if __VERSION__ == 310 && GL_ES && VULKAN == 100 && !defined(GL_core_profile)
            float mobile;
            #endif
            """;
        String compatibility = "/* #version 100 */\n// comment\n# version 460 compatibility\n" + check;
        var es = new ShaderConfig.Effective(ShaderConfig.Stage.FRAGMENT, 12, 310, "es", Map.of());
        for (var config : List.of(CONFIG, es)) {
            for (String source : List.of(check, compatibility)) {
                var w = new Workspace(Map.of(FILE, new Syntax(source)), List.of(), config, FILE);
                assertTrue(w.active(FILE, source.indexOf("capable")));
                assertEquals(config == CONFIG && source.equals(check), w.active(FILE, source.indexOf("legacy")));
                assertEquals(config == CONFIG && source.equals(compatibility),
                    w.active(FILE, source.indexOf("desktop")));
                assertEquals(config == es, w.active(FILE, source.indexOf("mobile")));
            }
        }
    }

    @Test void unknownBranchesNeverAuthorizeEditsAndInactiveReferencesDoNotResolve() {
        String source = "void main(){ float gain=1.;\n#if BROKEN(\ngain;\n#endif\ngain; }";
        var w = EditorTest.workspace(source);
        int at = source.indexOf("gain");
        assertFalse(w.certain("main.vert", at));
        var local = w.resolve("main.vert", at).getFirst();
        assertThrows(IllegalArgumentException.class, () -> Editing.inline(w, local));
        assertThrows(IllegalArgumentException.class, () -> Editing.rename(w, local, "strength"));
        String inactive = "#if 0\nfloat hidden;\n#endif\nfloat value;\n#if 0\nvoid f(){ value; }\n#endif";
        var alternative = EditorTest.workspace(inactive);
        assertTrue(alternative.resolve("main.vert", inactive.indexOf("hidden")).isEmpty());
        assertTrue(alternative.resolve("main.vert", inactive.lastIndexOf("value")).isEmpty());
    }

    @Test void macroOnlyReadsPreventUnsafeEdits() {
        String code = "void main(){ float gain=1.; gl_Position=vec4(READ_GAIN); }";
        for (String source : List.of(code, "#define READ_GAIN gain\n" + code,
                "#define CAT(a,b) a ## b\n#define READ_GAIN CAT(ga,in)\n" + code)) {
            var w = new Workspace(Map.of(FILE, new Syntax(source)), List.of(),
                source.equals(code) ? Map.of("READ_GAIN", "gain") : Map.of(), FILE);
            assertTrue(w.mayExpand("gain"));
            assertEquals(List.of(Editing.Rule.MISSING_VERSION),
                Editing.inspect(w, FILE).stream().map(Editing.Finding::rule).toList());
            var local = w.resolve(FILE, source.indexOf("gain=")).getFirst();
            assertThrows(IllegalArgumentException.class, () -> Editing.inline(w, local));
            assertThrows(IllegalArgumentException.class, () -> Editing.rename(w, local, "strength"));
        }
    }

    @Test void extensionStateFollowsHeadersAndCannotEnableProjectAccess() {
        String source = """
            #include "switch.glslh"
            #include "off.glslh"
            #extension GL_ARB_shading_language_include : enable
            #include "arb.glslh"
            #extension all : disable
            #include "off.glslh"
            """;
        var shader = new Syntax(source);
        var files = Map.of(FILE, shader,
            "src/switch.glslh", new Syntax("#extension GL_GOOGLE_include_directive : disable\n"),
            "src/off.glslh", new Syntax("float unavailable;"), "src/arb.glslh", new Syntax("float available;"));
        for (boolean enabled : List.of(true, false)) {
            var w = new Workspace(files, List.of(), CONFIG, FILE, enabled);
            assertEquals(enabled, w.includesAllowed(FILE, shader.includes.get(0).start()));
            assertFalse(w.includesAllowed(FILE, shader.includes.get(1).start()));
            assertEquals(enabled, w.includesAllowed(FILE, shader.includes.get(2).start()));
            assertFalse(w.includesAllowed(FILE, shader.includes.get(3).start()));
            assertEquals(enabled, w.visible(FILE).contains("src/arb.glslh"));
            assertFalse(w.visible(FILE).contains("src/off.glslh"));
        }
    }

    @Test void inlineRejectsIncompleteOrWritableLocals() {
        for (String body : List.of("float n=;", "float n=1.+;", "float n=(1.;", "float n=1.; (n) += 1.;",
                "for(int n=1; n<4;) break;", "float n=1.; writeValue(n);")) {
            var source = "void main(){" + body + "}";
            var w = EditorTest.workspace(source);
            var target = w.resolve("main.vert", source.indexOf("n=")).getFirst();
            assertThrows(IllegalArgumentException.class, () -> Editing.inline(w, target), body);
        }
    }

    @Test void extractProtectsLvaluesAndBindings() {
        for (String body : List.of("n = 1.;", "writeValue(n);", "(n) += 1.;", "n++;")) {
            var source = "void main(){ float n = 0.; " + body + " }";
            var w = EditorTest.workspace(source);
            int at = source.lastIndexOf('n');
            assertThrows(IllegalArgumentException.class,
                () -> Editing.extract(w, "main.vert", at, at + 1, "calc"), body);
        }
        String code = "float calc(); void main(){ float n=1.; gl_Position=vec4(n); }";
        int at = code.indexOf("n);");
        var w = EditorTest.workspace(code);
        assertThrows(IllegalArgumentException.class, () -> Editing.extract(w, "main.vert", at, at + 1, "calc"));
        var changes = Editing.extract(w, "main.vert", at, at + 1, "readGain");
        assertEquals("readGain(n)", changes.getFirst().text());
        assertTrue(changes.getLast().text().contains("float readGain(in float n)"));
    }

    @Test void onlyAUniqueActiveDefinitionMatchesAPrototype() {
        String code = """
            float shade();
            float shade(){return 1.;}
            #ifdef DUPLICATE
            float shade(){return 2.;}
            #endif
            void main(){gl_Position=vec4(shade());}
            """;
        var f = new Syntax(code);
        for (boolean duplicate : List.of(false, true)) {
            var w = new Workspace(Map.of(FILE, f), List.of(), duplicate ? Map.of("DUPLICATE", "1") : Map.of());
            var declaration = new Workspace.Location(FILE, f.named("shade").get(0));
            var definition = new Workspace.Location(FILE, f.named("shade").get(1));
            assertEquals(!duplicate, w.equivalent(declaration, definition));
            if (duplicate) {
                assertFalse(w.equivalent(definition, new Workspace.Location(FILE, f.named("shade").get(2))));
                assertThrows(IllegalArgumentException.class, () -> Editing.rename(w, definition, "lighting"));
            } else assertEquals(3, Editing.rename(w, definition, "lighting").size());
        }
    }

    @Test void preprocessingUsesCompilerIntegerWidthAndShiftRules() {
        String source = """
            #if (2147483647 + 1 < 0) && (1 << 32) == 0 && (-1 >> 33) == -1 && ((1 << 31) / -1 == 0)
            float chosen;
            #else
            float alternative;
            #endif
            """;
        var graph = EditorTest.workspace(source);
        assertTrue(graph.certain("main.vert", source.indexOf("chosen")));
        assertTrue(graph.active("main.vert", source.indexOf("chosen")));
        assertFalse(graph.active("main.vert", source.indexOf("alternative")));
    }
}
