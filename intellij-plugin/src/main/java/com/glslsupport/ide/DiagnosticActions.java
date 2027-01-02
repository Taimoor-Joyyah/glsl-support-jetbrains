package com.glslsupport.ide;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.glslsupport.lang.InspectionRepairs;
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
    private enum Kind { SETTINGS, LINE, CHAIN, CONTEXT, VARIANT, TRACE }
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
        if (issue.compilerMessage().contains(DISABLED)) {
            return List.of(new DiagnosticActions(Kind.SETTINGS, null, stamp, "Open Include Settings"));
        }
        var actions = new ArrayList<IntentionAction>();
        if (issue.advice()!=null) {
            for (var choice:issue.advice().choices()) actions.add(new Repair(stamp,issue,choice));
            var site=issue.advice().declaration();
            if (site!=null) actions.add(new Declaration(stamp,site,-1));
        }
        if (issue.sources().stream().anyMatch(s->s.chain().isEmpty())) {
            if (issue.compilerMessage().contains("include") && issue.compilerMessage().contains("header")) {
                actions.add(new HeaderRepairs(stamp,issue.start(),true));
                actions.add(new DiagnosticActions(Kind.SETTINGS,null,stamp,"Open Include Settings"));
            } else if (issue.compilerMessage().contains("no matching overloaded function")
                || issue.compilerMessage().contains("undeclared identifier")) {
                actions.add(new HeaderRepairs(stamp,issue.start(),false));
            }
        }
        // Quoted identifiers and the user-defined variant, file or pipeline names are not error categories.
        var message = issue.compilerMessage().replaceAll("'[^']*'", "").toLowerCase(Locale.ROOT);
        boolean macro = message.contains("macro redefined") || message.contains("macro redefinition");
        boolean target = message.contains("version") || message.contains("profile")
            || message.contains("shader stage") || message.contains("not supported in this stage")
            || message.contains("not supported in this shader") || message.contains("not supported in this language");
        boolean first=true;
        for (var s : issue.sources()) {
            if (first) actions.add(new DiagnosticActions(Kind.LINE, s, stamp, "Open failing line"));
            if (first && macro && issue.advice() != null && issue.advice().declaration() != null)
                actions.add(new Declaration(stamp, issue.advice().declaration(), issue.start()));
            first=false;
            String label = " · " + s.origin().label();
            if (macro) actions.add(new DiagnosticActions(Kind.TRACE, s, stamp, "Inspect macro trace" + label));
            if (macro || target)
                actions.add(new DiagnosticActions(Kind.VARIANT, s, stamp, "Open variant settings" + label));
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
            case VARIANT -> Variants.open(p, source.origin(), false);
            case TRACE -> TraceInspector.Open.show(f, source.origin());
            case LINE -> navigate(p, source.failure());
            case CHAIN -> showChain(p, source);
            case CONTEXT -> switchTo(p, source);
        }
    }
    private record Declaration(Diagnostics.Revision stamp,com.glslsupport.lang.Editing.Site site, int current) implements IntentionAction {
        @Override public @NotNull String getText() { return current < 0 ? "Go to declaration" : "Compare definitions"; }
        @Override public @NotNull String getFamilyName() { return "GLSL compiler diagnostics"; }
        @Override public boolean startInWriteAction() { return false; }
        @Override public boolean isAvailable(@NotNull Project p,Editor e,PsiFile f) {
            return f!=null && f.isValid() && stamp.equals(Diagnostics.Revision.of(f));
        }
        @Override public void invoke(@NotNull Project p,Editor e,PsiFile f) {
            if (!isAvailable(p, e, f)) return;
            if (current < 0) navigate(p, new Diagnostics.Site(site.file(), site.start(), site.end(), 0));
            else InspectionFixes.compare(p, f, current, site);
        }
    }
    private record Repair(Diagnostics.Revision stamp,Diagnostics.Issue issue,InspectionRepairs.Choice choice)
        implements IntentionAction {
        @Override public @NotNull String getText() { return choice.title(); }
        @Override public @NotNull String getFamilyName() { return "GLSL compiler diagnostics"; }
        @Override public boolean startInWriteAction() { return false; }
        @Override public boolean isAvailable(@NotNull Project p,Editor e,PsiFile f) {
            return f!=null && f.isValid() && f.isWritable() && stamp.equals(Diagnostics.Revision.of(f));
        }
        @Override public @NotNull IntentionPreviewInfo generatePreview(@NotNull Project p,@NotNull Editor e,@NotNull PsiFile f) {
            if (f.isPhysical() || f==f.getOriginalFile() || !f.textMatches(f.getOriginalFile())
                || !stamp.equals(Diagnostics.Revision.of(f.getOriginalFile()))) return IntentionPreviewInfo.EMPTY;
            var edit=choice.edit();
            var copy = f.getViewProvider().getDocument();
            if (copy == null || copy == f.getOriginalFile().getViewProvider().getDocument()
                || !copy.getText().equals(f.getText())) return IntentionPreviewInfo.EMPTY;
            copy.replaceString(edit.start(), edit.end(), edit.text());
            com.intellij.psi.PsiDocumentManager.getInstance(p).commitDocument(copy);
            return IntentionPreviewInfo.DIFF;
        }
        @Override public void invoke(@NotNull Project p,Editor e,PsiFile f) {
            if(isAvailable(p,e,f)) InspectionFixes.verifiedRepair(p,f,stamp,null,choice,issue);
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
