package com.glslsupport.ide;

import com.glslsupport.lang.Formatting;
import com.glslsupport.lang.Formatting.Brace;
import com.glslsupport.lang.Formatting.Space;
import com.intellij.application.options.*;
import com.intellij.lang.Language;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.codeStyle.*;
import java.util.EnumSet;
import java.util.HashSet;
import org.jetbrains.annotations.NotNull;

public final class GlslCodeStyle extends LanguageCodeStyleSettingsProvider {
    private static final Key<Boolean> PREVIEW = Key.create("glsl.code.style.preview");

    @Override
    public @NotNull PsiFile createFileFromText(@NotNull Project project, @NotNull String text) {
        var sample = sampleFile(project, text);
        sample.putUserData(PREVIEW, true);
        return sample;
    }

    private static PsiFile sampleFile(Project project, String text) {
        return PsiFileFactory.getInstance(project).createFileFromText(
            "preview.glsl", GlslLanguage.Type.INSTANCE, text, 0, false);
    }

    static boolean isPreview(PsiFile file) {
        return !file.isPhysical() && Boolean.TRUE.equals(file.getUserData(PREVIEW));
    }

    static void formatPreview(PsiFile file, CodeStyleSettings staged) {
        // CodeStyleAbstractPanel displays the temporary PSI text after formatting. Its editor
        // document can still contain the previous preview and is not bound to this file.
        String source = file.getText();
        String formatted = Formatting.format(source, 0, source.length(), forFile(staged, file)).replacement();
        if (!source.equals(formatted)) {
            var replacement = sampleFile(file.getProject(), formatted);
            file.getNode().replaceAllChildrenToChildrenOf(replacement.getNode());
        }
    }

