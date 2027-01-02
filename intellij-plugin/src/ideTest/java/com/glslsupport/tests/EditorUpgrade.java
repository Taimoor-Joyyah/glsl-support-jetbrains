package com.glslsupport.tests;

import static com.glslsupport.tests.IdeSmoke.check;

import com.glslsupport.bridge.NativeCompiler;
import com.glslsupport.ide.*;
import com.glslsupport.lang.ShaderConfig;
import com.intellij.codeInsight.daemon.impl.AnnotationHolderImpl;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx;
import com.intellij.lang.annotation.AnnotationSession;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.application.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.editor.colors.*;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.*;
import com.intellij.util.xmlb.XmlSerializer;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;

final class EditorUpgrade {
    static void variantShortcut(Project project, Path root) throws Exception {
        var shader = Objects.requireNonNull(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve("format.frag")));
        var window = IdeSmoke.onEdt(() -> Objects.requireNonNull(
            com.intellij.openapi.wm.ToolWindowManager.getInstance(project).getToolWindow("Shader Variants")));
        String before = IdeSmoke.onEdt(() -> {
            var file = Objects.requireNonNull(PsiManager.getInstance(project).findFile(shader));
            var holder = new com.intellij.codeInspection.ProblemsHolder(
                com.intellij.codeInspection.InspectionManager.getInstance(project), file, true);
            new Inspections.MissingVersion().buildVisitor(holder, true).visitFile(file);
            var problem = holder.getResults().getFirst();
            var configure = Arrays.stream(problem.getFixes())
                .filter(f -> f.getFamilyName().equals("Configure variant version…")).findFirst().orElseThrow();
            check(!Settings.of(project).getState().files.containsKey("format.frag"), "unconfigured shader");
            String text = file.getText();
            ((com.intellij.codeInspection.LocalQuickFix)configure).applyFix(project, problem);
            return text;
        });
        IdeSmoke.await(() -> IdeSmoke.onEdt(() -> {
            var selected = window.getContentManager().getSelectedContent();
            if (!window.isVisible() || selected == null) return false;
            var panel = selected.getComponent();
            return Arrays.asList(FileEditorManager.getInstance(project).getSelectedFiles()).contains(shader)
                && children(panel, JLabel.class).stream().anyMatch(l -> "format.frag".equals(l.getText()))
                && !children(panel, JSpinner.class).isEmpty();
        }), "missing-version fix opens Shader Variants for the affected file");
        ApplicationManager.getApplication().invokeAndWait(() -> {
            check(!Settings.of(project).getState().files.containsKey("format.frag"),
                "viewing the version field must not persist a default variant");
            check(before.equals(Objects.requireNonNull(PsiManager.getInstance(project).findFile(shader)).getText()),
                "opening variant settings must not modify source");
            window.hide(null);
        });
    }

    static String liveSwizzle(Project project, Path root) throws Exception {
        var vf = Objects.requireNonNull(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve("swizzle.vert")));
        var editor = IdeSmoke.onEdt(()
                                        -> FileEditorManager.getInstance(project).openTextEditor(
                                            new OpenFileDescriptor(project, vf), true));
        var document = Objects.requireNonNull(editor).getDocument();
        int component = document.getText().indexOf(".xyl") + 3;
        check(component >= 3, "test shader contains currentClip.xyl");
        var expected = new TextRange(component, component + 1);
        java.util.function.BooleanSupplier underlined =
            () -> expected.equals(displayedSwizzleError(project, document));
        int delay = Settings.of(project).getState().validationDelaySeconds;
        String original = observeSwizzle(project, document, component, underlined);
        try {
            setValidationDelay(project, 0);
            return "Validation delay " + delay + " s: " + original + "\nAfter each edit: "
                + observeSwizzle(project, document, component, underlined);
        } finally {
            setValidationDelay(project, delay);
        }
    }
    private static void setValidationDelay(Project project, int seconds) {
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var page = new SettingsUI.Editor(project);
            try {
                var delay = children(page.createComponent(), JComboBox.class).stream()
                    .filter(box -> "After each edit".equals(box.getItemAt(0))).findFirst().orElseThrow();
                delay.setSelectedItem(seconds == 0 ? "After each edit" : seconds + " seconds");
                page.apply();
                check(Settings.of(project).getState().validationDelaySeconds == seconds, "applied validation delay");
            } catch (com.intellij.openapi.options.ConfigurationException ex) {
                throw new AssertionError(ex);
            } finally {
                page.disposeUIResources();
            }
        });
    }
    private static String observeSwizzle(Project project, Document document, int component,
                                         java.util.function.BooleanSupplier underlined) throws InterruptedException {
        IdeSmoke.await(underlined, "glslang error on the l in the displayed shader");
        var app = ApplicationManager.getApplication();
        long removed = System.nanoTime();
        app.invokeAndWait(()
                              -> WriteCommandAction.runWriteCommandAction(
                                  project, () -> document.deleteString(component, component + 1)));
        IdeSmoke.await(
            () -> displayedSwizzleError(project, document) == null, "swizzle error to clear after removing l");
        long restored = System.nanoTime();
        app.invokeAndWait(
            () -> WriteCommandAction.runWriteCommandAction(project, () -> document.insertString(component, "l")));
        IdeSmoke.await(underlined, "swizzle error to return after typing l without saving");
        long displayed = System.nanoTime();
        // Observation only. These include the platform's daemon delay and test polling interval.
        return "Displayed swizzle diagnostic cleared in " + (restored - removed) / 1_000_000
            + " ms and returned in " + (displayed - restored) / 1_000_000 + " ms";
    }
    private static TextRange displayedSwizzleError(Project project, Document document) {
        return ReadAction.compute(() -> {
            var found = new AtomicReference<TextRange>();
            DaemonCodeAnalyzerEx.processHighlights(
                document, project, HighlightSeverity.ERROR, 0, document.getTextLength(), info -> {
                    if (!Objects.toString(info.getDescription(), "").contains("unknown swizzle selection"))
                        return true;
                    found.set(new TextRange(info.getActualStartOffset(), info.getActualEndOffset()));
                    return false;
                });
            return found.get();
        });
    }
    static void verify(Project p, Path root) throws Exception {
        highlighting(p);
        inspectionRanges(p);
        diagnosticRepairs(p, root);
        guardedHeader(p, root);
        chooseHeader(p, root);
        InspectionActions.verify(p, root);
        macroCleanup(p, root);
        check(com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(
                  "GlslSupport.OpenReference") != null,
            "Open OpenGL Reference action");
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var file = PsiManager.getInstance(p).findFile(Objects.requireNonNull(
                LocalFileSystem.getInstance().findFileByNioFile(root.resolve("format.frag"))));
            var holder = new com.intellij.codeInspection.ProblemsHolder(
                com.intellij.codeInspection.InspectionManager.getInstance(p), file, true);
            new Inspections.MissingVersion().buildVisitor(holder, true).visitFile(file);
            var problem = holder.getResults()
                              .stream()
                              .filter(d -> d.getDescriptionTemplate().contains("#version"))
                              .findFirst()
                              .orElseThrow();
            check(Arrays.stream(problem.getFixes()).anyMatch(f -> f.getFamilyName().equals("Configure variant version…")),
                "variant configuration action");
            var fix = Arrays.stream(problem.getFixes())
                          .filter(q -> q.getFamilyName().equals("Add #version 460 core"))
                          .findFirst()
                          .orElseThrow(()
                                           -> new AssertionError("Missing version actions: " +
                                                                 Arrays.toString(problem.getFixes())));
            var local = (com.intellij.codeInspection.LocalQuickFix)fix;
            String original = file.getText();
            var copy =
                com.intellij.codeInsight.intention.preview.IntentionPreviewUtils.obtainCopyForPreview(file);
            var preview = local.generatePreview(p, problem.getDescriptorForPreview(copy));
            check(preview == com.intellij.codeInsight.intention.preview.IntentionPreviewInfo.DIFF &&
                      original.equals(file.getText()) && copy.getText().startsWith("#version 460 core"),
                "isolated version preview");
            local.applyFix(p, problem);
            check(file.getText().equals(copy.getText()), "applied version equals preview");
            var undo = com.intellij.openapi.command.undo.UndoManager.getInstance(p);
            check(undo.isUndoAvailable(null), "inspection repair has an undo");
            undo.undo(null);
            PsiDocumentManager.getInstance(p).commitAllDocuments();
            check(file.getText().equals(original), "restore source on undo");
            undo.redo(null);
            PsiDocumentManager.getInstance(p).commitAllDocuments();
            check(file.getText().equals(copy.getText()), "restore exact preview on redo");
            local.applyFix(p, problem);
            check(file.getText().equals(copy.getText()), "stale repair must not run twice");
        });
        ApplicationManager.getApplication().invokeAndWait(() -> settingsTree(p));
        configuration(p, root);
        var fs = LocalFileSystem.getInstance();
        for (String path : List.of("calls.cpp", "calls.py")) {
            var vf = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve(path)));
            ReadAction.run(() -> {
                var psi = PsiManager.getInstance(p).findFile(vf);
                String text = psi.getText();
                int a = text.indexOf(path.endsWith("cpp") ? "glad_glDrawArrays" : "GL.glBindTexture");
                String label = path.endsWith("cpp") ? "glad_glDrawArrays" : "GL.glBindTexture",
                       expected = path.endsWith("cpp") ? "glDrawArrays" : "glBindTexture";
                check(Objects.equals(
                          ReferenceDocs.editorSymbol(psi, text, text.length(), a, a + label.length()), expected),
                    "selected API in " + path);
                check(
                    Objects.equals(ReferenceDocs.editorSymbol(psi, text, a + label.length() - 2, 0, 0), expected),
                    "caret API in " + path);
                check(ReferenceDocs.editorSymbol(psi, text, text.length(), 0, text.length()) == null,
                    "unrelated selection in " + path);
            });
        }
        var v = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("swizzle.vert")));
        var file = ReadAction.compute(() -> PsiManager.getInstance(p).findFile(v));
        var edt = ApplicationManager.getApplication();
        var manager = PsiDocumentManager.getInstance(p);
        var editor = new AtomicReference<Editor>();
        edt.invokeAndWait(()
                              -> editor.set(FileEditorManager.getInstance(p).openTextEditor(
                                  new OpenFileDescriptor(p, v), false)));
        check(editor.get() != null, "open shader in text editor");
        var doc = editor.get().getDocument();
        var annotator = new Diagnostics();
        var bad = ReadAction.compute(() -> annotator.collectInformation(file, editor.get(), true));
        var report = annotator.doAnnotate(bad);
        check(report != null
                && report.issues().stream().anyMatch(i
                    -> i.message().contains("unknown swizzle selection")
                        && i.start() == doc.getText().indexOf(".xyl") + 3 && i.end() == i.start() + 1),
            "native swizzle range " + report);
        edt.invokeAndWait(() -> WriteCommandAction.runWriteCommandAction(p, () -> {
            int at = doc.getText().indexOf(".xyl") + 3;
            doc.deleteString(at, at + 1);
            manager.commitDocument(doc);
        }));
        check(ReadAction.compute(() -> annotator.collectInformation(file, editor.get(), true)) == null,
            "live edit debounce");
        long limit = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        Diagnostics.Input next = null;
        while (next == null && System.nanoTime() < limit) {
            Thread.sleep(100);
            next = ReadAction.compute(() -> annotator.collectInformation(file, editor.get(), true));
        }
        check(next != null && annotator.doAnnotate(next).issues().isEmpty(),
            "corrected unsaved swizzle revalidated");
        edt.invokeAndWait(() -> FileEditorManager.getInstance(p).closeFile(v));
        var headerV = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("swizzle.glslh")));
        var ownerV = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("header-owner.frag")));
        ReadAction.run(() -> {
            var owner = PsiManager.getInstance(p).findFile(ownerV);
            var header = PsiManager.getInstance(p).findFile(headerV);
            check(annotator.collectInformation(owner) != null, "register header translation unit");
            var headerReport = annotator.doAnnotate(annotator.collectInformation(header));
            check(headerReport != null
                    && headerReport.issues().stream().anyMatch(
                        i -> i.message().contains("swizzle") && i.start() == header.getText().indexOf(".z") + 1),
                "native error highlighted in included header " + headerReport);
        });
        var colorFile = Objects.requireNonNull(fs.findFileByNioFile(root.resolve("tools.vert")));
        edt.invokeAndWait(() -> {
            var psi = PsiManager.getInstance(p).findFile(colorFile);
            var document = Objects.requireNonNull(manager.getDocument(psi));
            var picker = new Calls.Colors();
            String initial = document.getText();
            int at = initial.indexOf("vec3(0.1");
            int close = initial.indexOf(')', at);
            var anchor = psi.findElementAt(at).getParent();
            check(picker.getColorFrom(anchor) != null, "initial picker value");
            for (int i = 0; i < 24; i++) {
                var chosen = new Color(i * 9, 255 - i * 10, i * 11);
                picker.setColorTo(anchor, chosen);
                if (i % 3 == 0)
                    manager.commitDocument(document);
                String live = document.getText();
                check(
                    live.startsWith(initial.substring(0, at) + "vec3(") && live.endsWith(initial.substring(close)),
                    "color drag preserved surrounding source");
                check(chosen.equals(picker.getColorFrom(anchor)), "color drag round trip " + i);
            }
        });
    }
    private static void macroCleanup(Project p, Path root) {
        var files = new ArrayList<PsiFile>();
        for (var name : List.of("cleanup-one.frag", "cleanup-two.frag")) {
            var vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(name));
            files.add(ReadAction.compute(() -> PsiManager.getInstance(p).findFile(Objects.requireNonNull(vf))));
        }
        var descriptors = ReadAction.compute(() -> {
            var selected = new ArrayList<com.intellij.codeInspection.ProblemDescriptor>();
            for (var file : files) {
                var holder = new com.intellij.codeInspection.ProblemsHolder(
                    com.intellij.codeInspection.InspectionManager.getInstance(p), file, false);
                new Inspections.DuplicateMacro().buildVisitor(holder, false).visitFile(file);
                var fixes = holder.getResults().stream().filter(d -> d.getFixes() != null
                    && Arrays.stream(d.getFixes()).anyMatch(fix -> fix instanceof MacroCleanup)).toList();
                check(fixes.size() == 2, "only the two identical definitions are batch safe");
                selected.addAll(fixes);
            }
            selected.add(selected.getFirst());
            return selected.toArray(com.intellij.codeInspection.ProblemDescriptor[]::new);
        });
        var plan = MacroCleanup.prepare(descriptors);
        check(plan.files().size() == 2, "one preview per file");
        var manager = PsiDocumentManager.getInstance(p);
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var docs = files.stream().map(manager::getDocument).toList();
            for (int i = 0; i < docs.size(); i++) {
                var preview = plan.files().get(i);
                check(preview.before().equals(docs.get(i).getText())
                    && preview.after().equals(preview.before().replace(
                        "#define QUALITY 1\n#define QUALITY 1\n#define QUALITY 1", "#define QUALITY 1\n\n")),
                    "deduplicated batch preserves line numbers, comments and originals");
            }
            docs.getLast().setReadOnly(true);
            try {
                plan.apply("Read-only GLSL cleanup");
                throw new AssertionError("read-only file accepted");
            } catch (IllegalArgumentException expected) {
                check(docs.getFirst().getText().equals(plan.files().getFirst().before()), "no partial cleanup");
            } finally {
                docs.getLast().setReadOnly(false);
            }
            plan.apply("Clean up GLSL macros");
            for (int i = 0; i < docs.size(); i++)
                check(docs.get(i).getText().equals(plan.files().get(i).after()), "batch matches preview");
            var undo = com.intellij.openapi.command.undo.UndoManager.getInstance(p);
            undo.undo(null);
            manager.commitAllDocuments();
            for (int i = 0; i < docs.size(); i++)
                check(docs.get(i).getText().equals(plan.files().get(i).before()), "one undo restores both shaders");
        });
        try {
            MacroCleanup.prepare(descriptors);
            throw new AssertionError("stale cleanup descriptors accepted after undo");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null, "stale cleanup has an explanation");
        }
    }
    private static void guardedHeader(Project p, Path root) {
        var fs = LocalFileSystem.getInstance();
        var vf = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-create.frag")));
        var unsafe = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-unsafe.frag")));
        var target = root.resolve("fresh/guarded.glslh");
        var collision = root.resolve("collision.glslh");
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var file = Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf));
            String text = file.getText();
            try {
                var traversal = Objects.requireNonNull(PsiManager.getInstance(p).findFile(unsafe));
                HeaderCreation.prepare(traversal, traversal.getText().indexOf("outside"));
                throw new AssertionError("traversal accepted");
            } catch (IllegalArgumentException expected) {
                check(!java.nio.file.Files.exists(target), "reject traversal without creating a file");
            }
            var plan = HeaderCreation.prepare(file, text.indexOf("guarded"));
            var preview = plan.files().getFirst();
            check(preview.after().startsWith("#ifndef ") && preview.before().isEmpty()
                && !java.nio.file.Files.exists(target), "guarded header preview has no side effects");
            plan.apply("Create guarded header");
            var undo = com.intellij.openapi.command.undo.UndoManager.getInstance(p);
            try {
                check(java.nio.file.Files.readString(target).equals(preview.after()), "created exact preview");
                undo.undo(null);
                check(!java.nio.file.Files.exists(target), "undo header creation");
                undo.redo(null);
                check(java.nio.file.Files.readString(target).equals(preview.after()), "redo header creation");
                var stale = HeaderCreation.prepare(file, text.indexOf("collision"));
                java.nio.file.Files.writeString(collision, "existing", java.nio.file.StandardOpenOption.CREATE_NEW);
                try {
                    stale.apply("Reject existing path");
                    throw new AssertionError("existing destination accepted");
                } catch (IllegalArgumentException expected) {
                    check(java.nio.file.Files.readString(collision).equals("existing"), "preserve unseen file");
                }
            } catch (java.io.IOException ex) {
                throw new AssertionError(ex);
            }
            check(file.getText().equals(text), "creation never rewrites the include directive");
        });
    }
    private static void chooseHeader(Project p, Path root) {
        var fs = LocalFileSystem.getInstance();
        var vf = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-destination.frag")));
        var quoted = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-quoted.frag")));
        var first = root.resolve("first/pick-root.glslh");
        var second = root.resolve("second/pick-root.glslh");
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var cfg = Settings.of(p);
            var original = cfg.getState();
            try {
                var temporary = XmlSerializer.deserialize(XmlSerializer.serialize(original), Settings.Data.class);
                temporary.includes = new ArrayList<>(List.of("first", "second", "first"));
                temporary.includesEnabled = true;
                cfg.loadState(temporary);
                var file = Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf));
                int system = file.getText().indexOf("pick-root"), local = file.getText().indexOf("pick-local");
                check(HeaderCreation.destinations(file, system).equals(List.of(first, second)),
                    "ordered unique system destinations " + HeaderCreation.destinations(file, system));
                check(HeaderCreation.destinations(file, local).isEmpty(), "earlier unresolved include protects later edits");
                var other = Objects.requireNonNull(PsiManager.getInstance(p).findFile(quoted));
                check(HeaderCreation.destinations(other, other.getText().indexOf("pick-local")).equals(List.of(
                    root.resolve("pick-local.glslh"),
                    root.resolve("first/pick-local.glslh"), root.resolve("second/pick-local.glslh"))),
                    "quoted lookup starts beside the shader");
                try {
                    HeaderCreation.prepare(file, system);
                    throw new AssertionError("implicit folder selected for ambiguous include");
                } catch (IllegalArgumentException expected) {
                    check(!java.nio.file.Files.exists(first), "no file written when cancelling the chooser");
                }
                int at = other.getText().indexOf("pick-local");
                var chosen = root.resolve("second/pick-local.glslh");
                var selected = HeaderCreation.prepare(other, at, chosen);
                selected.apply("Create in a selected search directory");
                check(java.nio.file.Files.readString(chosen).equals(selected.files().getFirst().after())
                    && !java.nio.file.Files.exists(root.resolve("pick-local.glslh"))
                    && !java.nio.file.Files.exists(root.resolve("first/pick-local.glslh")),
                    "only the explicit destination receives the preview");
                com.intellij.openapi.command.undo.UndoManager.getInstance(p).undo(null);
                check(!java.nio.file.Files.exists(chosen), "undo in the chosen directory");
                var plan = HeaderCreation.prepare(file, system, second);
                java.nio.file.Files.writeString(first, "higher priority", java.nio.file.StandardOpenOption.CREATE_NEW);
                try {
                    plan.apply("Reject shadowed destination");
                    throw new AssertionError("stale include order accepted");
                } catch (IllegalArgumentException expected) {
                    check(!java.nio.file.Files.exists(second) && java.nio.file.Files.readString(first).equals("higher priority"),
                        "higher-priority header appearing outside the VFS prevents a write");
                }
            } catch (java.io.IOException ex) {
                throw new AssertionError(ex);
            } finally {
                cfg.loadState(original);
            }
        });
    }
    private static void diagnosticRepairs(Project p, Path root) {
        var annotator = new Diagnostics();
        for (String suffix : List.of("selector", "helper", "path", "write", "conflict")) {
            var vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                root.resolve("repair-" + suffix + ".frag"));
            var file = ReadAction.compute(() -> PsiManager.getInstance(p).findFile(Objects.requireNonNull(vf)));
            var input = ReadAction.compute(() -> annotator.collectInformation(file));
            var report = annotator.doAnnotate(Objects.requireNonNull(input));
            var actions = report.issues().stream().flatMap(issue -> report.actions(issue).stream()).toList();
            if (suffix.equals("write")) {
                var issue = report.issues().getFirst();
                var range = ReadAction.compute(() -> file.getText().substring(issue.start(), issue.end()));
                check(range.equals("xx") && issue.message().contains("only once")
                    && issue.advice().choices().isEmpty(), "duplicate write selector " + report);
                continue;
            }
            if (suffix.equals("conflict")) {
                var labels = actions.stream().map(a -> a.getText()).toList();
                check(labels.contains("Compare definitions") && labels.contains("Go to declaration")
                    && labels.stream().anyMatch(a -> a.startsWith("Inspect macro trace"))
                    && labels.stream().anyMatch(a -> a.startsWith("Open variant settings")),
                    "conflicting macro actions " + labels + " " + report);
                continue;
            }
            if (suffix.equals("selector")) {
                check(actions.stream()
                          .map(a -> a.getText())
                          .toList()
                          .containsAll(List.of("Use xy", "Use rg", "Use st")),
                    "compiler swizzle actions " + report);
                InspectionActions.contextActions(report);
                InspectionActions.selectorRepairs(file);
                continue;
            }
            var action = ReadAction.compute(
                ()
                    -> actions.stream()
                        .filter(a -> a instanceof HeaderRepairs && a.isAvailable(p, null, file))
                        .map(a -> (HeaderRepairs)a)
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("include repair " + report)));
            var candidate = ReadAction.compute(
                ()
                    -> action.candidates(file)
                        .stream()
                        .filter(c -> c.path().equals("repair.glslh"))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("missing candidate " + action.candidates(file))));
            var plan = action.plan(file, candidate);
            var preview = plan.files().getFirst();
            ApplicationManager.getApplication().invokeAndWait(() -> {
                check(preview.after().contains("#include \"repair.glslh\"") &&
                          preview.before().equals(file.getText()),
                    "verified include preview " + preview);
                if (suffix.equals("helper")) {
                    var nested =
                        LocalFileSystem.getInstance().findFileByNioFile(root.resolve("repair-nested.glslh"));
                    var doc = FileDocumentManager.getInstance().getDocument(Objects.requireNonNull(nested));
                    WriteCommandAction.runWriteCommandAction(p, () -> {
                        Objects.requireNonNull(doc).insertString(0, "// changed after preview\n");
                        PsiDocumentManager.getInstance(p).commitDocument(doc);
                    });
                    try {
                        plan.apply("Reject stale helper");
                        throw new AssertionError("A changed conditional include must invalidate the preview");
                    } catch (IllegalArgumentException expected) {
                        check(file.getText().equals(preview.before()), "no write to the root on rejection");
                    }
                } else {
                    plan.apply("Correct GLSL include");
                    check(file.getText().equals(preview.after()), "applied include matches preview");
                    var undo = com.intellij.openapi.command.undo.UndoManager.getInstance(p);
                    undo.undo(null);
                    PsiDocumentManager.getInstance(p).commitAllDocuments();
                    check(file.getText().equals(preview.before()), "undo include correction");
                }
            });
        }
    }
    private static void inspectionRanges(Project project) {
        String source = """
            #version 460 core
            #define SCALE 1
            #define SCALE 1
            uniform float alpha;
            void main() {
                float alpha = 1.0;
                float x = 1 / 2;
                x = clamp(x, 1.0, 0.0);
                x = smoothstep(.5, .5, x);
                x = sqrt(-1.0) + pow(-2.0, 2.0);
                if (false) {
                    x = 3.0;
                }
            }
            """;
        var expected = Map.of("GlslClampBounds", "1.0, 0.0", "GlslSmoothstepEdges", ".5, .5",
            "GlslMathDomain", "-1.0", "GlslPowDomain", "-2.0", "GlslIntegerDivision", "1 / 2",
            "GlslUnreachableCode", "x = 3.0;", "GlslShadowing", "alpha", "GlslDuplicateMacro", "SCALE");
        var actions = Map.of("GlslClampBounds", List.of("Open clamp in OpenGL Docs", "Swap bounds"),
            "GlslMathDomain", List.of("Open sqrt in OpenGL Docs"),
            "GlslPowDomain", List.of("Open pow in OpenGL Docs"),
            "GlslShadowing", List.of("Rename inner declaration…", "Go to hidden declaration", "Find usages"),
            "GlslDuplicateMacro", List.of("Compare definitions", "Go to previous definition", "Inspect macro trace"));
        ReadAction.run(() -> {
            var file = PsiFileFactory.getInstance(project).createFileFromText("ranges.frag", GlslLanguage.INSTANCE, source);
            var profile = com.intellij.profile.codeInspection.InspectionProjectProfileManager.getInstance(project)
                              .getCurrentProfile();
            for (var rule : com.glslsupport.lang.Editing.Rule.values()) {
                var tool=profile.getInspectionTool(rule.id(),file);
                check(tool!=null && tool.loadDescription()!=null && tool.getTool().getShortName().equals(rule.id()),
                    "GLSL inspection registration " + rule.id());
            }
            var migrated = new com.intellij.codeInspection.ex.InspectionProfileImpl("Migrated GLSL profile");
            var legacy = new org.jdom.Element("profile").setAttribute("version","1.0");
            legacy.addContent(new org.jdom.Element("inspection_tool").setAttribute("class","GlslSupportAnalysis")
                .setAttribute("enabled","false").setAttribute("level","WARNING").setAttribute("enabled_by_default","false"));
            legacy.addContent(new org.jdom.Element("inspection_tool").setAttribute("class","GlslShadowing")
                .setAttribute("enabled","true").setAttribute("level","ERROR").setAttribute("enabled_by_default","true"));
            migrated.readExternal(legacy);
            var key = com.intellij.codeInsight.daemon.HighlightDisplayKey.find("GlslUnusedLocal");
            check(!migrated.isToolEnabled(key,file),"migrate disabled GLSL profile");
            var custom = com.intellij.codeInsight.daemon.HighlightDisplayKey.find("GlslShadowing");
            check(migrated.isToolEnabled(custom,file) && migrated.getErrorLevel(custom,file).getName().equals("ERROR"),
                "keep custom shadowing level");
            check(migrated.isToolEnabled(com.intellij.codeInsight.daemon.HighlightDisplayKey.find("GlslClampBounds"),file),
                "legacy disable must not affect new tools");
            // Only profiles with a base profile serialize a change set in IntelliJ.
            var registrar = com.intellij.codeInspection.ex.InspectionToolRegistrar.getInstance();
            var scoped = new com.intellij.codeInspection.ex.InspectionProfileImpl("Imported GLSL profile", registrar, profile);
            var data = new org.jdom.Element("profile").setAttribute("version", "1.0");
            data.addContent(new org.jdom.Element("inspection_tool").setAttribute("class", "GlslSupportAnalysis")
                .setAttribute("enabled", "true").setAttribute("level", "WEAK WARNING")
                .setAttribute("enabled_by_default", "true")
                .addContent(new org.jdom.Element("scope").setAttribute("name", "Generated shaders")
                    .setAttribute("level", "WARNING").setAttribute("enabled", "false"))
                .addContent(new org.jdom.Element("scope").setAttribute("name", "Source shaders")
                    .setAttribute("level", "ERROR").setAttribute("enabled", "true")));
            scoped.readExternal(data);
            String serializedProfile = "";
            for (int pass = 0; pass < 2; pass++) {
                for (var id : List.of("GlslShadowing", "GlslUnusedLocal", "GlslMissingVersion",
                                      "GlslDuplicateMacro", "GlslUnreachableCode")) {
                    var scopes = scoped.getNonDefaultTools(id, project);
                    check(scopes != null && scopes.size() == 2 && !scopes.getFirst().isEnabled()
                        && "Generated shaders".equals(scopes.getFirst().getScopeName())
                        && scopes.getLast().isEnabled() && "Source shaders".equals(scopes.getLast().getScopeName())
                        && scopes.getLast().getLevel().getName().equals("ERROR"),
                        "scope migration " + id + " pass " + pass + " " + scopes + " " + serializedProfile);
                }
                var saved = new org.jdom.Element("profile");
                scoped.writeExternal(saved);
                serializedProfile = com.intellij.openapi.util.JDOMUtil.writeElement(saved);
                scoped = new com.intellij.codeInspection.ex.InspectionProfileImpl("Reopened GLSL profile", registrar, profile);
                scoped.readExternal(saved);
            }
            expected.forEach((id, sample) -> {
                var wrapper = profile.getInspectionTool(id, file);
                check(wrapper != null && wrapper.loadDescription() != null, "registered GLSL inspection " + id);
                var tool = (com.intellij.codeInspection.LocalInspectionTool)wrapper.getTool();
                check(tool.getShortName().equals(id), "inspection short name " + id);
                for (boolean live : List.of(true, false)) {
                    var holder = new com.intellij.codeInspection.ProblemsHolder(
                        com.intellij.codeInspection.InspectionManager.getInstance(project), file, live);
                    tool.buildVisitor(holder, live).visitFile(file);
                    check(holder.getResults().size() == 1, "one result for " + id + " " + holder.getResults());
                    var result = holder.getResults().getFirst();
                    var base = result.getPsiElement().getTextRange();
                    var range = result.getTextRangeInElement();
                    var actual = range == null ? base : range.shiftRight(base.getStartOffset());
                    int at = id.equals("GlslShadowing") || id.equals("GlslDuplicateMacro")
                        ? source.lastIndexOf(sample) : source.indexOf(sample);
                    check(actual.equals(TextRange.from(at, sample.length())), id + " " + actual);
                    if (actions.containsKey(id)) {
                        var names = result.getFixes() == null ? List.<String>of()
                            : Arrays.stream(result.getFixes()).map(fix -> fix.getFamilyName()).toList();
                        if (live) check(names.containsAll(actions.get(id)), "missing actions for " + id + names);
                        else check(names.stream().allMatch("Remove repeated definition"::equals),
                            "interactive action in cleanup " + id + names);
                    }
                }
            });
        });
    }
    private static void highlighting(Project p) {
        String code = "#include <folder/a.glslh>\n/** @param v value */\nlayout(location=0) out vec4 frag;\n"
            + "struct Light{vec3 tint;};\nvoid main(){vec3 v=normalize(vec3(1));frag.rgb=v.xyz;\n#if 0\nvec4 "
            + "off=vec4(1);\n#endif\nreturn; frag=vec4(0);}";
        var colors = new Appearance.Colors();
        var removed = Set.of("GLSLSUPPORT_STRING_VALUE", "GLSLSUPPORT_ESCAPE", "GLSLSUPPORT_BAD_ESCAPE");
        check(Arrays.stream(colors.getAttributeDescriptors()).noneMatch(d -> removed.contains(d.getKey().getExternalName())),
            "extension strings inherit Language Defaults without separate GLSL escape settings");
        var ext = colors.getHighlighter();
        var str = ext.getHighlightingLexer();
        str.start("\"extension text\"");
        check(ext.getTokenHighlights(str.getTokenType())[0] == DefaultLanguageHighlighterColors.STRING, "shared string style");
        check(
            colors.getAttributeDescriptors().length >= 50 && colors.getIcon() != null, "shader palette and icon");
        var highlighter = colors.getHighlighter();
        var lex = highlighter.getHighlightingLexer();
        lex.start(code);
        var keyAt = new HashMap<Integer, String>();
        while (lex.getTokenType() != null) {
            var keys = highlighter.getTokenHighlights(lex.getTokenType());
            if (keys.length > 0)
                keyAt.put(lex.getTokenStart(), keys[0].getExternalName());
            int from = lex.getTokenStart(), to = lex.getTokenEnd();
            var restart = highlighter.getHighlightingLexer();
            restart.start(code, from, code.length(), lex.getState());
            check(restart.getTokenType() == lex.getTokenType() && restart.getTokenEnd() == to,
                "incremental color lexer at " + from);
            lex.advance();
        }
        check("GLSLSUPPORT_HEADER".equals(keyAt.get(code.indexOf('<')))
                && "GLSLSUPPORT_DOC_TAG".equals(keyAt.get(code.indexOf("@param")))
                && "GLSLSUPPORT_BUILTIN_FUNC".equals(keyAt.get(code.indexOf("normalize")))
                && "GLSLSUPPORT_TYPE".equals(keyAt.get(code.indexOf("vec4")))
                && "GLSLSUPPORT_PERIOD".equals(keyAt.get(code.indexOf(".rgb"))),
            "token color roles " + keyAt);
        ReadAction.run(() -> {
            var psi = PsiFileFactory.getInstance(p).createFileFromText("colors.frag", GlslLanguage.INSTANCE, code);
            var holder = new AnnotationHolderImpl(new AnnotationSession(psi), false);
            holder.runAnnotatorWithContext(psi, new Appearance.Semantic());
            for (var entry :
                Map.of("location=", "LAYOUT_ITEM", "Light{", "STRUCT", "rgb=", "SWIZZLE", "xyz;", "SWIZZLE")
                    .entrySet())
                check(
                    holder.stream().anyMatch(a
                        -> a.getStartOffset() == code.indexOf(entry.getKey()) && a.getTextAttributes() != null
                            && a.getTextAttributes().getExternalName().equals("GLSLSUPPORT_" + entry.getValue())),
                    "semantic color " + entry);
            var scheme = EditorColorsManager.getInstance().getGlobalScheme();
            for (int at : List.of(code.indexOf("vec4 off"), code.lastIndexOf("vec4(0)"))) {
                var expected = Appearance
                                   .dim(scheme.getAttributes(TextAttributesKey.find("GLSLSUPPORT_TYPE")),
                                       scheme.getDefaultForeground(), scheme.getDefaultBackground())
                                   .getForegroundColor();
                check(holder.stream().anyMatch(a
                          -> a.getStartOffset() == at && a.getEnforcedTextAttributes() != null
                              && expected.equals(a.getEnforcedTextAttributes().getForegroundColor())),
                    "dimmed original type at " + at);
            }
        });
    }
    private static void configuration(Project p, Path root) throws Exception {
        var component = JDOMUtil.load(root.resolve("settings-example.xml")).getChild("component");
        var d = XmlSerializer.deserialize(component, Settings.Data.class);
        var serialized = XmlSerializer.serialize(d);
        var round = XmlSerializer.deserialize(serialized, Settings.Data.class);
        check(round.target == 0 && round.includesEnabled && round.includes.size() == 2 && round.targets.get("shaders/vulkan") == 13
                && round.files.get("tools.vert").variants.getFirst().macros.get("DAYLIGHT").equals("1")
                && round.pipelineDefinitions.size() == 2
                && round.pipelineDefinitions.getFirst().definitions.get("LIGHT_COUNT").equals("4")
                && round.pipelineDefinitions.getFirst().stages.getFirst().variant.equals("day"),
            "documented XML round trip " + JDOMUtil.writeElement(serialized));
        var settings = Settings.of(p);
        var pipeline = round.pipelineDefinitions.getFirst();
        settings.getState().pipelineDefinitions.add(pipeline);
        var compiler = p.getService(CompilerSupport.class);
        var request = ReadAction.compute(() -> CompilerSupport.pipeline(p, "Forward"));
        check(request.vulkan() == 13 && request.units().size() == 2
                && request.units().stream().allMatch(u -> "4".equals(u.config().defines().get("LIGHT_COUNT"))),
            "pipeline configuration in compiler snapshot");
        var result = compiler.analyze(request);
        check(result.success(), "configured pipeline link " + result.log());
        pipeline.definitions.put("BROKEN", "1");
        check(!compiler.analyze(ReadAction.compute(() -> CompilerSupport.pipeline(p, "Forward"))).success(),
            "pipeline-level definitions reach glslang");
        pipeline.definitions.remove("BROKEN");
        check(new Settings.Variant().profile.equals("core"), "new variant profile");
        var completions = new LinkedHashMap<com.intellij.ui.TextFieldWithAutoCompletion<?>, String>();
        ApplicationManager.getApplication().invokeAndWait(() -> {
            preferences(p, new SettingsUI.Editor(p));
            var ui = new SettingsUI.Pipelines(p);
            var panel = ui.createComponent();
            var lists = children(panel, JList.class);
            var list = lists.stream().filter(l -> l.getModel().getSize() == 2).findFirst().orElseThrow();
            check(com.intellij.ui.speedSearch.SpeedSearchSupply.getSupply(list, true) != null, "keyboard pipeline search");
            list.setSelectedValue("Forward", true);
            var tables = children(panel, JTable.class);
            var stages = tables.stream().filter(t -> t.getColumnCount() == 3).findFirst().orElseThrow();
            check(stages.getRowCount() == 5 && stages.getValueAt(0, 1).equals("tools.vert"),
                "editable graphics stage slots");
            check(stages.getCellEditor(0, 1) != null
                    && children(panel, JButton.class).stream().anyMatch(b -> "Browse…".equals(b.getText())),
                "shader completion and browser controls");
            var defs = tables.stream().filter(t -> t.getColumnCount() == 2).findFirst().orElseThrow();
            completions.put(completionField(stages, 0, 1), "tools.vert");
            completions.put(completionField(stages, 0, 2), "Night");
            completions.put(completionField(defs, 0, 0), "BROKEN");
            defs.setValueAt("8", 0, 1);
            check(ui.isModified(), "pipeline modification visible");
            try {
                ui.apply();
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
            check("8".equals(settings.pipelines().get("Forward").definitions.get("LIGHT_COUNT"))
                    && !ui.isModified(),
                "settings save");
            defs.setValueAt("16", 0, 1);
            ui.reset();
            check("8".equals(settings.pipelines().get("Forward").definitions.get("LIGHT_COUNT"))
                    && !ui.isModified(),
                "cancel/reset leaves saved data");
        });
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(12);
        var missing = new ArrayList<String>();
        do {
            Thread.sleep(80);
            missing.clear();
            ApplicationManager.getApplication().invokeAndWait(() -> completions.forEach((field, expected) -> {
                var psi = PsiDocumentManager.getInstance(p).getPsiFile(field.getDocument());
                var provider = com.intellij.util.textCompletion.TextCompletionUtil.getProvider(psi);
                if (!(provider instanceof com.intellij.ui.TextFieldWithAutoCompletionListProvider<?> list)
                    || !list.getItems("", true, null).contains(expected))
                    missing.add(expected);
            }));
        } while (!missing.isEmpty() && System.nanoTime() < until);
        check(missing.isEmpty(), "live project file, variant and macro suggestions missing " + missing);
    }
    static void settingsTree(Project project) {
        var registered = com.intellij.openapi.options.ex.ConfigurableExtensionPointUtil.getConfigurableGroup(project, false);
        var language = Arrays.stream(registered.getConfigurables())
            .filter(c -> c instanceof com.intellij.openapi.options.ConfigurableWithId page
                && page.getId().endsWith("language")).findFirst()
            .orElseThrow(() -> new AssertionError("Languages & Frameworks missing"));
        var root = Arrays.stream(((com.intellij.openapi.options.Configurable.Composite)language).getConfigurables())
            .filter(c -> c instanceof com.intellij.openapi.options.ConfigurableWithId page
                && page.getId().equals("glslsupport.settings"))
            .findFirst().orElseThrow(() -> new AssertionError("GLSL Support missing in project settings"));
        check(root instanceof com.intellij.openapi.options.Configurable.Composite, "registered GLSL settings group");
        var children = ((com.intellij.openapi.options.Configurable.Composite)root).getConfigurables();
        var titles = Arrays.stream(children).map(c -> c.getDisplayName()).toList();
        check(titles.equals(List.of("Editor", "Targets", "Includes", "Stage Macros", "Pipelines")),
            "native settings page order " + titles);
        var ids = new HashSet<String>();
        for (var page : children) {
            check(page instanceof com.intellij.openapi.options.SearchableConfigurable searchable
                && ids.add(searchable.getId()) && searchable.getId().startsWith("glslsupport.settings."),
                "independent searchable page " + page);
            check(!page.isModified(), "unopened page has no draft");
        }
        var pages = Arrays.stream(children).map(c ->
            com.intellij.openapi.options.ex.ConfigurableWrapper.cast(SettingsUI.Page.class, c)).toList();
        check(pages.get(2) instanceof SettingsUI.Includes && pages.get(4) instanceof SettingsUI.Pipelines,
            "direct navigation to Includes and Pipelines");
        var landing = root.createComponent();
        check(children(landing, com.intellij.ui.components.ActionLink.class).stream()
            .map(AbstractButton::getText).toList().equals(titles), "one settings link per page");
        var editor = pages.get(0);
        var includes = pages.get(2);
        var macros = pages.get(3);
        var editorView = editor.createComponent();
        var includesView = includes.createComponent();
        check(children(editorView, JTabbedPane.class).isEmpty() && children(includesView, JTabbedPane.class).isEmpty(),
            "no embedded settings tabs");
        var hints = children(editorView, JCheckBox.class).stream()
            .filter(b -> b.getText().equals("Show parameter hints only for literals")).findFirst().orElseThrow();
        var toggle = children(includesView, JCheckBox.class).getFirst();
        var data = Settings.of(project).getState();
        boolean wasEnabled = data.includesEnabled, wasHints = data.literalHintsOnly;
        hints.setSelected(!wasHints);
        toggle.setSelected(!wasEnabled);
        check(editor.isModified() && includes.isModified() && !macros.isModified(), "independent page drafts");
        includes.reset();
        check(editor.isModified() && !includes.isModified() && toggle.isSelected() == wasEnabled, "page-local reset");
        var table = children(macros.createComponent(), JTable.class).getFirst();
        table.setValueAt("invalid macro", 0, 0);
        try {
            SettingsUI.applyChanges(pages);
            throw new AssertionError("saved invalid adjacent page");
        } catch (com.intellij.openapi.options.ConfigurationException ex) {
            check(ex.getOriginator() == macros && data.literalHintsOnly == wasHints,
                "cross-page validation before saving");
        }
        macros.reset();
        toggle.setSelected(!wasEnabled);
        try {
            SettingsUI.applyChanges(pages);
            editor.apply();
            check(!includes.isModified() && !editor.isModified() && data.includesEnabled != wasEnabled
                && data.literalHintsOnly != wasHints, "save related drafts exactly once");
            toggle.setSelected(wasEnabled);
            hints.setSelected(wasHints);
            SettingsUI.applyChanges(pages);
        } catch (com.intellij.openapi.options.ConfigurationException ex) {
            throw new AssertionError(ex);
        }
        hints.setSelected(!wasHints);
        editor.disposeUIResources();
        check(!editor.isModified() && editor.createComponent() != editorView && data.literalHintsOnly == wasHints,
            "discard closed settings draft");
        for (var page : children) page.disposeUIResources();
        root.disposeUIResources();
    }
    private static void preferences(Project p, SettingsUI.Page ui) {
        var panel = ui.createComponent();
        check(children(panel, com.intellij.ui.components.ActionLink.class).stream()
            .anyMatch(link -> link.getText().contains("GLSL inspection") && link.getActionListeners().length > 0),
            "link to IDE inspection settings");
        var boxes=new HashMap<String,JCheckBox>();
        for (var box:children(panel,JCheckBox.class)) boxes.put(box.getText(),box);
        var prefix=children(panel,JTextField.class).stream().filter(t->"Ignore unused names starting with"
            .equals(t.getAccessibleContext().getAccessibleName())).findFirst().orElseThrow();
        var parent=boxes.get("Parameter hints");
        var literal=boxes.get("Show parameter hints only for literals");
        literal.setSelected(true);
        parent.setSelected(false);
        check(!literal.isEnabled() && literal.isSelected(),"disable and preserve literal hints preference");
        parent.setSelected(true);
        check(literal.isEnabled() && literal.isSelected(),"restore literal hints");
        prefix.setText("9bad");
        try {
            ui.apply();
            throw new AssertionError("invalid identifier prefix accepted");
        } catch (com.intellij.openapi.options.ConfigurationException expected) {
            check(Settings.of(p).getState().ignoredUnusedPrefix.isEmpty(),"rejected prefix was stored");
        }
        ui.reset();
        check(prefix.getText().isEmpty() && !literal.isSelected() && !ui.isModified(),"reset editor controls");
        literal.setSelected(true);
        var switches=List.of("Insert parentheses on function completion","Dim inactive preprocessor branches",
            "Dim unreachable statements","Fold conditional regions","Fold multiline comments");
        for (String name:switches) boxes.get(name).setSelected(false);
        prefix.setText("unused_");
        try {
            ui.apply();
            var saved=XmlSerializer.deserialize(XmlSerializer.serialize(Settings.of(p).getState()),Settings.Data.class);
            check(saved.literalHintsOnly && !saved.dimInactive && !saved.dimUnreachable && !saved.foldDirectives
                && !saved.foldComments && !saved.insertParentheses && saved.ignoredUnusedPrefix.equals("unused_"),
                "persist GLSL preferences");
            var file=PsiFileFactory.getInstance(p).createFileFromText("unused.frag",GlslLanguage.INSTANCE,
                "#version 460 core\nvoid main(){float unused_a; float another;}");
            var holder=new com.intellij.codeInspection.ProblemsHolder(
                com.intellij.codeInspection.InspectionManager.getInstance(p),file,true);
            new Inspections.UnusedLocal().buildVisitor(holder,true).visitFile(file);
            check(holder.getResults().size()==1 && holder.getResults().getFirst().getDescriptionTemplate().contains("another"),
                "ignored-name prefix only hides matching unused names");
            for (String name:switches) boxes.get(name).setSelected(true);
            literal.setSelected(false);
            prefix.setText("");
            ui.apply();
        } catch (com.intellij.openapi.options.ConfigurationException ex) { throw new AssertionError(ex); }
    }
    private static com.intellij.ui.TextFieldWithAutoCompletion<?> completionField(JTable table, int row, int col) {
        return (com.intellij.ui.TextFieldWithAutoCompletion<?>) table.getCellEditor(row, col)
            .getTableCellEditorComponent(table, table.getValueAt(row, col), true, row, col);
    }
    private static <T extends Component> List<T> children(Component root, Class<T> type) {
        var result = new ArrayList<T>();
        if (type.isInstance(root))
            result.add(type.cast(root));
        if (root instanceof Container c)
            for (var child : c.getComponents()) result.addAll(children(child, type));
        return result;
    }
}
