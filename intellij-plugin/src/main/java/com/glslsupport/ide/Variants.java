package com.glslsupport.ide;
import com.glslsupport.lang.ShaderConfig;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.wm.*;
import com.intellij.psi.*;
import com.intellij.ui.content.ContentFactory;
import java.awt.*;
import java.util.*;
import javax.swing.*;
import org.jetbrains.annotations.NotNull;

public final class Variants implements ToolWindowFactory {
    static void open(Project project, Diagnostics.Origin origin, boolean focusVersion) {
        var root = ProjectAccess.psi(project, origin.root());
        var window = ToolWindowManager.getInstance(project).getToolWindow("Shader Variants");
        if (window == null || root == null || root.getVirtualFile() == null) return;
        new OpenFileDescriptor(project, root.getVirtualFile()).navigate(true);
        window.activate(() -> {
            if (project.isDisposed()) return;
            for (var content : window.getContentManager().getContents()) {
                if (!(content.getComponent() instanceof Panel panel)) continue;
                panel.refresh();
                if (panel.file == null || !ProjectAccess.key(panel.file).equals(origin.root())) continue;
                panel.selectedId = origin.variantId();
                panel.refresh();
                if (focusVersion && panel.version.getEditor() instanceof JSpinner.DefaultEditor editor) {
                    editor.getTextField().requestFocusInWindow();
                    editor.getTextField().selectAll();
                }
            }
        });
    }
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        var panel = new Panel(project);
        window.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
        project.getMessageBus()
            .connect(window.getDisposable())
            .subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
                public void selectionChanged(@NotNull FileEditorManagerEvent e) {
                    panel.refresh();
                }
            });
        panel.refresh();
    }
    static final class Panel extends JPanel {
        final Project p;
        final JLabel path = new JLabel(), active = new JLabel();
        String selectedId;
        final JComboBox<String> variant = new JComboBox<>(), stage = new JComboBox<>(), target = new JComboBox<>(),
                                profile = new JComboBox<>(new String[] {"core", "compatibility", "es", "Inherit"});
        final JSpinner version = new JSpinner(new SpinnerNumberModel(0, 0, 999, 1));
        final SettingsUI.Grid macros = new SettingsUI.Grid("Definition", "Value");
        boolean refreshing;
        PsiFile file;
        Panel(Project p) {
            super(new BorderLayout(4, 6));
            this.p = p;
            stage.addItem("Inherit");
            for (var s : ShaderConfig.Stage.values()) stage.addItem(s.name());
            target.addItem("Inherit");
            for (var t : SettingsUI.TARGETS) target.addItem(t);
            var top = SettingsUI.form();
            top.add(path);
            top.add(SettingsUI.row("Edit variant", variant));
            top.add(active);
            var bar = new JPanel(new GridLayout(0, 3, 3, 3));
            for (String label : java.util.List.of("Add", "Rename", "Remove", "Apply", "Set active")) {
                var b = new JButton(label);
                bar.add(b);
                b.addActionListener(e -> {
                    if (file == null)
                        return;
                    var cfg = Settings.of(p);
                    var f = options();
                    if (label.equals("Add")) {
                        String n = Messages.showInputDialog(p, "Variant name", "Add Shader Variant", null);
                        if (n == null || n.isBlank() || f.variants.stream().anyMatch(v -> v.name.equals(n.strip())))
                            return;
                        var v = new Settings.Variant();
                        v.id = UUID.randomUUID().toString();
                        v.name = n.strip();
                        f.variants.add(v);
                        selectedId = v.id;
                    } else if (label.equals("Rename")) {
                        var v = f.variants.get(variant.getSelectedIndex());
                        String n = Messages.showInputDialog(
                            p, "Variant name", "Rename Shader Variant", null, v.name, null);
                        if (n == null || n.isBlank()
                            || f.variants.stream().anyMatch(other -> other != v && other.name.equals(n.strip())))
                            return;
                        v.name = n.strip();
                    } else if (label.equals("Remove")) {
                        if (f.variants.size() <= 1) return;
                        f.variants.removeIf(v -> v.id.equals(selectedId));
                        if (Objects.equals(f.active, selectedId))
                            f.active = f.variants.getFirst().id;
                        selectedId = f.active;
                    } else if (label.equals("Set active")) {
                        save(f);
                        f.active = selectedId;
                        PipelineContexts.of(p).clearVariantOverride(file);
                    } else if (label.equals("Apply"))
                        save(f);
                    cfg.getState().files.put(Settings.relative(p, ProjectAccess.key(file)), f);
                    cfg.changed();
                    DaemonCodeAnalyzer.getInstance(p).restart(file, "GLSL variant changed");
                    refresh();
                });
            }
            top.add(bar);
            top.add(SettingsUI.row("Stage", stage));
            top.add(SettingsUI.row("Compiler target", target));
            top.add(SettingsUI.row("Version override (0 inherits)", version));
            top.add(SettingsUI.row("Profile", profile));
            add(top, BorderLayout.NORTH);
            add(macros, BorderLayout.CENTER);
            variant.addActionListener(e -> {
                if (refreshing || file == null)
                    return;
                var f = options();
                int i = variant.getSelectedIndex();
                if (i >= 0 && i < f.variants.size()) {
                    selectedId = f.variants.get(i).id;
                    refresh();
                }
            });
        }
        Settings.FileOptions options() {
            var existing = Settings.of(p).getState().files.get(Settings.relative(p, ProjectAccess.key(file)));
            if (existing != null && !existing.variants.isEmpty()) return existing;
            // Opening a diagnostic or cancelling a new variant must leave project settings untouched.
            var f = new Settings.FileOptions();
            f.variants.add(new Settings.Variant());
            return f;
        }
        void save(Settings.FileOptions f) {
            macros.commit();
            int i = variant.getSelectedIndex();
            if (i < 0)
                return;
            var v = f.variants.get(i);
            v.stage = stage.getSelectedIndex() == 0 ? "" : stage.getSelectedItem().toString();
            v.target =
                target.getSelectedIndex() == 0 ? -1 : SettingsUI.target(target.getSelectedItem().toString());
            v.profile = "Inherit".equals(profile.getSelectedItem()) ? "" : profile.getSelectedItem().toString();
            v.version = (Integer) version.getValue();
            v.macros.clear();
            for (var row : macros.rows()) v.macros.put(row[0], row[1]);
        }
        void refresh() {
            refreshing = true;
            try {
                var selected = FileEditorManager.getInstance(p).getSelectedFiles();
                var next = selected.length == 0 ? null : PsiManager.getInstance(p).findFile(selected[0]);
                if (file != next)
                    selectedId = null;
                file = next;
                variant.removeAllItems();
                if (!(file instanceof GlslLanguage.File)) {
                    file = null;
                    active.setText("");
                    path.setText("Open a GLSL shader to edit its variants");
                    macros.rows(java.util.List.of());
                    return;
                }
                path.setText(Settings.relative(p, ProjectAccess.key(file)));
                var f = options();
                int pos = 0;
                for (int i = 0; i < f.variants.size(); i++) {
                    var v = f.variants.get(i);
                    variant.addItem(v.name);
                    if (v.id.equals(f.active))
                        active.setText("Active: " + v.name);
                    if (v.id.equals(selectedId == null ? f.active : selectedId))
                        pos = i;
                }
                variant.setSelectedIndex(pos);
                var v = f.variants.get(pos);
                selectedId = v.id;
                stage.setSelectedItem(v.stage.isEmpty() ? "Inherit" : v.stage);
                target.setSelectedItem(v.target < 0 ? "Inherit" : SettingsUI.target(v.target));
                profile.setSelectedItem(v.profile.isEmpty() ? "Inherit" : v.profile);
                version.setValue(v.version);
                macros.rows(
                    v.macros.entrySet().stream().map(e -> new String[] {e.getKey(), e.getValue()}).toList());
            } finally {
                refreshing = false;
            }
        }
    }
}
