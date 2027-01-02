package com.glslsupport.tests;

import com.glslsupport.bridge.NativeCompiler;
import com.glslsupport.ide.*;
import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.*;
import com.intellij.util.xmlb.XmlSerializer;
import java.nio.file.*;
import java.util.*;
import javax.swing.*;
import static com.glslsupport.tests.IdeSmoke.*;
import static com.glslsupport.tests.ReferenceWindow.find;

final class IncludeUpgrade {
    // Invoked in three fresh IDE processes. The first runs with the actual 1.3.1 JAR and DLL.
    static void restart(Project p, Path root, String step) throws Exception {
        var settings = Settings.of(p);
        var data = settings.getState();
        var vf = Objects.requireNonNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("scene.vert")));
        var scene = ReadAction.compute(() -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf)));
        var request = ReadAction.compute(() -> CompilerSupport.request(scene, null, NativeCompiler.Operation.CHECK));
        boolean old = step.equals("previous");
        boolean enabled = step.equals("restart");
        var result = p.getService(CompilerSupport.class).analyze(request);
        check(result.success() == (old || enabled), step + " compiler " + result.log());
        check(data.includes.equals(List.of("legacy-headers")) && data.files.containsKey("legacy.glsl"),
            step + " preserved paths and variants");
        if (old) {
            var pipeline = new Settings.Pipeline();
            pipeline.name = "Upgrade";
            pipeline.stages.add(new Settings.StageFile("VERTEX", "scene.vert", ""));
            data.pipelineDefinitions.add(pipeline);
        } else {
            check(data.includesEnabled == enabled && settings.pipelines().containsKey("Upgrade"),
                step + " preserves pipeline and restores explicit opt-in");
            data.includesEnabled = true;
        }
        onEdt(() -> {
            settings.loadState(data);
            p.save();
            return ProjectUtil.closeAndDispose(p);
        });
        String xml = Files.readString(root.resolve(".idea/glslSupport.xml"));
        check(xml.contains("Upgrade") && xml.contains("includesEnabled") == !old, step + " project file");
    }

    // Exercise the saved project profile using the shipped 1.4.0 ZIP, then the candidate twice.
    static void inspections(Project p, Path root, String step) throws Exception {
        boolean old = step.equals("previous");
        boolean reopened = step.equals("restart");
        var settings = Settings.of(p);
        var data = settings.getState();
        var vf = Objects.requireNonNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("scene.vert")));
        var scene = ReadAction.computeBlocking(() -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(vf)));
        ReadAction.runBlocking(() -> {
            var profile = com.intellij.profile.codeInspection.InspectionProjectProfileManager.getInstance(p)
                .getCurrentProfile();
            var ids = old ? List.of("GlslSupportAnalysis") : List.of("GlslUnusedLocal", "GlslShadowing",
                "GlslDuplicateMacro", "GlslUnreachableCode", "GlslMissingVersion");
            for (String id : ids) {
                check(profile.getInspectionTool(id, scene) != null, step + " missing " + id);
                var key = com.intellij.codeInsight.daemon.HighlightDisplayKey.find(id);
                check(key != null && !profile.isToolEnabled(key, scene), step + " disabled " + id);
                check(profile.getErrorLevel(key, scene).getName().equals("WARNING"), step + " severity " + id);
            }
            if (!old) {
                var key = com.intellij.codeInsight.daemon.HighlightDisplayKey.find("GlslClampBounds");
                check(key != null && profile.isToolEnabled(key, scene), step + " new rule has its own default");
            }
        });
        check(data.includesEnabled == !old && data.includes.contains("legacy-headers"), step + " include state");
        var request = ReadAction.computeBlocking(() -> CompilerSupport.request(scene, null, NativeCompiler.Operation.CHECK));
        var result = p.getService(CompilerSupport.class).analyze(request);
        check(result.success() == !old, step + " compiler " + result.log());
        if (old) {
            data.includesEnabled = true;
        } else {
            check(data.literalHintsOnly == reopened && data.dimInactive != reopened && data.dimUnreachable != reopened
                && data.foldDirectives != reopened && data.foldComments != reopened && data.insertParentheses != reopened
                && data.ignoredUnusedPrefix.equals(reopened ? "unused_" : ""), step + " editor preferences");
            data.literalHintsOnly = true;
            data.ignoredUnusedPrefix = "unused_";
            data.dimInactive = data.dimUnreachable = data.foldDirectives = data.foldComments = data.insertParentheses = false;
        }
        onEdt(() -> {
            settings.loadState(data);
            p.save();
            return ProjectUtil.closeAndDispose(p);
        });
    }

    static void verify(Project p, Path root) throws Exception {
        var settings = Settings.of(p);
        check(!settings.getState().includesEnabled && settings.getState().includes.equals(List.of("legacy-headers")),
            "import keeps roots without enabling includes");
        var v = Objects.requireNonNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("scene.vert")));
        var scene = ReadAction.compute(() -> Objects.requireNonNull(PsiManager.getInstance(p).findFile(v)));
        Project second = null;
        if (!Boolean.getBoolean("glsl.test.docsWindow")) {
            Path old = root.resolveSibling("upgrade");
            Files.createDirectories(old.resolve(".idea"));
            Files.writeString(old.resolve(".idea/glslSupport.xml"), """
                <project version="4"><component name="GlslSupport">
                <option name="imported" value="true"/>
                <option name="includes"><list><option value="prior"/></list></option>
                </component></project>
                """);
            second = Objects.requireNonNull(ProjectUtil.openOrImport(old, null, true));
            awaitProjectConfiguration(second);
        }
        try {
            for (boolean enabled : new boolean[] {false, true, false, true}) {
                onEdt(() -> {
                    var ui = new SettingsUI.Includes(p);
                    var panel = ui.createComponent();
                    var box = find(panel, JCheckBox.class, c -> "Enable GLSL #include support".equals(c.getText()));
                    var paths = find(panel, JTable.class, table -> table.getColumnCount() == 1);
                    check(box != null && paths != null && box.isSelected() == settings.getState().includesEnabled
                        && paths.isEnabled() == box.isSelected(), "Includes controls reflect saved setting");
                    box.doClick();
                    check(ui.isModified() && paths.isEnabled() == box.isSelected(), "include switch marks draft");
                    ui.reset();
                    check(!ui.isModified() && box.isSelected() == settings.getState().includesEnabled, "cancel toggle");
                    if (box.isSelected() != enabled) box.doClick();
                    try { ui.apply(); } catch (Exception e) { throw new AssertionError(e); }
                    var saved = XmlSerializer.deserialize(XmlSerializer.serialize(settings.getState()), Settings.Data.class);
                    check(saved.includesEnabled == enabled && saved.includes.equals(List.of("legacy-headers")),
                        "switch and ordered paths persist");
                    return true;
                });
                if (second != null) {
                    var prior = Settings.of(second).getState();
                    check(!prior.includesEnabled && prior.includes.equals(List.of("prior")), "project isolation and upgrade");
                }
                var request = ReadAction.compute(() -> {
                    var ctx = PipelineContexts.of(p).current(scene);
                    var offset = scene.getText().indexOf("common.glslh");
                    check((scene.findReferenceAt(offset) != null) == enabled, "include PSI reference gated");
                    check((ctx.graph().inputPaths().size() > 1) == enabled, "header watches gated");
                    return ctx.request(NativeCompiler.Operation.CHECK);
                });
                check(request.includesEnabled() == enabled && request.headers().isEmpty() != enabled
                    && request.includeRoots().isEmpty() != enabled, "snapshot gated");
                var res = p.getService(CompilerSupport.class).analyze(request);
                check(res.success() == enabled, "compiler cache invalidated on toggle " + res.log());
                if (!enabled) {
                    var d = new Diagnostics();
                    var report = d.doAnnotate(ReadAction.compute(() -> d.collectInformation(scene)));
                    check(report != null && report.issues().size() == 1
                        && report.issues().getFirst().message().contains("support is disabled"),
                        "one actionable include diagnostic " + report);
                    var fixes = report.actions(report.issues().getFirst());
                    check(fixes.size() == 1 && fixes.getFirst().getText().equals("Open Include Settings"),
                        "only offer to open the include settings");
                }
            }
            stageRoundTrip(p);
        } finally {
            if (second != null) {
                var other = second;
                onEdt(() -> ProjectUtil.closeAndDispose(other));
            }
        }
    }

    private static void stageRoundTrip(Project p) {
        var settings = Settings.of(p);
        var prior = settings.getState();
        var data = new Settings.Data();
        data.imported = true;
        var fragment = new Settings.Variant();
        fragment.id = "frag";
        fragment.stage = "FRAGMENT";
        var options = new Settings.FileOptions();
        options.active = fragment.id;
        options.variants.add(fragment);
        data.files.put("tools.vert", options);
        var pipe = new Settings.Pipeline();
        pipe.name = "Automatic";
        pipe.stages.add(new Settings.StageFile("", "scene.vert", ""));
        pipe.stages.add(new Settings.StageFile("", "tools.vert", "frag"));
        data.pipelineDefinitions.add(pipe);
        onEdt(() -> {
            try {
                settings.loadState(data);
                var ui = new SettingsUI.Pipelines(p);
                var panel = ui.createComponent();
                var stages = find(panel, JTable.class, t -> t.getColumnCount() == 3);
                check(stages != null && "tools.vert".equals(stages.getValueAt(4, 1))
                    && "Auto".equals(stages.getValueAt(4, 0)), "variant overrides extension in Auto stage slot");
                stages.setValueAt("", 4, 2);
                ui.apply();
                check(settings.pipelines().get("Automatic").stages.stream().allMatch(s -> s.stage.isBlank()),
                    "Auto preserved across save");
                var request = CompilerSupport.pipeline(p, "Automatic");
                check(request.units().getLast().config().stage().name().equals("FRAGMENT"), "Auto when linking");
                stages.setValueAt("scene.vert", 4, 1);
                try {
                    ui.apply();
                    throw new AssertionError("duplicate effective vertex accepted");
                } catch (com.intellij.openapi.options.ConfigurationException expected) {
                    check(expected.getMessage().contains("Duplicate stage VERTEX"), "diagnose duplicate stage");
                }
                return true;
            } catch (Exception ex) {
                throw new AssertionError(ex);
            } finally { settings.loadState(prior); }
        });
    }
}
