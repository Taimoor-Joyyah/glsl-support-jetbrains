package com.glslsupport.tests;
import com.glslsupport.ide.GlslLanguage;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.*;
import com.intellij.openapi.vfs.*;
import com.intellij.platform.backend.observation.Observation;
import com.intellij.psi.*;
import com.intellij.psi.search.*;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.refactoring.rename.RenameProcessor;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import kotlin.Unit;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.BuildersKt;

public final class IdeSmoke implements ApplicationStarter {
    @Override
    public boolean isHeadless() {
        return !Boolean.getBoolean("glsl.test.docsWindow");
    }
    @Override
    public int getRequiredModality() {
        return ApplicationStarter.NOT_IN_EDT;
    }
    static void check(boolean ok, String msg) {
        if (!ok)
            throw new AssertionError(msg);
    }
    static <T> T onEdt(Supplier<T> action) {
        var result = new AtomicReference<T>();
        ApplicationManager.getApplication().invokeAndWait(() -> result.set(action.get()));
        return result.get();
    }
    static void await(BooleanSupplier condition, String description) throws InterruptedException {
        await(condition, description, 30);
    }
    static void await(BooleanSupplier condition, String description, int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean())
                return;
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for " + description);
    }
    static void awaitProjectConfiguration(Project project) throws InterruptedException {
        // Smart mode can precede a product's first asynchronous project-model import.
        BuildersKt.<Boolean>runBlocking(EmptyCoroutineContext.INSTANCE,
            (scope, continuation)
                -> Observation.INSTANCE.awaitConfiguration(project, message -> Unit.INSTANCE, continuation));
        DumbService.getInstance(project).waitForSmartMode();
    }
    @Override
    public void main(List<String> args) {
        Path result = Path.of(System.getProperty("glsl.test.result"));
        try {
            Path fixtures = Path.of(System.getProperty("glsl.test.khronos"));
            var cache = new com.glslsupport.reference.ReferenceLibrary(PathManager.getSystemDir().resolve("glsl-support/reference"),
                (uri, limit) -> Files.readAllBytes(fixtures.resolve(Path.of(uri.getPath()).getFileName())));
            for (var name : List.of("glGet", "glBindTexture", "glUniform", "glDrawArrays", "glPolygonOffsetClamp"))
                cache.get(cache.filename(name));
            Path root = Path.of(System.getenv("GLSL_TEST_PROJECT"));
            Project p = Objects.requireNonNull(ProjectUtil.openOrImport(root));
            var fs = LocalFileSystem.getInstance();
            var h = fs.refreshAndFindFileByNioFile(root.resolve("common.glslh"));
            var main = fs.refreshAndFindFileByNioFile(root.resolve("scene.vert"));
            awaitProjectConfiguration(p);
            if (Boolean.getBoolean("glsl.test.shaderProject")) {
                Files.writeString(result, RefactoringUpgrade.verifyShaderProject(p, root));
                exitIde(0);
                return;
            }
            String upgrade = System.getProperty("glsl.test.upgrade");
            if (upgrade != null) {
                if (Boolean.getBoolean("glsl.test.inspectionUpgrade"))
                    IncludeUpgrade.inspections(p, root, upgrade);
                else IncludeUpgrade.restart(p, root, upgrade);
                Files.writeString(result, "PASS " + upgrade + " settings and native compiler\n");
                exitIde(0);
                return;
            }
            IncludeUpgrade.verify(p, root);
            if (!isHeadless()) {
                ApplicationManager.getApplication().invokeAndWait(() -> EditorUpgrade.settingsTree(p));
                CodeStylePreview.live(p);
                InspectionActions.verify(p, root);
                EditorUpgrade.variantShortcut(p, root);
                RefactoringWindow.verify(p, root);
                ReferenceWindow.verify(p, root, true);
                String feedback = EditorUpgrade.liveSwizzle(p, root);
                PipelineEditing.verify(p, root, true);
                Files.writeString(result,
                    "PASS GLSL settings pages, live code style preview, variant shortcut, competing inspection fixes with undo and redo, "
                        + "Inline and Extract Method previews, macro documentation, OpenGL Docs tool window, "
                        + "manual search, rendered Chromium pages, pinned results and "
                        + "editor tracking, live swizzle correction, visible pipeline selector, declarative argument hints, "
                        + "batch validation, trace comparison and byte-for-byte SPIR-V export\n" + feedback + "\n");
                exitIde(0);
                return;
            }
            awaitProjectConfiguration(p);
            var target = DumbService.getInstance(p).runReadActionInSmartMode((com.intellij.openapi.util.Computable<GlslLanguage.Named>) () -> {
                var header = Objects.requireNonNull(PsiManager.getInstance(p).findFile(h));
                var shader = Objects.requireNonNull(PsiManager.getInstance(p).findFile(main));
                check(header instanceof GlslLanguage.File, "GLSL file type");
                var leaf = header.findElementAt(header.getText().indexOf("value"));
                var decl = (GlslLanguage.Named) leaf.getParent();
                var ref = shader.findReferenceAt(shader.getText().lastIndexOf("value"));
                check(ref != null && ref.resolve() == decl, "resolve unsaved/closed include reference");
                var found = StubIndex.getElements(GlslLanguage.SymbolIndex.KEY, "value", p,
                    GlobalSearchScope.projectScope(p), GlslLanguage.Named.class);
                check(!found.isEmpty(), "Go to Symbol index");
                check(ReferencesSearch.search(decl).findAll().size() == 1, "Find Usages");
                return decl;
            });
            ApplicationManager.getApplication().invokeAndWait(
                () -> new RenameProcessor(p, target, "gain", false, false).run());
            await(() -> ReadAction.compute(() -> {
                var header = PsiManager.getInstance(p).findFile(h);
                var shader = PsiManager.getInstance(p).findFile(main);
                return header.getText().contains("gain") && shader.getText().contains("gain");
            }), "completion of multi-file Rename");
            RefactoringUpgrade.verify(p, root);
            Features.verify(p, root);
            EditorUpgrade.verify(p, root);
            ReferenceWindow.verify(p, root, false);
            PipelineEditing.verify(p, root, false);
            Files.writeString(result,
                "PASS project isolation, include toggles, Auto stages, diagnostic actions, Day/Night refactoring, "
                    + "preview invalidation, undo/redo, file type, include navigation, symbol index, Find Usages, project Rename, native DLL, "
                    + "SPIR-V, source map, block and struct layout, pipeline link, variants, gated search, "
                    + "folding, "
                    + "structure, documentation, colors, actions, settings, header template, IDE formatting, "
                    + "semantic palette, inspection profiles and ranges, live swizzles, repeated color edits, cross-language references and "
                    + "pipeline XML, manual reference search, rendered Swing pages, pipeline contexts, clickable batch validation, trace comparison and export action\n");
            exitIde(0);
        } catch (Throwable t) {
            try {
                var text = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(text));
                Files.writeString(result, text.toString());
            } catch (Exception ignored) {
            }
            exitIde(1);
        }
    }
    // System.exit can disconnect the VFS while an editor pass still holds PSI.
    // Let the platform close projects and cancel the passes in both modes.
    private static void exitIde(int code) {
        var app = ApplicationManager.getApplication();
        app.invokeLater(() -> app.exit(true, true, false, code), ModalityState.nonModal());
    }
}
