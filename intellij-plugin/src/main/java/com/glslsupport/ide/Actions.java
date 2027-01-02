package com.glslsupport.ide;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.diff.*;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.*;
import java.util.function.Supplier;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.project.*;
import com.intellij.openapi.ui.*;
import com.intellij.psi.*;
import java.awt.Dimension;
import java.awt.BorderLayout;
import javax.swing.*;
import org.jetbrains.annotations.NotNull;

public final class Actions {
    public abstract static class Refactor extends AnAction {
        final boolean extract;
        Refactor(boolean extract) {
            this.extract = extract;
        }
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }
        public void update(@NotNull AnActionEvent e) {
            e.getPresentation().setEnabledAndVisible(
                e.getData(CommonDataKeys.EDITOR) != null && e.getData(CommonDataKeys.PSI_FILE) instanceof GlslLanguage.File);
        }
        public void actionPerformed(@NotNull AnActionEvent e) {
            var p = e.getProject();
            var editor = e.getData(CommonDataKeys.EDITOR);
            var file = e.getData(CommonDataKeys.PSI_FILE);
            if (p != null && editor != null && file instanceof GlslLanguage.File)
                run(p, editor, file, extract);
        }
        static void run(Project p, Editor editor, PsiFile file, boolean extract) {
            String title = extract ? "Extract GLSL Function" : "Inline GLSL Local Variable";
            var document = editor.getDocument();
            long stamp = document.getModificationStamp();
            var selection = editor.getSelectionModel();
            if (extract && !selection.hasSelection()) {
                Messages.showInfoMessage(p, "Select the code to extract", title);
                return;
            }
            int start = selection.getSelectionStart(), end = selection.getSelectionEnd();
            int at = selection.hasSelection() ? start : editor.getCaretModel().getOffset();
            String name = extract ? Messages.showInputDialog(p, "Function name", title, null) : "";
            if (name == null) return;
            preview(p, title, () -> {
                if (!file.isValid() || document.getModificationStamp() != stamp)
                    throw new IllegalArgumentException("The shader changed. Select the code again.");
                return extract ? RefactoringEdits.extract(file, start, end, name) : RefactoringEdits.inline(file, at);
            });
        }
    }

    // Use the same checked preview for the platform actions and the GLSL menu items.
    public static final class Refactorings extends com.intellij.lang.refactoring.RefactoringSupportProvider {
        @Override public com.intellij.refactoring.RefactoringActionHandler getExtractMethodHandler() {
            return new com.intellij.refactoring.RefactoringActionHandler() {
                public void invoke(Project p, Editor editor, PsiFile file, DataContext data) {
                    if (file instanceof GlslLanguage.File) Refactor.run(p, editor, file, true);
                }
                public void invoke(Project p, PsiElement[] elements, DataContext data) {
                    var editor = data.getData(CommonDataKeys.EDITOR);
                    if (editor != null && elements.length > 0)
                        invoke(p, editor, elements[0].getContainingFile(), data);
                }
            };
        }
    }
    public static final class InlineHandler extends com.intellij.lang.refactoring.InlineActionHandler {
        public boolean isEnabledForLanguage(com.intellij.lang.Language language) {
            return language == GlslLanguage.INSTANCE;
        }
        public boolean canInlineElement(PsiElement element) {
            if (!(element instanceof GlslLanguage.Named)) return false;
            var symbol = SymbolNavigation.symbol(element);
            return symbol != null && symbol.kind() == com.glslsupport.lang.Syntax.Kind.LOCAL;
        }
        public void inlineElement(Project p, Editor editor, PsiElement element) {
            if (editor != null && canInlineElement(element))
                Refactor.run(p, editor, element.getContainingFile(), false);
        }
    }

    interface PreviewPlan {
        java.util.List<RefactoringEdits.Preview> files();
        java.util.List<String> contexts();
        void check();
        void apply(String title);
        default String applyText() { return "Apply refactoring"; }
    }
    private record Prepared(PreviewPlan plan, String error) {}
    static void preview(Project p, String title, Supplier<? extends PreviewPlan> prepare) {
        preview(p, title, prepare, () -> {});
    }
    static void preview(Project p, String title, Supplier<? extends PreviewPlan> prepare, Runnable onApplied) {
        ReadAction.nonBlocking(() -> {
            try {
                return new Prepared(prepare.get(), null);
            } catch (IllegalArgumentException ex) {
                return new Prepared(null, ex.getMessage());
            }
        }).inSmartMode(p).withDocumentsCommitted(p).expireWith(p)
            .finishOnUiThread(ModalityState.defaultModalityState(), result -> {
                if (result.plan() == null) {
                    Messages.showInfoMessage(p, result.error(), title);
                    return;
                }
                try {
                    var plan = result.plan();
                    plan.check();
                    var dialog = new DialogWrapper(p) {
                        protected JComponent createCenterPanel() {
                            var view = DiffManager.getInstance().createRequestPanel(p, getDisposable(), null);
                            var factory = DiffContentFactory.getInstance();
                            var selector = new JComboBox<String>();
                            for (var preview : plan.files()) selector.addItem(Settings.relative(p, preview.path()));
                            Runnable show = () -> {
                                var file = plan.files().get(selector.getSelectedIndex());
                                view.setRequest(new SimpleDiffRequest(title,
                                    factory.create(p, file.before(), GlslLanguage.Type.INSTANCE),
                                    factory.create(p, file.after(), GlslLanguage.Type.INSTANCE),
                                    "Current shader", "Proposed changes"));
                            };
                            selector.addActionListener(e -> show.run());
                            show.run();
                            var panel = new JPanel(new BorderLayout(0, 6));
                            panel.add(selector, BorderLayout.NORTH);
                            panel.add(view.getComponent(), BorderLayout.CENTER);
                            var contexts = new JTextArea(String.join("\n", plan.contexts()),
                                Math.min(3, plan.contexts().size()), 1);
                            contexts.setEditable(false);
                            panel.add(new JScrollPane(contexts), BorderLayout.SOUTH);
                            panel.setPreferredSize(new Dimension(800, 540));
                            return panel;
                        }
                        {
                            setTitle(title);
                            setOKButtonText(plan.applyText());
                            init();
                        }
                    };
                    if (dialog.showAndGet()) {
                        plan.apply(title);
                        onApplied.run();
                    }
                } catch (IllegalArgumentException ex) {
                    Messages.showInfoMessage(p, ex.getMessage(), title);
                }
            }).submit(AppExecutorUtil.getAppExecutorService());
    }
    public static final class Inline extends Refactor {
        public Inline() {
            super(false);
        }
    }
    public static final class Extract extends Refactor {
        public Extract() {
            super(true);
        }
    }
    public static final class Pipeline extends DumbAwareAction {
        public void actionPerformed(@NotNull AnActionEvent e) {
            var p = e.getProject();
            if (p == null)
                return;
            var names = Settings.of(p).pipelines().keySet().toArray(String[] ::new);
            if (names.length == 0) {
                SettingsUI.openPipelines(p);
                return;
            }
            String name = names.length == 1 ? names[0]
                                            : Messages.showEditableChooseDialog("Select a pipeline",
                                                  "Validate GLSL Pipeline", null, names, names[0], null);
            if (name == null)
                return;
            validate(p, name);
        }
        static void validate(com.intellij.openapi.project.Project p, String name) {
            PipelineValidation.open(p, name);
        }
    }
    public static final class AllPipelines extends DumbAwareAction {
        public void actionPerformed(@NotNull AnActionEvent e) {
            var project = e.getProject();
            if (project != null) validate(project);
        }
        static void validate(com.intellij.openapi.project.Project project) {
            PipelineValidation.open(project, null);
        }
    }
}