    static Formatting.Style forFile(CodeStyleSettings settings, PsiFile file) {
        var indent = settings.getIndentOptionsByFile(file);
        var common = settings.getCommonSettings(GlslLanguage.INSTANCE);
        var spaced = new HashSet<String>();
        if (common.SPACE_BEFORE_IF_PARENTHESES) spaced.add("if");
        if (common.SPACE_BEFORE_FOR_PARENTHESES) spaced.add("for");
        if (common.SPACE_BEFORE_WHILE_PARENTHESES) spaced.add("while");
        if (common.SPACE_BEFORE_SWITCH_PARENTHESES) spaced.add("switch");
        var spaces = EnumSet.noneOf(Space.class);
        if (common.SPACE_AROUND_ASSIGNMENT_OPERATORS) spaces.add(Space.ASSIGNMENT);
        if (common.SPACE_AROUND_LOGICAL_OPERATORS) spaces.add(Space.LOGICAL);
        if (common.SPACE_AROUND_EQUALITY_OPERATORS) spaces.add(Space.EQUALITY);
        if (common.SPACE_AROUND_RELATIONAL_OPERATORS) spaces.add(Space.RELATIONAL);
        if (common.SPACE_AROUND_BITWISE_OPERATORS) spaces.add(Space.BITWISE);
        if (common.SPACE_AROUND_ADDITIVE_OPERATORS) spaces.add(Space.ADDITIVE);
        if (common.SPACE_AROUND_MULTIPLICATIVE_OPERATORS) spaces.add(Space.MULTIPLICATIVE);
        if (common.SPACE_AROUND_SHIFT_OPERATORS) spaces.add(Space.SHIFT);
        if (common.SPACE_BEFORE_COMMA) spaces.add(Space.BEFORE_COMMA);
        if (common.SPACE_AFTER_COMMA) spaces.add(Space.AFTER_COMMA);
        if (common.SPACE_BEFORE_SEMICOLON) spaces.add(Space.BEFORE_SEMICOLON);
        if (common.SPACE_AFTER_SEMICOLON) spaces.add(Space.AFTER_SEMICOLON);
        if (common.SPACE_BEFORE_QUEST) spaces.add(Space.BEFORE_QUESTION);
        if (common.SPACE_AFTER_QUEST) spaces.add(Space.AFTER_QUESTION);
        if (common.SPACE_BEFORE_COLON) spaces.add(Space.BEFORE_COLON);
        if (common.SPACE_AFTER_COLON) spaces.add(Space.AFTER_COLON);
        if (common.SPACE_BEFORE_METHOD_PARENTHESES) spaces.add(Space.BEFORE_METHOD);
        if (common.SPACE_BEFORE_METHOD_CALL_PARENTHESES) spaces.add(Space.BEFORE_CALL);
        if (common.SPACE_WITHIN_METHOD_PARENTHESES) spaces.add(Space.IN_METHOD);
        if (common.SPACE_WITHIN_METHOD_CALL_PARENTHESES) spaces.add(Space.IN_CALL);
        if (common.SPACE_WITHIN_PARENTHESES) spaces.add(Space.IN_GROUP);
        if (common.SPACE_WITHIN_BRACKETS) spaces.add(Space.IN_BRACKETS);
        return new Formatting.Style(
            new Formatting.Indent(indent.INDENT_SIZE, indent.CONTINUATION_INDENT_SIZE, indent.USE_TAB_CHARACTER,
                indent.TAB_SIZE, common.ALIGN_MULTILINE_PARAMETERS, common.ALIGN_MULTILINE_PARAMETERS_IN_CALLS,
                common.INDENT_CASE_FROM_SWITCH),
            new Formatting.Blocks(brace(common.METHOD_BRACE_STYLE), brace(common.CLASS_BRACE_STYLE),
                brace(common.BRACE_STYLE), common.ELSE_ON_NEW_LINE, common.WHILE_ON_NEW_LINE,
                common.KEEP_BLANK_LINES_IN_DECLARATIONS, common.KEEP_BLANK_LINES_IN_CODE),
            spaces, spaced);
    }
    private static Brace brace(int value) {
        return switch (value) {
            case CommonCodeStyleSettings.NEXT_LINE -> Brace.NEXT_LINE;
            case CommonCodeStyleSettings.NEXT_LINE_SHIFTED -> Brace.SHIFTED;
            case CommonCodeStyleSettings.NEXT_LINE_SHIFTED2 -> Brace.SHIFTED_TWICE;
            case CommonCodeStyleSettings.NEXT_LINE_IF_WRAPPED -> Brace.IF_WRAPPED;
            default -> Brace.SAME_LINE;
        };
    }
    @Override
    protected void customizeDefaults(@NotNull CommonCodeStyleSettings common,
                                     @NotNull CommonCodeStyleSettings.IndentOptions indent) {
        indent.CONTINUATION_INDENT_SIZE = 4;
        common.ALIGN_MULTILINE_PARAMETERS = false;
        common.ALIGN_MULTILINE_PARAMETERS_IN_CALLS = false;
        common.KEEP_BLANK_LINES_IN_DECLARATIONS = 1;
        common.KEEP_BLANK_LINES_IN_CODE = 1;
    }
    public @NotNull Language getLanguage() {
        return GlslLanguage.INSTANCE;
    }
    public String getConfigurableDisplayName() {
        return "GLSL";
    }
    public IndentOptionsEditor getIndentOptionsEditor() {
        return new SmartIndentOptionsEditor(this);
    }
    public void customizeSettings(@NotNull CodeStyleSettingsCustomizable options, @NotNull SettingsType type) {
        if (type == SettingsType.INDENT_SETTINGS)
            options.showStandardOptions("USE_TAB_CHARACTER", "TAB_SIZE", "INDENT_SIZE", "CONTINUATION_INDENT_SIZE");
        if (type == SettingsType.SPACING_SETTINGS)
            options.showStandardOptions(
                "SPACE_AROUND_ASSIGNMENT_OPERATORS", "SPACE_AROUND_LOGICAL_OPERATORS",
                "SPACE_AROUND_EQUALITY_OPERATORS", "SPACE_AROUND_RELATIONAL_OPERATORS",
                "SPACE_AROUND_BITWISE_OPERATORS", "SPACE_AROUND_ADDITIVE_OPERATORS",
                "SPACE_AROUND_MULTIPLICATIVE_OPERATORS", "SPACE_AROUND_SHIFT_OPERATORS",
                "SPACE_BEFORE_COMMA", "SPACE_AFTER_COMMA",
                "SPACE_BEFORE_SEMICOLON", "SPACE_AFTER_SEMICOLON",
                "SPACE_BEFORE_QUEST", "SPACE_AFTER_QUEST",
                "SPACE_BEFORE_COLON", "SPACE_AFTER_COLON",
                "SPACE_BEFORE_METHOD_PARENTHESES", "SPACE_BEFORE_METHOD_CALL_PARENTHESES",
                "SPACE_WITHIN_METHOD_PARENTHESES", "SPACE_WITHIN_METHOD_CALL_PARENTHESES",
                "SPACE_WITHIN_PARENTHESES", "SPACE_WITHIN_BRACKETS",
                "SPACE_BEFORE_IF_PARENTHESES", "SPACE_BEFORE_FOR_PARENTHESES", "SPACE_BEFORE_WHILE_PARENTHESES",
                "SPACE_BEFORE_SWITCH_PARENTHESES");
        if (type == SettingsType.WRAPPING_AND_BRACES_SETTINGS) {
            options.showStandardOptions("METHOD_BRACE_STYLE", "CLASS_BRACE_STYLE", "BRACE_STYLE",
                "ELSE_ON_NEW_LINE", "WHILE_ON_NEW_LINE", "INDENT_CASE_FROM_SWITCH",
                "ALIGN_MULTILINE_PARAMETERS", "ALIGN_MULTILINE_PARAMETERS_IN_CALLS");
            options.renameStandardOption("CLASS_BRACE_STYLE", "Structs and interface blocks");
            options.renameStandardOption("METHOD_BRACE_STYLE", "Functions");
            options.renameStandardOption("BRACE_STYLE", "Control statements");
        }
        if (type == SettingsType.BLANK_LINES_SETTINGS)
            options.showStandardOptions("KEEP_BLANK_LINES_IN_DECLARATIONS", "KEEP_BLANK_LINES_IN_CODE");
    }
    public @NotNull CodeStyleConfigurable createConfigurable(@NotNull CodeStyleSettings settings, @NotNull CodeStyleSettings original) {
        return new CodeStyleAbstractConfigurable(settings, original, "GLSL") {
            protected CodeStyleAbstractPanel createPanel(CodeStyleSettings editable) {
                return new TabbedLanguageCodeStylePanel(GlslLanguage.INSTANCE, getCurrentSettings(), editable) {
                    protected void initTabs(CodeStyleSettings values) {
                        addIndentOptionsTab(values);
                        addSpacesTab(values);
                        addWrappingAndBracesTab(values);
                        addBlankLinesTab(values);
                    }
                };
            }
        };
    }
    public String getCodeSample(@NotNull SettingsType type) {
        return """
            #version 460 core
            layout(location = 0) out vec4 color;
            struct Light {
                vec3 tint;
            };


            vec3 shade(vec3 rgb,
                float gain) {
                return rgb * gain;
            }

            void main() {
                vec3 rgb = vec3(0.25, 0.5, 1.0);
                for (int i = 0; i < 3; ++i) {
                    if (rgb[i] > 0.0 && i != 2) {
                        rgb[i] *= 0.5;
                    } else {
                        rgb[i] = 0.0;
                    }
                }


                int mode = int(rgb.x) & 3;
                do {
                    --mode;
                } while (mode > 0);
                switch (mode) {
                    case 0:
                        rgb = shade(rgb,
                            (rgb.g + rgb.b) * 0.5);
                        break;
                    default:
                        rgb = vec3(0.0);
                }
                color = vec4(rgb, mode == 0 ? 1.0 : 0.5);
            }
            """;
    }
}
