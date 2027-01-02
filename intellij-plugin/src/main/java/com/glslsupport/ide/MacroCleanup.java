package com.glslsupport.ide;

import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInspection.*;
import com.intellij.openapi.application.*;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.*;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.*;
import java.util.*;
import org.jetbrains.annotations.NotNull;

/** Only the strictly adjacent, identical macro fix participates in Inspect Code cleanup. */
public final class MacroCleanup implements LocalQuickFix, BatchQuickFix {
    private static final String TITLE = "Remove Repeated GLSL Definitions";
    private final InspectionFixes.Edit edit;

    MacroCleanup(InspectionFixes.Edit edit) {
        this.edit = edit;
    }
    @Override public @NotNull String getFamilyName() { return edit.getFamilyName(); }
    @Override public boolean startInWriteAction() { return false; }
    @Override public boolean availableInBatchMode() { return true; }
    @Override public @NotNull IntentionPreviewInfo generatePreview(@NotNull Project p, @NotNull ProblemDescriptor d) {
        return edit.generatePreview(p, d);
    }
    @Override public void applyFix(@NotNull Project p, @NotNull ProblemDescriptor d) {
        edit.applyFix(p, d);
    }

    record Selection(PsiFile file, InspectionFixes.Edit fix) {}

    private static Selection selection(CommonProblemDescriptor problem) {
        if (problem instanceof ProblemDescriptor d && d.getFixes() != null) {
            var element = d.getPsiElement();
            if (element != null && element.isValid()) {
                for (var fix : d.getFixes())
                    if (fix instanceof MacroCleanup clean)
                        return new Selection(element.getContainingFile(), clean.edit);
            }
        }
        throw new IllegalArgumentException("A selected definition is no longer eligible for cleanup.");
    }
    public static RefactoringEdits.Plan prepare(CommonProblemDescriptor[] problems) {
        if (problems.length == 0) throw new IllegalArgumentException("No definitions selected.");
        return RefactoringEdits.cleanup(() -> Arrays.stream(problems).map(MacroCleanup::selection).toList());
    }
    @Override
    public void applyFix(@NotNull Project project, CommonProblemDescriptor @NotNull [] problems,
                         @NotNull List<PsiElement> ignored, Runnable refresh) {
        if (problems.length == 0) return;
        var selected = problems.clone();
        // Some Inspect Code hosts call batch fixes while holding the write lock.
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) return;
            if (DumbService.isDumb(project)) {
                DumbService.getInstance(project).showDumbModeNotification("Retry GLSL cleanup after indexing finishes");
                return;
            }
            try {
                var plan = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    (ThrowableComputable<RefactoringEdits.Plan,RuntimeException>) () -> prepare(selected),
                    "Checking GLSL Variants and Pipelines", true, project);
                if (plan != null) Actions.preview(project, TITLE, () -> plan, () -> {
                    if (refresh != null) refresh.run();
                });
            } catch (IllegalArgumentException | IllegalStateException | LinkageError ex) {
                Messages.showWarningDialog(project, Objects.toString(ex.getMessage(), "Cannot verify cleanup"), TITLE);
            }
        }, ModalityState.defaultModalityState());
    }
}
