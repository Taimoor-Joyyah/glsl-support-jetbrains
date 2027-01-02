package com.glslsupport.ide;

import com.glslsupport.lang.*;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.application.*;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.*;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.util.concurrency.AppExecutorUtil;
import java.nio.file.Path;
import java.util.*;
import org.jetbrains.annotations.NotNull;

/** Project search is explicit. No index query or VFS traversal is performed by isAvailable. */
public final class HeaderRepairs implements IntentionAction {
    public record Candidate(String header, String path, Syntax.Symbol function) {
        @Override
        public String toString() {
            return path + (function == null ? "" : " · " + function.display());
        }
    }
    private final Diagnostics.Revision revision;
    private final int at;
    private final boolean path;
    HeaderRepairs(Diagnostics.Revision revision, int at, boolean path) {
        this.revision = revision;
        this.at = at;
        this.path = path;
    }
    @Override
    public @NotNull String getText() {
        return path ? "Correct include path…" : "Add include from…";
    }
    @Override
    public @NotNull String getFamilyName() {
        return "GLSL include repairs";
    }
    @Override
    public boolean startInWriteAction() {
        return false;
    }
    @Override
    public boolean isAvailable(@NotNull Project p, Editor editor, PsiFile file) {
        if (!(file instanceof GlslLanguage.File) || !file.isWritable() ||
            !Settings.of(p).getState().includesEnabled || !revision.equals(Diagnostics.Revision.of(file)))
            return false;
        var f = ProjectAccess.model(file);
        int i = f.indexAt(at);
        if (path) return missing(f, at) != null;
        return f.ident(i) && f.word(i + 1).equals("(") && f.match[i + 1] > i && !f.word(i - 1).equals(".") &&
            f.hasVersion() && ShaderConfig.Stage.fromPath(file.getName()).isPresent();
    }
    @Override
    public void invoke(@NotNull Project p, Editor editor, PsiFile file) {
        if (!isAvailable(p, editor, file)) return;
        ReadAction.nonBlocking(() -> candidates(file))
            .inSmartMode(p)
            .withDocumentsCommitted(p)
            .expireWith(p)
            .finishOnUiThread(ModalityState.defaultModalityState(),
                items -> {
                    if (!isAvailable(p, editor, file)) return;
                    if (items.isEmpty()) {
                        Messages.showInfoMessage(
                            p, "No unambiguous header was found in the include search paths.", getText());
                        return;
                    }
                    JBPopupFactory.getInstance()
                        .createPopupChooserBuilder(items)
                        .setTitle(getText())
                        .setItemChosenCallback(choice -> preview(file, choice))
                        .createPopup()
                        .showInBestPositionFor(editor);
                })
            .submit(AppExecutorUtil.getAppExecutorService());
    }
    private void preview(PsiFile file, Candidate choice) {
        var p = file.getProject();
        try {
            var checked = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                (ThrowableComputable<RefactoringEdits.Plan, RuntimeException>)()
                    -> plan(file, choice),
                "Checking GLSL Includes and Pipelines", true, p);
            if (checked != null) Actions.preview(p, getText(), () -> checked);
        } catch (IllegalArgumentException ex) {
            Messages.showInfoMessage(p, ex.getMessage(), getText());
        }
    }
    private static Syntax.Include missing(Syntax f, int at) {
        for (var inc : f.includes)
            if (at >= inc.start() && at <= inc.end()) return inc;
        return null;
    }
    private static boolean header(String key) {
        var name = key.toLowerCase(Locale.ROOT);
        return name.endsWith(".glslh") || name.endsWith(".glsl");
    }
    public List<Candidate> candidates(PsiFile file) {
        var p = file.getProject();
        if (!isAvailable(p, null, file)) return List.of();
        var f = ProjectAccess.model(file);
        var inc = missing(f, at);
        var files = new LinkedHashMap<String, List<Syntax.Symbol>>();
        var scope = GlobalSearchScope.projectScope(p);
        if (path) {
            for (var vf : FileTypeIndex.getFiles(GlslLanguage.Type.INSTANCE, scope)) {
                ProgressManager.checkCanceled();
                if (header(vf.getPath())) files.put(vf.getPath(), List.of());
            }
        } else {
            String name = f.word(f.indexAt(at));
            if (Catalog.has(name, "functions")) return List.of();
            for (var item :
                StubIndex.getElements(GlslLanguage.SymbolIndex.KEY, name, p, scope, GlslLanguage.Named.class)) {
                ProgressManager.checkCanceled();
                var owner = item.getContainingFile();
                var model = ProjectAccess.model(owner);
                var s = model.declaration(item.getTextOffset());
                if (s != null && s.kind() == Syntax.Kind.FUNCTION &&
                    model.word(model.indexAt(s.end()) - 1).equals("}"))
                    files.computeIfAbsent(ProjectAccess.key(owner), k -> new ArrayList<>()).add(s);
            }
        }
        String key = ProjectAccess.key(file);
        var dirs = Workspace.includeDirectories(key, inc != null && inc.system(), ProjectAccess.roots(p));
        var result = new ArrayList<Candidate>();
        for (var entry : files.entrySet()) {
            String target = entry.getKey();
            if (target.equals(key) || !header(target)) continue;
            for (var dir : dirs) {
                var base = Path.of(dir);
                if (!Path.of(target).startsWith(base)) continue;
                String name = Workspace.path(base.relativize(Path.of(target)).toString());
                if (name.matches("(?s).*[<>\"\\r\\n].*") || !firstMatch(dirs, name, target)) continue;
                if (path)
                    result.add(new Candidate(target, name, null));
                else
                    for (var s : entry.getValue())
                        result.add(new Candidate(target, name, s));
                break;
            }
        }
        return result.stream().distinct().sorted(Comparator.comparing(Candidate::toString)).toList();
    }
    private static boolean firstMatch(List<String> dirs, String name, String wanted) {
        for (String dir : dirs) {
            String candidate = Workspace.resolvePath(dir, name);
            if (candidate != null && LocalFileSystem.getInstance().findFileByPath(candidate) != null)
                return candidate.equals(wanted);
        }
        return false;
    }
    public RefactoringEdits.Plan plan(PsiFile file, Candidate choice) {
        // Keep native compilation outside the IDE read lock, even for multi-stage checks.
        return ReadAction.computeBlocking(() -> prepare(file, choice)).verified();
    }
    private RefactoringEdits.HeaderPlan prepare(PsiFile file, Candidate choice) {
        if (!isAvailable(file.getProject(), null, file) || !candidates(file).contains(choice))
            throw new IllegalArgumentException("The include candidates changed. Run the action again.");
        var f = ProjectAccess.model(file);
        String key = ProjectAccess.key(file);
        Editing.Change edit;
        if (path) {
            var inc = Objects.requireNonNull(missing(f, at));
            edit = new Editing.Change(key, inc.start(), inc.end(), choice.path());
        } else {
            int offset = -1;
            for (var t : f.code) {
                if (t.kind() != Lexer.Kind.DIRECTIVE ||
                    !t.text().matches("#\\s*(version|extension|include|define|pragma)\\b.*"))
                    break;
                offset = t.end();
            }
            if (offset < 0 || offset >= at || f.source.contains("__LINE__") || f.source.contains("#line"))
                throw new IllegalArgumentException("Cannot insert a header safely before the call.");
            edit = new Editing.Change(key, offset, offset, "\n#include \"" + choice.path() + "\"");
        }
        return RefactoringEdits.header(file, edit, at, choice);
    }
}
