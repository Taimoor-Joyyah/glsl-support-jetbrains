package com.glslsupport.ide;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.*;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiFile;
import java.util.*;
import org.jetbrains.annotations.NotNull;

/** Keep quick fixes independent of PSI and compiler snapshots retained by the editor. */
final class DiagnosticActions implements IntentionAction, DumbAware {
    static final String DISABLED = com.glslsupport.bridge.NativeCompiler.INCLUDES_DISABLED;
    private enum Kind { SETTINGS, LINE, CHAIN, CONTEXT }
    private final Kind kind;
    private final Diagnostics.Source source;
    private final Diagnostics.Revision stamp;
    private final String text;

    private DiagnosticActions(Kind kind, Diagnostics.Source source, Diagnostics.Revision stamp, String text) {
        this.kind = kind;
        this.source = source;
        this.stamp = stamp;
        this.text = text;
    }
    static List<IntentionAction> actions(Diagnostics.Issue issue, Diagnostics.Revision stamp) {
        if (issue.message().contains(DISABLED)) {
            return List.of(new DiagnosticActions(Kind.SETTINGS, null, stamp, "Open Include Settings"));
        }
        var actions = new ArrayList<IntentionAction>();
        for (var s : issue.sources()) {
            if (actions.isEmpty()) actions.add(new DiagnosticActions(Kind.LINE, s, stamp, "Open failing line"));
            String label = " · " + s.origin().label();
            if (!s.chain().isEmpty())
                actions.add(new DiagnosticActions(Kind.CHAIN, s, stamp, "Inspect include chain" + label));
            actions.add(new DiagnosticActions(Kind.CONTEXT, s, stamp, "Switch to failing context" + label));
        }
        return List.copyOf(actions);
    }
    public @NotNull String getText() { return text; }
    public @NotNull String getFamilyName() { return "GLSL compiler diagnostics"; }
    public boolean startInWriteAction() { return false; }
    public boolean isAvailable(@NotNull Project p, Editor e, PsiFile f) {
        return f instanceof GlslLanguage.File && f.isValid() && stamp.equals(Diagnostics.Revision.of(f));
    }
    public void invoke(@NotNull Project p, Editor e, PsiFile f) {
        if (!isAvailable(p, e, f)) return;
        switch (kind) {
            case SETTINGS -> SettingsUI.openIncludes(p);
            case LINE -> navigate(p, source.failure());
            case CHAIN -> showChain(p, source);
            case CONTEXT -> switchTo(p, source);
        }
    }
    private static void navigate(Project p, Diagnostics.Site site) {
        var v = LocalFileSystem.getInstance().findFileByPath(site.file());
        if (v != null && v.isValid()) new OpenFileDescriptor(p, v, site.start()).navigate(true);
    }
    static void showChain(Project p, Diagnostics.Source source) {
        var chain = new ArrayList<>(source.chain());
        chain.add(source.failure());
        JBPopupFactory.getInstance().createPopupChooserBuilder(chain)
            .setTitle("Include chain · " + source.origin().label())
            .setItemChosenCallback(site -> navigate(p, site)).createPopup().showCenteredInCurrentWindow(p);
    }
    static void switchTo(Project p, Diagnostics.Source source) {
        var origin = source.origin();
        var file = ProjectAccess.psi(p, source.failure().file());
        var root = ProjectAccess.psi(p, origin.root());
        if (file == null || root == null) return;
        var contexts = PipelineContexts.of(p);
        if (origin.pipeline() == null) {
            contexts.selectVariant(file, root, origin.variantId());
        } else {
            var selected = contexts.matches(file).stream().filter(c -> Diagnostics.Origin.of(c).equals(origin)).findFirst();
            if (selected.isEmpty()) return;
            contexts.select(file, selected.get());
        }
        navigate(p, source.failure());
    }
}
