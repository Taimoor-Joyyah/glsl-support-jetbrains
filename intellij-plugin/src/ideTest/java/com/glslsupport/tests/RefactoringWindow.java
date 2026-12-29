package com.glslsupport.tests;

import com.intellij.codeInsight.documentation.DocumentationManager;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.*;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import java.awt.Window;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import static com.glslsupport.tests.IdeSmoke.*;
import static com.glslsupport.tests.ReferenceWindow.find;

/** Exercise the real registered editor actions, including their modal prompts. */
final class RefactoringWindow {
    private static final String SOURCE = """
        #version 460 core
        #define BASE 3
        #define TWICE(n) ((n) * 2)
        const int count = TWICE(BASE);
        void main() {
            float a = 0.5;
            float gain = max(a * 2.0, 0.25);
            gl_Position = vec4(gain);
        }
        """;
    static void verify(Project p, Path root) throws Exception {
        var path = Files.writeString(root.resolve("refactor-ui.vert"), SOURCE);
        var vf = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
        var file = ReadAction.compute(() -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf)));
        var manager = FileEditorManager.getInstance(p);
        Editor editor = onEdt(() -> Objects.requireNonNull(manager.openTextEditor(new OpenFileDescriptor(p, vf), true)));
        awaitProjectConfiguration(p);
        try {
            int offset = SOURCE.indexOf("TWICE(BASE)") + 2;
            var html = ReadAction.compute(() -> {
                var leaf = file.findElementAt(offset);
                var target = DocumentationManager.getInstance(p).findTargetElement(editor, offset, file, leaf);
                check(target != null, "IDE found macro documentation target");
                return DocumentationManager.getProviderFromElement(target, leaf).generateDoc(target, leaf);
            });
            check(html != null && html.contains("TWICE(n)") && html.contains("<b>6</b>"), "IDE hover " + html);
            run(p, file, editor, "GlslSupport.Inline", true);
            run(p, file, editor, "Inline", false);
            run(p, file, editor, "ExtractMethod", false);
        } finally {
            // Clean up even when an assertion fails inside a modal preview. Waiting
            // for a non-modal EDT callback first would hide the failure until timeout.
            var app = ApplicationManager.getApplication();
            app.invokeAndWait(() -> {
                for (var window : Window.getWindows()) {
                    if (window instanceof JDialog dialog && dialog.isShowing()
                        && ("Extract GLSL Function".equals(dialog.getTitle()) ||
                            "Inline GLSL Local Variable".equals(dialog.getTitle()))) {
                        dialog.dispatchEvent(new java.awt.event.WindowEvent(dialog, java.awt.event.WindowEvent.WINDOW_CLOSING));
                    }
                }
            }, ModalityState.any());
            onEdt(() -> { manager.closeFile(vf); return true; });
        }
    }
    private static void run(Project p, PsiFile file, Editor editor, String id, boolean cancel) throws Exception {
        var app = ApplicationManager.getApplication();
        boolean extract = id.equals("ExtractMethod");
        String title = extract ? "Extract GLSL Function" : "Inline GLSL Local Variable";
        var failure = new AtomicReference<Throwable>();
        app.invokeLater(() -> {
            try {
                var doc = editor.getDocument();
                String text = doc.getText();
                var selection = editor.getSelectionModel();
                selection.removeSelection();
                int offset = extract ? text.indexOf("max(") : text.indexOf("gain =") + (cancel ? 4 : 2);
                editor.getCaretModel().moveToOffset(offset);
                if (extract) selection.setSelection(text.indexOf("    float gain"), text.indexOf("    gl_Position"));
                var action = Objects.requireNonNull(ActionManager.getInstance().getAction(id), id);
                var data = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, p).add(CommonDataKeys.PSI_FILE, file)
                    .add(CommonDataKeys.VIRTUAL_FILE, file.getVirtualFile()).add(CommonDataKeys.EDITOR, editor)
                    .add(LangDataKeys.LANGUAGE, file.getLanguage()).add(PlatformCoreDataKeys.CONTEXT_COMPONENT, editor.getContentComponent())
                    .build();
                action.actionPerformed(AnActionEvent.createEvent(action, data, null, "test", ActionUiKind.NONE, null));
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        var handled = Collections.newSetFromMap(new IdentityHashMap<Window, Boolean>());
        await(() -> {
            if (failure.get() != null) throw new AssertionError(id, failure.get());
            var done = new java.util.concurrent.atomic.AtomicBoolean();
            app.invokeAndWait(() -> {
                for (var window : Window.getWindows()) {
                    if (!(window instanceof JDialog dialog) || !dialog.isShowing() || !title.equals(dialog.getTitle())
                        || handled.contains(dialog)) continue;
                    var apply = find(dialog, JButton.class, b -> "Apply refactoring".equals(b.getText()));
                    var input = find(dialog, JTextField.class, JTextField::isEditable);
                    if (apply == null && input == null) continue;
                    handled.add(dialog);
                    app.invokeLater(() -> {
                        try {
                            if (apply == null) {
                                input.setText("getGain");
                                dialog.getRootPane().getDefaultButton().doClick(0);
                            } else {
                                var button = cancel ? find(dialog, JButton.class, b -> "Cancel".equals(b.getText())) : apply;
                                button.doClick(0);
                            }
                        } catch (Throwable error) {
                            failure.set(error);
                        }
                    }, ModalityState.stateForComponent(dialog));
                    return;
                }
                if (handled.size() == (extract ? 2 : 1) && handled.stream().noneMatch(Window::isShowing)) done.set(true);
            }, ModalityState.any());
            return done.get();
        }, title + " through " + id, 75);
        onEdt(() -> {
            var document = editor.getDocument();
            String expected = cancel ? SOURCE : extract ? SOURCE.replace("void main()", """
                float getGain(in float a) {
                    return max(a * 2.0, 0.25);
                }

                void main()""").replace("gain = max(a * 2.0, 0.25)", "gain = getGain(a)")
                : SOURCE.replace("float gain = max(a * 2.0, 0.25);", "").replace("gain", "float(max(a * 2.0, 0.25))");
            check(document.getText().equals(expected), id + " result\n" + document.getText());
            if (!cancel) {
                com.intellij.openapi.command.undo.UndoManager.getInstance(p).undo(managerEditor(p, file));
                PsiDocumentManager.getInstance(p).commitAllDocuments();
                check(SOURCE.equals(document.getText()), id + " undo");
            }
            return true;
        });
    }
    private static FileEditor managerEditor(Project p, PsiFile file) {
        return FileEditorManager.getInstance(p).getSelectedEditor(file.getVirtualFile());
    }
}
