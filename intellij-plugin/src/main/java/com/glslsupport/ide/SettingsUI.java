package com.glslsupport.ide;

import com.glslsupport.lang.ShaderConfig;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.options.*;
import com.intellij.openapi.project.Project;
import com.intellij.profile.codeInspection.ui.ErrorsConfigurable;
import com.intellij.ui.components.*;
import java.awt.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;

public final class SettingsUI implements SearchableConfigurable {
    static final String[] TARGETS = {
        "OpenGL", "Vulkan 1.0", "Vulkan 1.1", "Vulkan 1.2", "Vulkan 1.3", "Vulkan 1.4"};
    static int target(String text) {
        for (int i = 1; i < TARGETS.length; i++)
            if (TARGETS[i].equals(text))
                return 9 + i;
        return 0;
    }
    static String target(int value) {
        return value >= 10 && value <= 14 ? TARGETS[value - 9] : TARGETS[0];
    }
    static final class Grid extends JPanel {
        final DefaultTableModel data;
        final JTable table;
        final JPanel rowButtons = new JPanel(new FlowLayout(FlowLayout.LEADING, 3, 0));
        final JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 3, 0));
        java.util.function.IntPredicate editableColumn = c -> true;
        Grid(String... columns) {
            super(new BorderLayout(0, 4));
            data = new DefaultTableModel(columns, 0) {
                public boolean isCellEditable(int r, int c) {
                    return editableColumn.test(c);
                }
            };
            table = new com.intellij.ui.table.JBTable(data);
            table.setFillsViewportHeight(true);
            add(new JBScrollPane(table));
            buttons.add(rowButtons);
            for (String label : List.of("Add", "Remove", "Up", "Down")) {
                var icon = switch (label) {
                    case "Add" -> com.intellij.icons.AllIcons.General.Add;
                    case "Remove" -> com.intellij.icons.AllIcons.General.Remove;
                    case "Up" -> com.intellij.icons.AllIcons.Actions.MoveUp;
                    default -> com.intellij.icons.AllIcons.Actions.MoveDown;
                };
                var b = new JButton(icon);
                b.setToolTipText(label);
                b.getAccessibleContext().setAccessibleName(label);
                b.addActionListener(e -> {
                    commit();
                    int row = table.getSelectedRow();
                    switch (label) {
                        case "Add" -> {
                            data.addRow(new String[columns.length]);
                            table.setRowSelectionInterval(data.getRowCount() - 1, data.getRowCount() - 1);
                        }
                        case "Remove" -> {
                            if (row >= 0)
                                data.removeRow(row);
                        }
                        default -> {
                            int next = row + (label.equals("Up") ? -1 : 1);
                            if (row >= 0 && next >= 0 && next < data.getRowCount()) {
                                data.moveRow(row, row, next);
                                table.setRowSelectionInterval(next, next);
                            }
                        }
                    }
                });
                rowButtons.add(b);
            }
            add(buttons, BorderLayout.SOUTH);
        }
        void button(String name, Runnable run) {
            var b = new JButton(name);
            b.addActionListener(e -> {
                commit();
                run.run();
            });
            buttons.add(b);
        }
        void commit() {
            if (table.isEditing())
                table.getCellEditor().stopCellEditing();
        }
        String get(int r, int c) {
            return Objects.toString(data.getValueAt(r, c), "").strip();
        }
        void rows(Collection<String[]> rows) {
            data.setRowCount(0);
            for (var row : rows) data.addRow(row);
        }
        List<String[]> rows() {
            var values = new ArrayList<String[]>();
            for (int i = 0; i < data.getRowCount(); i++) {
                String[] r = new String[data.getColumnCount()];
                for (int j = 0; j < r.length; j++) r[j] = get(i, j);
                if (!r[0].isBlank())
                    values.add(r);
            }
            return values;
        }
    }
    private final Project project;
    private record Entry(Class<? extends Page> type, String name, String description) {}
    private static final List<Entry> PAGES = List.of(
        new Entry(Editor.class, "Editor", "Diagnostics, completion, hints, highlighting and formatting"),
        new Entry(Targets.class, "Targets", "Default compiler target, shader stage and path overrides"),
        new Entry(Includes.class, "Includes", "GLSL #include support and header search order"),
        new Entry(StageMacros.class, "Stage Macros", "Macro names associated with each shader stage"),
        new Entry(Pipelines.class, "Pipelines", "Pipeline stages, shader variants and macro overrides"));

    public SettingsUI(Project project) {
        this.project = project;
    }
    @Override public String getId() { return "glslsupport.settings"; }
    @Override public String getDisplayName() { return "GLSL Support"; }
    @Override public boolean isModified() { return false; }
    @Override public void apply() {}

    @Override public JComponent createComponent() {
        var panel = form();
        for (var page : PAGES) {
            var link = new ActionLink(page.name());
            link.setAlignmentX(Component.LEFT_ALIGNMENT);
            link.addActionListener(event -> {
                var data = com.intellij.ide.DataManager.getInstance().getDataContext(link);
                var settings = com.intellij.openapi.options.ex.Settings.KEY.getData(data);
                var child = settings == null ? null : settings.find(page.type());
                if (child != null) settings.select(child);
                else ShowSettingsUtil.getInstance().showSettingsDialog(project, page.type());
            });
            panel.add(link);
            var description = new JBLabel(page.description);
            description.setAlignmentX(Component.LEFT_ALIGNMENT);
            panel.add(description);
            panel.add(Box.createVerticalStrut(14));
        }
        return panel;
    }
    static void openIncludes(Project project) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, Includes.class);
    }
    static void openPipelines(Project project) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, Pipelines.class);
    }

    static JPanel form() {
        var p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }
    static JPanel row(String label, JComponent control) {
        var p = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 4));
        p.add(new JBLabel(label));
        p.add(control);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }
    private static void browse(
        Grid grid, ShaderChoices choices, com.intellij.openapi.fileChooser.FileChooserDescriptor descriptor) {
        grid.button("Browse…", () -> {
            int r = grid.table.getSelectedRow();
            String path = choices.browse(grid, r < 0 ? "" : grid.get(r, 0), descriptor);
            if (path == null)
                return;
            if (r < 0) {
                grid.data.addRow(new String[grid.data.getColumnCount()]);
                r = grid.data.getRowCount() - 1;
            }
            grid.data.setValueAt(path, r, 0);
            grid.table.setRowSelectionInterval(r, r);
        });
    }

    /** One set of drafts per Settings dialog. Reset and disposal belong to each child page. */
    public abstract static class Page implements SearchableConfigurable, Configurable.NoScroll {
        final Project project;
        private final String id;
        private com.intellij.openapi.options.ex.Settings dialog;
        private JComponent panel;
        private List<?> baseline;
        Page(Project project, String suffix) {
            this.project = project;
            id = "glslsupport.settings." + suffix;
        }
        @Override public final String getId() { return id; }
        @Override public final String getDisplayName() {
            return PAGES.stream().filter(e -> e.type() == getClass()).findFirst().orElseThrow().name();
        }
        @Override public final JComponent createComponent() {
            if (panel == null) {
                panel = build();
                panel.addHierarchyListener(e -> {
                    if (panel != null && panel.isShowing() && dialog == null) {
                        var data = com.intellij.ide.DataManager.getInstance().getDataContext(panel);
                        dialog = com.intellij.openapi.options.ex.Settings.KEY.getData(data);
                    }
                });
                reset();
            }
            return panel;
        }
        @Override public final boolean isModified() {
            return panel != null && (editing() || !snapshot().equals(baseline));
        }
        @Override public final void reset() {
            if (panel == null) return;
            load(Settings.of(project).getState());
            saved();
        }
        @Override public final void apply() throws ConfigurationException {
            if (!isModified()) return;
            var pages = new LinkedHashSet<Page>();
            pages.add(this);
            if (dialog != null) {
                for (var entry : PAGES) {
                    var sibling = dialog.find(entry.type());
                    if (sibling != null && sibling.isModified()) pages.add(sibling);
                }
            }
            applyChanges(pages);
        }
        @Override public final void disposeUIResources() {
            panel = null;
            dialog = null;
            baseline = null;
            release();
        }
        final void saved() { baseline = snapshot(); }
        abstract JComponent build();
        abstract void load(Settings.Data d);
        abstract void release();
        boolean editing() { return false; }
        List<?> snapshot() { return List.of(); }
        ConfigurationException error(String message) {
            var ex = new ConfigurationException(message);
            ex.setOriginator(this);
            return ex;
        }
    }

    public static final class Editor extends Page {
        private final Map<String, JCheckBox> flags = new LinkedHashMap<>();
        private JBTextField ignoredPrefix;
        private JComboBox<String> delay;

        public Editor(Project project) {
            super(project, "editor");
        }
        @Override JComponent build() {
            ignoredPrefix = new JBTextField(15);
            delay = new JComboBox<>(new String[] {
                "After each edit", "5 seconds", "6 seconds", "7 seconds", "8 seconds", "9 seconds", "10 seconds"});
            var editor = form();
            flags.clear();
            editor.add(new com.intellij.ui.TitledSeparator("Analysis"));
            option(editor, "diagnostics", "Compiler diagnostics");
            var diagnostics = flags.get("diagnostics");
            diagnostics.addItemListener(e -> delay.setEnabled(diagnostics.isSelected()));
            delay.setEnabled(false);
            delay.setToolTipText("Requires compiler diagnostics");
            editor.add(row("Validate after typing", delay));
            var prefixRow = row("Ignore unused names starting with", ignoredPrefix);
            prefixRow.add(new JBLabel("e.g. unused_"));
            editor.add(prefixRow);
            var inspections = new ActionLink("Configure GLSL inspection severity and scope…");
            inspections.setToolTipText("Editor → Inspections → GLSL");
            inspections.addActionListener(e -> openInspections(inspections));
            inspections.setAlignmentX(Component.LEFT_ALIGNMENT);
            editor.add(inspections);
            option(editor, "semantic", "Semantic highlighting");
            option(editor, "dimInactive", "Dim inactive preprocessor branches", "semantic");
            option(editor, "dimUnreachable", "Dim unreachable statements", "semantic");
            editor.add(new com.intellij.ui.TitledSeparator("Completion and hints"));
            option(editor, "builtins", "Built-in completion");
            option(editor, "insertParentheses", "Insert parentheses on function completion");
            option(editor, "inlays", "Parameter hints");
            option(editor, "literalHintsOnly", "Show parameter hints only for literals", "inlays");
            option(editor, "signatures", "Signature help");
            option(editor, "colors", "Color previews");
            editor.add(new com.intellij.ui.TitledSeparator("Folding and formatting"));
            option(editor, "foldDirectives", "Fold conditional regions");
            option(editor, "foldComments", "Fold multiline comments");
            option(editor, "format", "Code formatting");
            option(editor, "range", "Selection formatting");
            option(editor, "onType", "On-type formatting");
            ignoredPrefix.setToolTipText("Only affects unused local variables and input parameters, for example unused_");
            ignoredPrefix.getAccessibleContext().setAccessibleName("Ignore unused names starting with");
            var scroll = new JBScrollPane(editor);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            return scroll;
        }
        private void openInspections(JComponent link) {
            var data = com.intellij.ide.DataManager.getInstance().getDataContext(link);
            var dialog = com.intellij.openapi.options.ex.Settings.KEY.getData(data);
            if (dialog != null) {
                var page = dialog.find(ErrorsConfigurable.class);
                if (page != null) {
                    dialog.select(page).doWhenDone(() -> page.selectInspectionGroup(new String[]{"GLSL"}));
                    return;
                }
            }
            ShowSettingsUtil.getInstance().showSettingsDialog(project, ErrorsConfigurable.class,
                page -> page.selectInspectionGroup(new String[]{"GLSL"}));
        }
        private void option(JPanel editor, String key, String label) {
            var box = new JCheckBox(label);
            flags.put(key, box);
            editor.add(box);
        }
        private void option(JPanel editor, String key, String label, String parent) {
            option(editor, key, label);
            var child = flags.get(key);
            child.setBorder(BorderFactory.createEmptyBorder(0, 20, 0, 0));
            var control = flags.get(parent);
            child.setToolTipText("Requires " + control.getText().toLowerCase(Locale.ROOT));
            child.setEnabled(control.isSelected());
            control.addItemListener(e -> child.setEnabled(control.isSelected()));
        }
        @Override void load(Settings.Data d) {
            delay.setSelectedIndex(d.validationDelaySeconds == 0 ? 0 : Math.clamp(d.validationDelaySeconds, 5, 10) - 4);
            ignoredPrefix.setText(d.ignoredUnusedPrefix);
            flags.get("diagnostics").setSelected(d.diagnostics);
            flags.get("semantic").setSelected(d.semantic);
            flags.get("dimInactive").setSelected(d.dimInactive);
            flags.get("dimUnreachable").setSelected(d.dimUnreachable);
            flags.get("builtins").setSelected(d.builtins);
            flags.get("insertParentheses").setSelected(d.insertParentheses);
            flags.get("inlays").setSelected(d.inlays);
            flags.get("literalHintsOnly").setSelected(d.literalHintsOnly);
            flags.get("signatures").setSelected(d.signatures);
            flags.get("colors").setSelected(d.colors);
            flags.get("foldDirectives").setSelected(d.foldDirectives);
            flags.get("foldComments").setSelected(d.foldComments);
            flags.get("format").setSelected(d.format);
            flags.get("range").setSelected(d.range);
            flags.get("onType").setSelected(d.onType);
        }
        @Override List<?> snapshot() {
            return List.of(delay.getSelectedIndex(), ignoredPrefix.getText(),
                flags.values().stream().map(AbstractButton::isSelected).toList());
        }
        int delaySeconds() { return delay.getSelectedIndex() == 0 ? 0 : 4 + delay.getSelectedIndex(); }
        boolean revalidate(Settings.Data d) {
            return d.validationDelaySeconds != delaySeconds() || d.diagnostics != flags.get("diagnostics").isSelected();
        }
        String prefix() throws ConfigurationException {
            String value = ignoredPrefix.getText().strip();
            if (!value.isEmpty() && !value.matches("[A-Za-z_][A-Za-z_0-9]*"))
                throw error("Enter a GLSL identifier prefix such as unused_ or leave the field empty.");
            return value;
        }
        void save(Settings.Data d, String prefix) {
            d.validationDelaySeconds = delaySeconds();
            d.ignoredUnusedPrefix = prefix;
            ignoredPrefix.setText(prefix);
            d.diagnostics = flags.get("diagnostics").isSelected();
            d.semantic = flags.get("semantic").isSelected();
            d.dimInactive = flags.get("dimInactive").isSelected();
            d.dimUnreachable = flags.get("dimUnreachable").isSelected();
            d.builtins = flags.get("builtins").isSelected();
            d.insertParentheses = flags.get("insertParentheses").isSelected();
            d.inlays = flags.get("inlays").isSelected();
            d.literalHintsOnly = flags.get("literalHintsOnly").isSelected();
            d.signatures = flags.get("signatures").isSelected();
            d.colors = flags.get("colors").isSelected();
            d.foldDirectives = flags.get("foldDirectives").isSelected();
            d.foldComments = flags.get("foldComments").isSelected();
            d.format = flags.get("format").isSelected();
            d.range = flags.get("range").isSelected();
            d.onType = flags.get("onType").isSelected();
        }
        @Override void release() {
            flags.clear();
            ignoredPrefix = null;
            delay = null;
        }
    }

    public abstract static class GridPage extends Page {
        Grid grid;
        GridPage(Project project, String id) {
            super(project, id);
        }
        @Override boolean editing() { return grid.table.isEditing(); }
        @Override List<?> snapshot() { return grid.rows().stream().map(List::of).toList(); }
        @Override void release() { grid = null; }
    }

    public static final class Targets extends GridPage {
        JComboBox<String> target;
        JComboBox<ShaderConfig.Stage> stage;
        public Targets(Project project) {
            super(project, "targets");
        }
        @Override JComponent build() {
            target = new JComboBox<>(TARGETS);
            stage = new JComboBox<>(ShaderConfig.Stage.values());
            grid = new Grid("Folder or file", "Target");
            var choices = new ShaderChoices(project);
            choices.complete(grid.table, 0, row -> "", choices::files);
            browse(grid, choices, com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleFileOrDir());
            grid.data.addTableModelListener(ev -> {
                int r = ev.getFirstRow();
                if (ev.getType() == javax.swing.event.TableModelEvent.UPDATE && ev.getColumn() == 0
                    && r < grid.data.getRowCount() && !grid.get(r, 0).isEmpty() && grid.get(r, 1).isEmpty())
                    grid.data.setValueAt(target(choices.suggestedTarget(grid.get(r, 0))), r, 1);
            });
            var general = new JPanel(new BorderLayout(6, 8));
            var head = form();
            head.add(row("Default target", target));
            head.add(row("Fallback shader stage", stage));
            general.add(head, BorderLayout.NORTH);
            general.add(grid, BorderLayout.CENTER);
            var choicesBox = new JComboBox<>(TARGETS);
            com.intellij.ui.ComboboxSpeedSearch.installOn(choicesBox);
            grid.table.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(choicesBox));
            return general;
        }
        @Override List<?> snapshot() { return List.of(target.getSelectedItem(), stage.getSelectedItem(), super.snapshot()); }
        @Override void load(Settings.Data d) {
            target.setSelectedItem(target(d.target));
            stage.setSelectedItem(Objects.requireNonNullElse(Settings.stage(d.fallback), ShaderConfig.Stage.VERTEX));
            grid.rows(d.targets.entrySet().stream().map(e -> new String[]{e.getKey(), target(e.getValue())}).toList());
        }
        @Override void release() {
            super.release();
            stage = null;
            target = null;
        }
    }
    public static final class Includes extends GridPage {
        JCheckBox enabled;
        public Includes(Project project) {
            super(project, "includes");
        }
        @Override JComponent build() {
            grid = new Grid("Include directory");
            browse(grid, new ShaderChoices(project), com.intellij.openapi.fileChooser.FileChooserDescriptorFactory.singleDir());
            enabled = new JCheckBox("Enable GLSL #include support");
            enabled.addItemListener(event -> {
                grid.commit();
                enableDirectories();
            });
            var panel = new JPanel(new BorderLayout(0, 8));
            var description = form();
            description.add(enabled);
            description.add(new JBLabel("<html>Quoted paths search beside the shader first."
                + "<br>Angle brackets search only the directories below.</html>"));
            panel.add(description, BorderLayout.NORTH);
            panel.add(grid, BorderLayout.CENTER);
            return panel;
        }
        void enableDirectories() {
            grid.table.setEnabled(enabled.isSelected());
            for (var button : grid.buttons.getComponents()) button.setEnabled(enabled.isSelected());
            for (var button : grid.rowButtons.getComponents()) button.setEnabled(enabled.isSelected());
        }
        @Override List<?> snapshot() { return List.of(enabled.isSelected(), super.snapshot()); }
        @Override void load(Settings.Data d) {
            enabled.setSelected(d.includesEnabled);
            enableDirectories();
            grid.rows(d.includes.stream().map(v -> new String[]{v}).toList());
        }
        @Override void release() {
            super.release();
            enabled = null;
        }
    }
    public static final class StageMacros extends GridPage {
        public StageMacros(Project project) {
            super(project, "stageMacros");
        }
        @Override JComponent build() {
            grid = new Grid("Macro", "Shader stage");
            var stages = Arrays.stream(ShaderConfig.Stage.values()).map(Enum::name).toArray(String[]::new);
            grid.table.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(new JComboBox<>(stages)));
            return grid;
        }
        @Override void load(Settings.Data d) {
            grid.rows(d.stageMacros.entrySet().stream().map(e -> new String[]{e.getKey(), e.getValue()}).toList());
        }
    }
    public static final class Pipelines extends Page {
        PipelinePanel panel;
        public Pipelines(Project project) {
            super(project, "pipelines");
        }
        @Override JComponent build() {
            panel = new PipelinePanel(project, new ShaderChoices(project));
            return panel;
        }
        @Override void load(Settings.Data d) { panel.reset(); }
        @Override boolean editing() { return panel.modified(); }
        @Override void release() { panel = null; }
    }

    /** The IDE calls apply on each changed page. Validate all open drafts before the first write. */
    public static void applyChanges(Collection<? extends Page> pages) throws ConfigurationException {
        if (pages.isEmpty()) return;
        var project = pages.iterator().next().project;
        var changed = new LinkedHashMap<Class<? extends Page>, Page>();
        for (var page : pages) {
            if (page.project != project) throw new ConfigurationException("Cannot combine projects");
            if (page instanceof GridPage table && table.grid != null) table.grid.commit();
            if (page.isModified()) changed.put(page.getClass(), page);
        }
        if (changed.isEmpty()) return;
        var editor = (Editor)changed.get(Editor.class);
        var targets = (Targets)changed.get(Targets.class);
        var macros = (StageMacros)changed.get(StageMacros.class);
        var includes = (Includes)changed.get(Includes.class);
        var pipelines = (Pipelines)changed.get(Pipelines.class);
        var settings = Settings.of(project);
        var data = settings.getState();
        String prefix = editor != null ? editor.prefix() : data.ignoredUnusedPrefix;
        String fallback = data.fallback;
        var definitions = data.stageMacros;
        if (macros != null) {
            definitions = new LinkedHashMap<>();
            for (var row : macros.grid.rows()) {
                if (!row[0].matches("[A-Za-z_]\\w*")) throw macros.error("Invalid macro name " + row[0]);
                if (Settings.stage(row[1]) == null) throw macros.error("Select a stage for macro " + row[0]);
                if (definitions.put(row[0], row[1]) != null) throw macros.error("Repeated macro " + row[0]);
            }
        }
        if (targets != null) {
            for (var row : targets.grid.rows())
                if (!Arrays.asList(TARGETS).contains(row[1])) throw targets.error("Choose a target for " + row[0]);
            fallback = Objects.requireNonNull(targets.stage.getSelectedItem()).toString();
        }
        boolean revalidate = editor == null || changed.size() > 1 || editor.revalidate(data);
        if (pipelines != null) {
            try {
                pipelines.panel.apply(fallback, definitions);
            } catch (ConfigurationException ex) {
                ex.setOriginator(pipelines);
                throw ex;
            }
        } else if (!fallback.equals(data.fallback) || !definitions.equals(data.stageMacros)) {
            PipelinePanel.validate(project, settings.pipelines().values(), fallback, definitions);
        }
        if (targets != null) {
            data.target = target((String) targets.target.getSelectedItem());
            data.fallback = fallback;
            data.targets.clear();
            for (var r : targets.grid.rows()) data.targets.put(r[0], target(r[1]));
        }
        if (macros != null) data.stageMacros = definitions;
        if (includes != null) {
            data.includesEnabled = includes.enabled.isSelected();
            data.includes = new ArrayList<>(includes.grid.rows().stream().map(r -> r[0]).toList());
        }
        if (editor != null) editor.save(data, prefix);
        changed.values().forEach(Page::saved);
        if (revalidate) settings.changed();
        DaemonCodeAnalyzer.getInstance(project).restart("GLSL project settings changed");
    }
}
