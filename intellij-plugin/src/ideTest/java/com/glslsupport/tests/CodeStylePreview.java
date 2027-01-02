package com.glslsupport.tests;

import static com.glslsupport.tests.IdeSmoke.*;

import com.glslsupport.ide.*;
import com.intellij.application.options.CodeStyle;
import com.intellij.application.options.CodeStyleAbstractConfigurable;
import com.intellij.application.options.codeStyle.CodeStyleSchemesModel;
import com.intellij.formatting.service.AbstractDocumentFormattingService;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.application.options.codeStyle.CodeStyleSchemesModelListener;
import com.intellij.psi.codeStyle.*;
import com.intellij.util.ui.UIUtil;
import java.util.*;
import javax.swing.*;

final class CodeStylePreview {
    private CodeStylePreview() {}

    /** The panel reads the sample file after reformat. The displayed document can contain the previous sample. */
    static void verify(Project project, GlslCodeStyle provider) {
        var saved = CodeStyle.getSettings(project);
        var config = Settings.of(project).getState();
        boolean format = config.format, range = config.range;
        try {
            config.format = config.range = false;
            var doc = EditorFactory.getInstance().createDocument("previous preview");
            String sample = "void main(){\n\n\nfloat x=1.;\n}";
            for (int size : List.of(2, 6, 2)) {
                var style = saved.clone();
                var common = style.getCommonSettings(GlslLanguage.INSTANCE);
                Objects.requireNonNull(common.getIndentOptions()).INDENT_SIZE = size;
                common.getIndentOptions().USE_TAB_CHARACTER = false;
                common.METHOD_BRACE_STYLE = size == 2 ? CommonCodeStyleSettings.NEXT_LINE :
                    CommonCodeStyleSettings.END_OF_LINE;
                common.SPACE_AROUND_ASSIGNMENT_OPERATORS = size == 2;
                common.KEEP_BLANK_LINES_IN_CODE = size == 2 ? 0 : 1;
                var file = provider.createFileFromText(project, sample);
                check(!file.isPhysical(), "preview must stay in memory");
                AbstractDocumentFormattingService.setDocument(file, doc);
                CodeStyle.doWithTemporarySettings(project, style, () ->
                    WriteCommandAction.runWriteCommandAction(project, () -> {
                        CodeStyleManager.getInstance(project).reformat(file);
                    }));
                String expected = size == 2 ? "void main()\n{\n  float x = 1.;\n}" :
                    "void main() {\n\n      float x=1.;\n}";
                check(file.getText().equals(expected), "GLSL preview for indent " + size + ": " + file.getText());
                check(doc.getText().equals("previous preview"), "formatter wrote directly to preview editor");
            }
        } finally {
            config.format = format;
            config.range = range;
        }
    }

    private record Preview(DialogWrapper dialog, CodeStyleAbstractConfigurable page, CodeStyleSettings saved) {}

    /** Change the visible Indent control without applying the scheme or calling the formatter. */
    static void live(Project project) throws InterruptedException {
        var preview = onEdt(() -> {
            var model = new CodeStyleSchemesModel(project);
            model.reset();
            var saved = CodeStyle.getSettings(project).clone();
            var indent = Objects.requireNonNull(saved.getCommonSettings(GlslLanguage.INSTANCE).getIndentOptions());
            indent.INDENT_SIZE = 3;
            indent.USE_TAB_CHARACTER = false;
            var page = (CodeStyleAbstractConfigurable)new GlslCodeStyle().createConfigurable(saved, saved.clone());
            var component = Objects.requireNonNull(page.createComponent());
            var dialog = new DialogWrapper(project, false) {
                {
                    setTitle("GLSL Code Style");
                    setModal(false);
                    init();
                }
                @Override protected JComponent createCenterPanel() { return component; }
            };
            page.setModel(model);
            page.reset();
            model.setUiEventsEnabled(true);
            // Forward the same scheme notification the IDE's enclosing Code Style settings page uses.
            model.addListener(new CodeStyleSchemesModelListener() {
                @Override public void beforeCurrentSettingsChanged() { page.onSomethingChanged(); }
            });
            dialog.show();
            return new Preview(dialog, page, saved);
        });
        try {
            var field = onEdt(() -> UIUtil.findComponentsOfType(preview.dialog().getRootPane(), JTextField.class).stream()
                .filter(f -> f.isShowing() && f.isEditable() && f.getText().equals("3")).findFirst().orElseThrow());
            for (int size : List.of(2, 6, 3)) {
                onEdt(() -> { field.setText(Integer.toString(size)); return null; });
                String line = "\n" + " ".repeat(size) + "vec3 rgb =";
                await(() -> onEdt(() -> Arrays.stream(EditorFactory.getInstance().getAllEditors())
                    .filter(e -> e.getComponent().isShowing() &&
                        SwingUtilities.isDescendingFrom(e.getComponent(), preview.dialog().getRootPane()))
                    .anyMatch(e -> e.getDocument().getText().contains(line))), "live GLSL indent " + size, 10);
                check(onEdt(() -> preview.saved().getCommonSettings(GlslLanguage.INSTANCE).getIndentOptions().INDENT_SIZE)
                    == 3, "preview applied the draft to saved settings");
            }
        } finally {
            onEdt(() -> {
                preview.dialog().close(DialogWrapper.CANCEL_EXIT_CODE);
                preview.page().disposeUIResources();
                return null;
            });
        }
    }
}
