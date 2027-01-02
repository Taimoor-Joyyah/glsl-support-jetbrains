package com.glslsupport.tests;

import static com.glslsupport.tests.IdeSmoke.check;
import com.glslsupport.ide.*;
import com.intellij.codeInsight.intention.preview.*;
import com.intellij.codeInspection.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import java.nio.file.Path;
import java.util.*;

/** Drive the registered actions with physical files in the disposable IDE project. */
final class InspectionActions {
    private InspectionActions() {}
    static void verify(Project p, Path root) {
        var fs = LocalFileSystem.getInstance();
        var options = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-options.frag")));
        var entry = Objects.requireNonNull(fs.refreshAndFindFileByNioFile(root.resolve("repair-main.frag")));
        ApplicationManager.getApplication().invokeAndWait(() -> {
            var file = Objects.requireNonNull(PsiManager.getInstance(p).findFile(options));
            verifyFix(file, new Inspections.IntegerDivision(), "Use floating-point division", "3.0 / 2.0");
            verifyFix(file, new Inspections.IntegerDivision(), "Keep integer result explicitly", "float(3/2)");
            verifyFix(file, new Inspections.SmoothstepEdges(), "Swap edges", "smoothstep(0., 1.,x)");
            verifyFix(file, new Inspections.SmoothstepEdges(), "Make fade descend", "(1.0 - smoothstep(0., 1., x))");
            verifyFix(file, new Inspections.AssignmentInCondition(), "Compare instead", "if(b==true)");
            verifyFix(file, new Inspections.AssignmentInCondition(), "Parenthesize intentional assignment", "if((b=true))");
            verifyFix(file, new Inspections.ClampBounds(), "Swap bounds", "clamp(x,0., 1.)");
            verifyFix(file, new Inspections.DiscardedResult(), "Assign result to v", "v = normalize(v);");
            var shader = Objects.requireNonNull(PsiManager.getInstance(p).findFile(entry));
            String original = shader.getText();
            var editor = EditorFactory.getInstance().createEditor(shader.getViewProvider().getDocument(), p);
            try {
                var action = new Intentions.Main();
                check(action.isAvailable(p, editor, shader), "prototype permits an entry point");
                var copy = IntentionPreviewUtils.obtainCopyForPreview(shader);
                check(action.generatePreview(p, editor, copy) instanceof IntentionPreviewInfo.CustomDiff
                    && shader.textMatches(original), "main preview must not edit the active document");
                action.invoke(p, editor, shader);
                check(!action.isAvailable(p, editor, shader), "no second main after insertion");
                cycle(shader, original, original.stripTrailing() + "\n\nvoid main() {\n}\n", "Generate main");
            } finally {
                EditorFactory.getInstance().releaseEditor(editor);
            }
        });
    }

    static void contextActions(Diagnostics.Report report) {
        var sample = report.issues().getFirst();
        String text = "'version' : undeclared identifier";
        var issue = new Diagnostics.Issue(sample.severity(), sample.start(), sample.end(),
            text + " [version.frag · profile]", sample.sources(), null, text);
        check(report.actions(issue).stream().noneMatch(a -> a.getText().startsWith("Open variant settings")),
            "a symbol or file name must not trigger profile advice");
        var profile = new Diagnostics.Issue(sample.severity(), sample.start(), sample.end(),
            "not supported in this profile", sample.sources());
        check(report.actions(profile).stream().anyMatch(a -> a.getText().startsWith("Open variant settings")),
            "a compiler profile problem should offer the correct variant");
    }

    static void selectorRepairs(PsiFile file) {
        var p = file.getProject();
        for (String selection : List.of("xy", "rg", "st")) {
            var annotator = new Diagnostics();
            var input = com.intellij.openapi.application.ReadAction.compute(() -> annotator.collectInformation(file));
            var report = annotator.doAnnotate(Objects.requireNonNull(input));
            var fix = report.issues().stream().flatMap(i -> report.actions(i).stream())
                .filter(a -> a.getText().equals("Use " + selection)).findFirst().orElseThrow();
            ApplicationManager.getApplication().invokeAndWait(() -> {
                var editor = EditorFactory.getInstance().createEditor(file.getViewProvider().getDocument(), p);
                try {
                    var copy = IntentionPreviewUtils.obtainCopyForPreview(file);
                    String before = file.getText();
                    String after = before.replace("v.xg", "v." + selection);
                    check(fix.isAvailable(p, editor, file), "fresh compiler selector " + selection);
                    // Pass the original editor deliberately. Only the preview copy may change.
                    check(fix.generatePreview(p, editor, copy) == IntentionPreviewInfo.DIFF
                        && file.textMatches(before) && copy.textMatches(after), "isolated preview " + selection);
                    fix.invoke(p, editor, file);
                    cycle(file, before, after, selection);
                    check(!fix.isAvailable(p, editor, file), "discard stale swizzle " + selection);
                } finally {
                    EditorFactory.getInstance().releaseEditor(editor);
                }
            });
        }
    }

    private static void verifyFix(PsiFile file, LocalInspectionTool tool, String title, String expected) {
        var p = file.getProject();
        var holder = new ProblemsHolder(InspectionManager.getInstance(p), file, true);
        tool.buildVisitor(holder, true).visitFile(file);
        var problem = holder.getResults().getFirst();
        var fix = (LocalQuickFix)Arrays.stream(problem.getFixes()).filter(f -> f.getFamilyName().equals(title))
            .findFirst().orElseThrow(() -> new AssertionError(title + " absent " + Arrays.toString(problem.getFixes())));
        String before = file.getText();
        for (int attempt = 0; attempt < 2; attempt++) {
            var copy = IntentionPreviewUtils.obtainCopyForPreview(file);
            var preview = fix.generatePreview(p, problem.getDescriptorForPreview(copy));
            check(preview == IntentionPreviewInfo.DIFF && copy.getText().contains(expected) && file.textMatches(before),
                title + " preview " + copy.getText());
            if (attempt == 0) continue; // Dismiss the first preview and ask for it again.
            fix.applyFix(p, problem);
            cycle(file, before, copy.getText(), title);
            fix.applyFix(p, problem);
            check(file.textMatches(before), "stale descriptor after undo " + title);
        }
    }
    private static void cycle(PsiFile file, String before, String after, String title) {
        check(file.textMatches(after), title + " applied " + file.getText());
        var undo = UndoManager.getInstance(file.getProject());
        var psi = PsiDocumentManager.getInstance(file.getProject());
        undo.undo(null);
        psi.commitAllDocuments();
        check(file.textMatches(before), title + " undo");
        undo.redo(null);
        psi.commitAllDocuments();
        check(file.textMatches(after), title + " redo");
        undo.undo(null);
        psi.commitAllDocuments();
        check(file.textMatches(before), title + " second undo");
    }
}
