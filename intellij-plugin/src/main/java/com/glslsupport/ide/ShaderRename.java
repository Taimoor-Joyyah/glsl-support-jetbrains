package com.glslsupport.ide;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.psi.*;
import com.intellij.psi.search.*;
import com.intellij.refactoring.listeners.RefactoringElementListener;
import com.intellij.refactoring.rename.*;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.MultiMap;
import java.awt.GridBagConstraints;
import java.util.*;
import javax.swing.*;
import org.jetbrains.annotations.*;

public final class ShaderRename extends RenamePsiElementProcessor {
    @Override
    public boolean canProcessElement(@NotNull PsiElement e) {
        return e instanceof GlslLanguage.Named;
    }
    @Override
    public boolean isInplaceRenameSupported() {
        return false;
    }
    @Override
    public @NotNull RenameDialog createRenameDialog(@NotNull Project project, @NotNull PsiElement element,
                                                    PsiElement context, Editor editor) {
        return new RenameDialog(project, element, context, editor) {
            { setRefactorButtonText("Preview"); }
            @Override protected boolean hasPreviewButton() { return false; }
            // Only resolved code references can participate. A partial search scope would break other variants.
            @Override protected void createCheckboxes(JPanel panel, GridBagConstraints constraints) {
                // RenameDialog initializes and reads its controls after this callback, even when hidden.
                int first = panel.getComponentCount();
                super.createCheckboxes(panel, constraints);
                for (int i = first; i < panel.getComponentCount(); i++) panel.getComponent(i).setVisible(false);
            }
            @Override protected JComponent createSearchScopePanel() { return null; }
            @Override public void performRename(@NotNull String name) {
                close();
                Actions.preview(project, "Rename GLSL Symbol", () -> RefactoringEdits.rename(element, name));
            }
        };
    }

    // Direct callers of the platform RenameProcessor bypass the interactive dialog. Keep their plan on the
    // declaration between usage discovery and the write phase. Do not rediscover references in a write action.
    private static final Key<Pending> PENDING = Key.create("glsl.rename.preview");
    private record Pending(String name, RefactoringEdits.Plan plan, String error) {}

    @Override
    public void prepareRenaming(@NotNull PsiElement e, @NotNull String name,
                                @NotNull Map<PsiElement, String> map) {
        e.putUserData(PENDING, new Pending(name, null, null));
    }
    private static Pending prepare(PsiElement e, String name) {
        try {
            return new Pending(name, RefactoringEdits.rename(e, name), null);
        } catch (IllegalArgumentException ex) {
            return new Pending(name, null, ex.getMessage());
        }
    }
    @Override
    public @NotNull Collection<PsiReference> findReferences(
        @NotNull PsiElement e, @NotNull SearchScope scope, boolean comments) {
        var pending = e.getUserData(PENDING);
        if (pending == null) return super.findReferences(e, scope, comments);
        var scan = prepare(e, pending.name());
        var refs = new ArrayList<PsiReference>();
        if (scan.plan() != null) {
            for (var entry : scan.plan().changes.entrySet()) {
                var file = ProjectAccess.psi(e.getProject(), entry.getKey());
                if (file == null || !PsiSearchScopeUtil.isInScope(scope, file)) {
                    scan = new Pending(pending.name(), null, "Rename requires the whole shader project");
                    break;
                }
                for (var edit : entry.getValue()) {
                    var ref = file.findReferenceAt(edit.start());
                    // This usage can be inactive in the current editor. The checked plan resolved its
                    // target in another context, so preserve that binding in the platform usage list.
                    if (ref != null) refs.add(new PsiReferenceBase.Immediate<>(
                        ref.getElement(), ref.getRangeInElement(), e));
                }
            }
        }
        e.putUserData(PENDING, scan);
        return refs;
    }
    @Override
    public void findExistingNameConflicts(@NotNull PsiElement e, @NotNull String name,
                                          @NotNull MultiMap<PsiElement, String> conflicts) {
        var pending = e.getUserData(PENDING);
        if (pending == null || !pending.name().equals(name)) pending = prepare(e, name);
        if (pending.error() != null) conflicts.putValue(e, pending.error());
    }
    @Override
    public void renameElement(@NotNull PsiElement e, @NotNull String name, UsageInfo @NotNull [] usages,
                              @Nullable RefactoringElementListener listener) {
        var pending = e.getUserData(PENDING);
        e.putUserData(PENDING, null);
        if (pending == null || !pending.name().equals(name) || pending.plan() == null)
            throw new IncorrectOperationException(pending != null && pending.error() != null
                ? pending.error() : "The shader rename has no valid preview. Run it again.");
        var plan = pending.plan();
        var file = e.getContainingFile();
        int offset = e.getTextOffset();
        int moved = offset;
        for (var change : plan.changes.get(ProjectAccess.key(file)))
            if (change.start() < offset) moved += change.text().length() - (change.end() - change.start());
        try {
            plan.write();
        } catch (IllegalArgumentException ex) {
            throw new IncorrectOperationException(ex.getMessage());
        }
        var leaf = file.findElementAt(moved);
        if (listener != null && leaf != null && leaf.getParent() instanceof GlslLanguage.Named named)
            listener.elementRenamed(named);
    }
}
