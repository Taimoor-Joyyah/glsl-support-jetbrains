package com.glslsupport.ide;
import com.glslsupport.lang.*;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.project.Project;
import com.intellij.psi.*;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import java.util.*;
import org.jetbrains.annotations.*;
public final class Intentions {
    public abstract static class Base implements IntentionAction {
        final String text;
        Base(String text) {
            this.text = text;
        }
        public @NotNull String getText() {
            return text;
        }
        public @NotNull String getFamilyName() {
            return "GLSL Support";
        }
        public boolean startInWriteAction() {
            return true;
        }
        public boolean isAvailable(@NotNull Project p, Editor e, PsiFile f) {
            return f instanceof GlslLanguage.File && e != null && enabled(e, f);
        }
        abstract boolean enabled(Editor e, PsiFile f);
        public void invoke(@NotNull Project p, Editor e, PsiFile f) {
            edit(e, f);
            PsiDocumentManager.getInstance(p).commitDocument(e.getDocument());
        }
        abstract void edit(Editor e, PsiFile f);
    }
    public static final class Unsuppress extends Base {
        public Unsuppress() { super("Remove GLSL inspection suppression"); }
        private Editing.Change change(Editor e,PsiFile f) {
            return InspectionSuppressions.remove(ProjectAccess.key(f),ProjectAccess.model(f),e.getCaretModel().getOffset());
        }
        boolean enabled(Editor e,PsiFile f) { return change(e,f)!=null; }
        void edit(Editor e,PsiFile f) {
            var op=change(e,f);
            if (op!=null) e.getDocument().replaceString(op.start(),op.end(),op.text());
        }
    }
    public static final class Main implements IntentionAction {
        @Override public @NotNull String getText() { return "Generate void main()"; }
        @Override public @NotNull String getFamilyName() { return "GLSL Support"; }
        @Override public boolean startInWriteAction() { return false; }

        private InspectionRepairs.Choice choice(PsiFile file) {
            if (!(file instanceof GlslLanguage.File) || !file.isWritable() || file.getVirtualFile() == null)
                return null;
            return InspectionRepairs.entryPoint(ProjectAccess.graph(file), ProjectAccess.key(file));
        }
        @Override public boolean isAvailable(@NotNull Project p, Editor editor, PsiFile file) {
            return editor != null && choice(file) != null;
        }
        @Override public void invoke(@NotNull Project p, Editor editor, PsiFile file) {
            var selected = choice(file);
            if (selected != null)
                InspectionFixes.verifiedRepair(p, file, Diagnostics.Revision.of(file), null, selected, null);
        }
        @Override public @NotNull IntentionPreviewInfo generatePreview(@NotNull Project p, @NotNull Editor e,
                                                                      @NotNull PsiFile copy) {
            if (copy.isPhysical() || copy == copy.getOriginalFile() || !copy.textMatches(copy.getOriginalFile()))
                return IntentionPreviewInfo.EMPTY;
            var selected = choice(copy.getOriginalFile());
            if (selected == null) return IntentionPreviewInfo.EMPTY;
            var edit = selected.edit();
            return new IntentionPreviewInfo.CustomDiff(GlslLanguage.Type.INSTANCE, copy.getText(),
                copy.getText() + edit.text());
        }
    }
    public static final class Include implements IntentionAction {
        public @NotNull String getText() { return "Create guarded header in…"; }
        public @NotNull String getFamilyName() { return "GLSL include repairs"; }
        public boolean startInWriteAction() { return false; }
        public boolean isAvailable(@NotNull Project p, Editor e, PsiFile f) {
            return e != null && HeaderCreation.available(f, e.getCaretModel().getOffset());
        }
        public void invoke(@NotNull Project p, Editor e, PsiFile f) {
            if (!isAvailable(p, e, f)) return;
            int pos = e.getCaretModel().getOffset();
            var revision = Diagnostics.Revision.of(f);
            var choices = HeaderCreation.destinations(f, pos);
            java.util.function.Consumer<java.nio.file.Path> select = path ->
                Actions.preview(p, getText(), () -> {
                    if (!f.isValid() || !revision.equals(Diagnostics.Revision.of(f)))
                        throw new IllegalArgumentException("The include changed. Run the action again.");
                    return HeaderCreation.prepare(f, pos, path);
                });
            if (choices.size() == 1) select.accept(choices.getFirst());
            else if (!choices.isEmpty())
                com.intellij.openapi.ui.popup.JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
                    .setTitle("Choose the new header location").setItemChosenCallback(select::accept)
                    .createPopup().showInBestPositionFor(e);
        }
        @Override
        public @NotNull IntentionPreviewInfo generatePreview(@NotNull Project p, @NotNull Editor e,
                                                            @NotNull PsiFile copy) {
            var file = copy.getOriginalFile();
            if (!copy.textMatches(file)) return IntentionPreviewInfo.EMPTY;
            try {
                var preview = HeaderCreation.preview(file, e.getCaretModel().getOffset());
                if (preview == null) return IntentionPreviewInfo.EMPTY;
                return new IntentionPreviewInfo.CustomDiff(GlslLanguage.Type.INSTANCE,
                    Settings.relative(p, preview.path()), "", preview.after());
            } catch (IllegalArgumentException ignored) {
                return IntentionPreviewInfo.EMPTY;
            }
        }
    }
    public abstract static class Wrap extends Base {
        final String directive;
        Wrap(String name, String directive) {
            super(name);
            this.directive = directive;
        }
        boolean enabled(Editor e, PsiFile f) {
            return e.getSelectionModel().hasSelection();
        }
        void edit(Editor e, PsiFile f) {
            var s = e.getSelectionModel();
            String selected = s.getSelectedText();
            int start = s.getSelectionStart();
            String result = directive.equals("define") ? "#define NAME " + selected.replace("\n", " \\\n")
                                                       : "#" + directive + " FEATURE\n" + selected + "\n#endif";
            e.getDocument().replaceString(start, s.getSelectionEnd(), result);
            int marker = result.indexOf(directive.equals("define") ? "NAME" : "FEATURE");
            s.setSelection(start + marker, start + marker + (directive.equals("define") ? 4 : 7));
        }
    }
    public static final class Ifdef extends Wrap {
        public Ifdef() {
            super("Wrap selection with #ifdef", "ifdef");
        }
    }
    public static final class Ifndef extends Wrap {
        public Ifndef() {
            super("Wrap selection with #ifndef", "ifndef");
        }
    }
    public static final class Define extends Wrap {
        public Define() {
            super("Convert selection to #define", "define");
        }
    }
}
