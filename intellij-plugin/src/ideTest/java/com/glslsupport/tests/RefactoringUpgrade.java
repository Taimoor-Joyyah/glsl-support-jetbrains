package com.glslsupport.tests;

import com.glslsupport.ide.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import com.intellij.psi.search.searches.DefinitionsScopedSearch;
import com.intellij.refactoring.rename.RenameProcessor;
import java.nio.file.*;
import java.util.*;
import static com.glslsupport.tests.IdeSmoke.*;

final class RefactoringUpgrade {
    private static final String SOURCE = """
        #version 460 core
        void main() {
            float gain = 1.0;
            gl_Position = vec4(gain);
        #ifdef NIGHT
            gl_Position.x += gain;
        #endif
        }
        """;
    private static <T> T read(Project p, java.util.concurrent.Callable<T> action) {
        return ReadAction.nonBlocking(action).inSmartMode(p).withDocumentsCommitted(p).executeSynchronously();
    }
    private static void read(Project p, Runnable action) {
        read(p, () -> { action.run(); return true; });
    }
    private static PsiFile file(Project p, Path path, String text) throws Exception {
        Files.writeString(path, text);
        var v = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
        return read(p, () -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(v)));
    }
    private static void edit(Project p, PsiFile file, String text) {
        onEdt(() -> {
            WriteCommandAction.runWriteCommandAction(p, () -> {
                var manager = PsiDocumentManager.getInstance(p);
                var doc = Objects.requireNonNull(manager.getDocument(file));
                doc.setText(text);
                manager.commitDocument(doc);
            });
            return true;
        });
    }
    private static void reject(Runnable edit, String message) {
        try {
            edit.run();
            throw new AssertionError("Expected a blocked edit for " + message);
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null && !expected.getMessage().isBlank(), message);
        }
    }
    private static void link(Project p) {
        for (String name : List.of("EditDay", "EditNight")) {
            var input = read(p, () -> CompilerSupport.pipeline(p, name));
            var result = p.getService(CompilerSupport.class).analyze(input);
            check(result.success(), name + " failed " + result.log());
        }
    }
    private static void exercise(Project p, RefactoringEdits.Plan plan, String title) {
        check(plan.contexts().stream().anyMatch(s -> s.contains("EditDay"))
            && plan.contexts().stream().anyMatch(s -> s.contains("EditNight")), title + " includes both pipelines");
        onEdt(() -> { plan.apply(title); return true; });
        link(p);
        onEdt(() -> {
            var undo = UndoManager.getInstance(p);
            for (String step : List.of("apply", "undo", "redo", "restore")) {
                switch (step) {
                    case "undo", "restore" -> {
                        check(undo.isUndoAvailable(null), title + " has one global undo");
                        undo.undo(null);
                    }
                    case "redo" -> {
                        check(undo.isRedoAvailable(null), title + " has one global redo");
                        undo.redo(null);
                    }
                }
                // The IDE schedules PSI commits after ordinary undo. This test stays in one EDT callback.
                PsiDocumentManager.getInstance(p).commitAllDocuments();
                boolean forward = step.equals("apply") || step.equals("redo");
                for (var preview : plan.files()) {
                    var v = LocalFileSystem.getInstance().findFileByPath(preview.path());
                    var psi = Objects.requireNonNull(PsiManager.getInstance(p).findFile(v));
                    check(psi.getText().equals(forward ? preview.after() : preview.before()),
                        title + " " + step + " in " + preview.path() + " actual text\n" + psi.getText());
                }
            }
            return true;
        });
    }
    private static PsiElement declaration(PsiFile f, String name) {
        return Objects.requireNonNull(f.findElementAt(f.getText().indexOf(name))).getParent();
    }
    private static String hover(PsiFile file, int offset) {
        var docs = new EditorFeatures.Docs();
        var leaf = file.findElementAt(offset);
        var target = docs.getCustomDocumentationElement(null, file, leaf, offset);
        if (target == null) return "";
        var html = docs.generateDoc(target, leaf);
        check(html.equals(docs.getQuickNavigateInfo(target, leaf)), "quick navigation and hover agree");
        return html;
    }
    private static PsiFile existing(Project p, Path path) {
        var vf = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
        return read(p, () -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf)));
    }
    static String verifyShaderProject(Project p, Path root) throws Exception {
        String inspected = EngineInspections.verify(p, root);
        Path shaders = root.resolve("Engine/resources/shaders");
        var header = existing(p, shaders.resolve("common/Camera.glsl"));
        var plan = read(p, () -> RefactoringEdits.rename(declaration(header, "camera"), "sceneCamera"));
        int uses = 0;
        int changed = 0;
        try (var files = Files.walk(shaders)) {
            for (var path : files.filter(Files::isRegularFile).toList()) {
                var before = Files.readString(path).replace("\r\n","\n");
                var after = new StringBuilder(before);
                var code = new com.glslsupport.lang.Syntax(before).code;
                for (var token : code.reversed()) {
                    if (!token.text().equals("camera")) continue;
                    after.replace(token.start(), token.end(), "sceneCamera");
                    uses++;
                }
                if (before.contentEquals(after)) continue;
                changed++;
                var edit = plan.files().stream().filter(f -> Path.of(f.path()).equals(path)).findFirst();
                check(edit.isPresent() && edit.get().after().contentEquals(after), "all camera uses in " + path);
            }
        }
        check(changed == plan.files().size(), "only the camera users change");
        var compiler = p.getService(CompilerSupport.class);
        var pipelines = Settings.of(p).pipelines().keySet();
        check(!pipelines.isEmpty() && uses > 1, "engine fixtures and pipelines");
        var baseline = new HashMap<String, Boolean>();
        for (var name : pipelines)
            baseline.put(name, compiler.analyze(read(p, () -> CompilerSupport.pipeline(p, name))).success());
        onEdt(() -> { plan.apply("Rename GLSL Symbol"); return true; });
        for (var name : pipelines) {
            var result = compiler.analyze(read(p, () -> CompilerSupport.pipeline(p, name)));
            check(result.success() == baseline.get(name), name + " after rename " + result.log());
        }
        onEdt(() -> {
            UndoManager.getInstance(p).undo(null);
            var manager = PsiDocumentManager.getInstance(p);
            manager.commitAllDocuments();
            for (var f : plan.files()) {
                var file = LocalFileSystem.getInstance().findFileByPath(f.path());
                check(PsiManager.getInstance(p).findFile(file).getText().equals(f.before()), "undo " + f.path());
            }
            return true;
        });
        var cubemap = existing(p, shaders.resolve("Cubemap.frag"));
        var original = read(p, cubemap::getText);
        for (boolean inline : List.of(true, false)) {
            var edits = read(p, () -> inline ? RefactoringEdits.inline(cubemap, original.indexOf("dir =") + 3)
                : RefactoringEdits.extract(cubemap, original.indexOf("    vec3 dir"), original.indexOf("    vec3 result"),
                    "skyDirection"));
            var updated = edits.files().getFirst().after();
            check(inline ? !updated.contains("vec3 dir =") && updated.contains("vec3(normalize(fs_in.FragPos))")
                         : updated.contains("vec3 skyDirection()") && updated.contains("vec3 dir = skyDirection();"),
                "Cubemap preview " + updated);
            onEdt(() -> { edits.apply("Refactor Cubemap"); return true; });
            var compiled = compiler.analyze(read(p, () -> CompilerSupport.pipeline(p, "Skybox Pass")));
            check(compiled.success(), "Skybox after edits " + compiled.log());
            onEdt(() -> {
                UndoManager.getInstance(p).undo(null);
                PsiDocumentManager.getInstance(p).commitAllDocuments();
                check(cubemap.getText().equals(original), "Cubemap undo");
                return true;
            });
        }
        var geometry = existing(p, shaders.resolve("GeometryPass.vert"));
        var contexts = PipelineContexts.of(p);
        var values = new HashSet<String>();
        for (var choice : read(p, () -> contexts.matches(geometry))) {
            var value = choice.config().defines().get("MESH_VARIANT");
            if (value == null || !values.add(value)) continue;
            onEdt(() -> { contexts.select(geometry, choice); return true; });
            read(p, () -> {
                var doc = hover(geometry, geometry.getText().indexOf("MESH_VARIANT") + 2);
                check(doc.contains("#define MESH_VARIANT " + value) && doc.contains("<code>" + value + "</code>"), doc);
                var local = hover(geometry, geometry.getText().indexOf("== MESH_AUTO_INSTANCED") + 4);
                check(local.contains("GeometryPass.vert:8") && local.contains("<code>2</code>"), local);
            });
        }
        check(values.size() >= 2, "distinct MESH_VARIANT values " + values);
        return "PASS " + uses + " camera tokens, " + plan.files().size() + " files, " + pipelines.size()
            + " pipelines, " + Collections.frequency(baseline.values(), true) + " linked before and after, one undo, "
            + "Cubemap Inline and Extract re-linked and undone, MESH_VARIANT hover " + values + ", " + inspected + "\n";
    }
    static void verify(Project p, Path root) throws Exception {
        var shader = file(p, root.resolve("edits.vert"), SOURCE);
        var header = file(p, root.resolve("edits.glslh"), "const float strength = 0.5;\n");
        var settings = Settings.of(p);
        var previous = settings.getState();
        var config = new Settings.Data();
        config.imported = config.includesEnabled = true;
        for (String name : List.of("EditDay", "EditNight")) {
            var pipeline = new Settings.Pipeline();
            pipeline.name = name;
            pipeline.stages.add(new Settings.StageFile("VERTEX", "edits.vert", ""));
            if (name.equals("EditNight")) pipeline.definitions.put("NIGHT", "1");
            config.pipelineDefinitions.add(pipeline);
        }
        var contexts = PipelineContexts.of(p);
        var oldPins = contexts.getState();
        try {
            onEdt(() -> { settings.loadState(config); return true; });
            awaitProjectConfiguration(p);
            link(p);
            int gain = SOURCE.indexOf("gain");
            var inline = read(p, () -> RefactoringEdits.inline(shader, gain));
            check(inline.files().size() == 1 && inline.files().getFirst().after().equals(
                SOURCE.replace("float gain = 1.0;", "").replace("gain", "float(1.0)")), "both reads in Inline");
            exercise(p, inline, "Inline GLSL Local Variable");
            int at = SOURCE.indexOf("gain)");
            var extract = read(p, () -> RefactoringEdits.extract(shader, at, at + 4, "readGain"));
            check(extract.files().getFirst().after().contains("float readGain(in float gain)"),
                "generated GLSL signature");
            exercise(p, extract, "Extract GLSL Function");
            var math = SOURCE.replace("float gain = 1.0;", "float a = 1.0;\n    float gain = max(a * 2.0, 0.25);");
            edit(p, shader, math);
            exercise(p, read(p, () -> RefactoringEdits.inline(shader, math.indexOf("gain)") + 4)), "Inline math");
            exercise(p, read(p, () -> RefactoringEdits.extract(shader, math.indexOf("    float gain"),
                math.indexOf("    gl_Position"), "computeGain")), "Extract initializer");
            exercise(p, read(p, () -> RefactoringEdits.extract(shader, math.indexOf("    float a"),
                math.indexOf("    gl_Position"), "computeGain")), "Extract local calculations");
            edit(p, shader, SOURCE);
            var decl = read(p, () -> declaration(shader, "gain"));
            var localRename = read(p, () -> RefactoringEdits.rename(decl, "brightness"));
            check(localRename.files().getFirst().after().equals(SOURCE.replace("gain", "brightness")),
                "Rename preview includes both reads");
            onEdt(() -> { new RenameProcessor(p, decl, "brightness", false, false).run(); return true; });
            // Platform refactoring may finish in a later write action. Wait for the edit, then
            // check the whole file independently so a partial edit still fails immediately.
            await(() -> read(p, () -> !shader.getText().equals(SOURCE)), "platform Rename write");
            read(p, () -> check(shader.getText().equals(SOURCE.replace("gain", "brightness")),
                "platform Rename updates the Night-only use, actual text\n" + shader.getText()));
            link(p);

            // The header is unsaved, the consuming shader is closed and its only reference is pipeline-only.
            String use = "#version 460 core\n#include \"edits.glslh\"\nvoid main(){gl_Position=vec4(1.0);\n"
                + "#ifdef NIGHT\ngl_Position.x += strength;\n#endif\n}\n";
            edit(p, header, "const float strength = 0.75;\n");
            edit(p, shader, use);
            link(p);
            var rename = read(p, () -> RefactoringEdits.rename(declaration(header, "strength"), "power"));
            check(rename.files().size() == 2 && rename.files().stream().anyMatch(preview ->
                preview.after().equals(use.replace("strength", "power"))), "two-file rename preview");
            exercise(p, rename, "Rename GLSL Symbol");

            var changingUsers = read(p, () -> RefactoringEdits.rename(declaration(header, "strength"), "power"));
            file(p, root.resolve("new-user.vert"),
                "#version 460 core\n#include \"edits.glslh\"\nvoid main(){gl_Position = vec4(strength);}\n");
            onEdt(() -> {
                reject(() -> changingUsers.apply("new consumer"), "a new shader joined the project");
                check(header.getText().contains("strength"), "stale preview did not rename the declaration");
                return true;
            });
            var stale = read(p, () -> RefactoringEdits.rename(declaration(header, "strength"), "power"));
            onEdt(() -> {
                var off = new Settings.Data();
                off.imported = true;
                off.pipelineDefinitions.addAll(config.pipelineDefinitions);
                settings.loadState(off);
                try {
                    reject(() -> stale.apply("stale settings"), "includes disabled during preview");
                    check(header.getText().contains("strength") && shader.getText().equals(use),
                        "disabling includes cancels the entire preview");
                } finally {
                    settings.loadState(config);
                }
                return true;
            });
            var guarded = read(p, () -> RefactoringEdits.rename(declaration(header, "strength"), "power"));
            onEdt(() -> {
                var doc = Objects.requireNonNull(PsiDocumentManager.getInstance(p).getDocument(shader));
                doc.setReadOnly(true);
                try { reject(() -> guarded.apply("read only"), "read-only second file"); }
                finally { doc.setReadOnly(false); }
                check(header.getText().contains("strength") && shader.getText().equals(use),
                    "guarded operations left both files untouched");
                return true;
            });
            var switched = read(p, () -> RefactoringEdits.rename(declaration(header, "strength"), "power"));
            var nightContext = read(p, () -> contexts.matches(shader).stream()
                .filter(c -> c.pipeline().equals("EditNight")).findFirst().orElseThrow());
            onEdt(() -> {
                contexts.select(shader, nightContext);
                reject(() -> switched.apply("stale context"), "context changed during preview");
                contexts.select(shader, null);
                return true;
            });
            String dependent = SOURCE.replace("void main()", "#include \"edits.glslh\"\nvoid main()");
            edit(p, shader, dependent);
            var dependency = read(p, () -> RefactoringEdits.inline(shader, dependent.indexOf("gain")));
            edit(p, header, "const float strength = 0.25;\n");
            onEdt(() -> {
                reject(() -> dependency.apply("stale dependency"), "unsaved header changed during preview");
                check(shader.getText().equals(dependent), "stale dependency blocked writes");
                return true;
            });
            String conflicting = SOURCE.replace("float gain = 1.0;",
                "#ifdef NIGHT\nfloat gain = 0.5;\n#else\nfloat gain = 1.0;\n#endif");
            edit(p, shader, conflicting);
            read(p, () -> {
                reject(() -> RefactoringEdits.inline(shader, conflicting.indexOf("gain = 1.0")), "different binding");
                reject(() -> RefactoringEdits.rename(declaration(shader, "gain"), "power"), "ambiguous Rename");
                int useAt = conflicting.indexOf("gain)");
                reject(() -> RefactoringEdits.extract(shader, useAt, useAt + 4, "readGain"), "different Extract bindings");
                check(shader.getText().equals(conflicting), "conflicting binding left source unchanged");
            });
            String macro = SOURCE.replace("void main()", "#define READ_GAIN gain\nvoid main()")
                .replace("vec4(gain)", "vec4(READ_GAIN)");
            edit(p, shader, macro);
            read(p, () -> {
                reject(() -> RefactoringEdits.inline(shader, macro.indexOf("gain =")), "macro use");
                reject(() -> RefactoringEdits.rename(declaration(shader, "gain ="), "power"), "macro Rename");
            });
            String navigation = """
                #version 460 core
                #define TWICE(x) ((x) << 1)
                const int two = TWICE(1);
                float fn();
                #ifdef NIGHT
                struct Payload { float night; };
                float fn(){return 0.0;}
                #else
                struct Payload { float day; };
                float fn(){return 1.0;}
                #endif
                Payload payload;
                void main(){gl_Position=vec4(fn());}
                """;
            edit(p, shader, navigation);
            awaitProjectConfiguration(p);
            var choices = read(p, () -> contexts.matches(shader));
            check(choices.size() == 2, "two contexts available for navigation");
            for (var context : choices) {
                boolean night = context.pipeline().equals("EditNight");
                onEdt(() -> { contexts.select(shader, context); return true; });
                read(p, () -> {
                    var doc = hover(shader, navigation.indexOf("TWICE(1)") + 2);
                    check(doc.contains("#define TWICE(x)") && doc.contains("&lt;&lt;") && doc.contains("<b>2</b>"), doc);
                    var nightDoc = hover(shader, navigation.indexOf("NIGHT"));
                    check(night ? nightDoc.contains("#define NIGHT 1") && nightDoc.contains("EditNight") : nightDoc.isEmpty(),
                        context.label() + " macro hover " + nightDoc);
                    var types = new SymbolNavigation.Types().getSymbolTypeDeclarations(declaration(shader, "payload"));
                    int expected = night ? navigation.indexOf("Payload") : navigation.lastIndexOf("Payload {");
                    check(types != null && types.length == 1 && types[0].getTextOffset() == expected,
                        context.label() + " active type");
                    var defs = new ArrayList<PsiElement>();
                    new SymbolNavigation.Implementations().execute(
                        new DefinitionsScopedSearch.SearchParameters(declaration(shader, "fn")), defs::add);
                    check(defs.size() == 1 && defs.getFirst().getTextOffset() ==
                        navigation.indexOf(night ? "fn(){return 0" : "fn(){return 1"), context.label() + " implementation");
                });
            }
        } finally {
            onEdt(() -> { settings.loadState(previous); contexts.loadState(oldPins); return true; });
        }
    }
}
