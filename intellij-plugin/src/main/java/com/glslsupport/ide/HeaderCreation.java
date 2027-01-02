package com.glslsupport.ide;

import com.glslsupport.lang.*;
import com.intellij.history.LocalHistory;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.*;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.PsiFile;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** A preview of one new file. Never open an existing path for writing. */
public final class HeaderCreation implements Actions.PreviewPlan {
    private record Target(Path base, Path file, List<String> search, String include) {}
    private final PsiFile source;
    private final int caret;
    private final Target target;
    private final Diagnostics.Revision revision;
    private final RefactoringEdits.Preview preview;
    private final List<String> contexts;
    private boolean applied;

    static boolean available(PsiFile file, int caret) {
        return !targets(file, caret).isEmpty();
    }
    public static List<Path> destinations(PsiFile file, int caret) {
        return targets(file, caret).stream().map(Target::file).toList();
    }
    private static List<Target> targets(PsiFile file, int caret) {
        if (!(file instanceof GlslLanguage.File) || !file.isValid() || file.getVirtualFile() == null
            || !Settings.of(file.getProject()).getState().includesEnabled) return List.of();
        String key = ProjectAccess.key(file);
        var graph = ProjectAccess.graph(file);
        var syntax = graph.files.get(key);
        if (syntax == null) return List.of();
        for (var inc : syntax.includes) {
            if (caret < inc.start() || caret > inc.end()) continue;
            if (!graph.canCreateInclude(key, inc)) return List.of();
            String name = inc.path().replace('\\', '/');
            if (name.isBlank() || name.contains(":") || name.startsWith("/")) return List.of();
            for (String part : name.split("/", -1))
                if (part.isBlank() || part.equals(".") || part.equals("..") || part.endsWith(".")
                    || part.endsWith(" ")) return List.of();
            var dirs = Workspace.includeDirectories(key, inc.system(), ProjectAccess.roots(file.getProject()));
            var fs = LocalFileSystem.getInstance();
            var result = new LinkedHashMap<Path, Target>();
            for (String dir : dirs) {
                String resolved = Workspace.resolvePath(dir, name);
                if (resolved == null) return List.of();
                var base = Path.of(dir);
                var path = Path.of(resolved);
                if (!base.isAbsolute() || !path.startsWith(base) || path.equals(base)) continue;
                if (fs.findFileByNioFile(path) != null) return List.of();
                var parent = fs.findFileByNioFile(base);
                if (parent == null || !parent.isDirectory() || !parent.isWritable()) continue;
                result.putIfAbsent(path, new Target(base, path, dirs, name));
            }
            return List.copyOf(result.values());
        }
        return List.of();
    }
    public static HeaderCreation prepare(PsiFile file, int caret) {
        var paths = destinations(file, caret);
        if (paths.size() != 1) throw new IllegalArgumentException("Select a single writable header destination.");
        return prepare(file, caret, paths.getFirst());
    }
    public static HeaderCreation prepare(PsiFile file, int caret, Path destination) {
        var candidate = targets(file, caret).stream().filter(t -> t.file.equals(destination))
            .findFirst().orElseThrow(HeaderCreation::stale);
        var plan = new HeaderCreation(file, caret, candidate);
        plan.check();
        return plan;
    }
    static RefactoringEdits.Preview preview(PsiFile file, int caret) {
        // The automatic Alt+Enter preview cannot ask the user for a folder or perform disk I/O.
        var choices = targets(file, caret);
        return choices.size() == 1 ? new HeaderCreation(file, caret, choices.getFirst()).preview : null;
    }
    private HeaderCreation(PsiFile file, int at, Target candidate) {
        source = file;
        caret = at;
        target = candidate;
        revision = Diagnostics.Revision.of(file);
        String path = Workspace.path(target.file.toString());
        String relative = Settings.relative(file.getProject(), path);
        if (ProjectAccess.graph(file).mayExpand(Editing.guard(relative)))
            throw new IllegalArgumentException("The proposed header guard is already defined.");
        preview = new RefactoringEdits.Preview(path, "", Editing.header(relative));
        contexts = target.search.stream().map(dir -> "Search in " + dir).toList();
    }
    @Override public List<RefactoringEdits.Preview> files() { return List.of(preview); }
    @Override public List<String> contexts() { return contexts; }
    @Override public String applyText() { return "Create header"; }
    private static IllegalArgumentException stale() {
        return new IllegalArgumentException("The include or its destination changed. Run the action again.");
    }
    @Override public void check() {
        if (applied || !source.isValid() || !revision.equals(Diagnostics.Revision.of(source))
            || !targets(source, caret).contains(target)) throw stale();
        // A file absent from PSI may already exist on disk, including a broken symlink.
        for (String dir : target.search) {
            String candidate = Workspace.resolvePath(dir, target.include);
            if (candidate == null || !Files.notExists(Path.of(candidate), LinkOption.NOFOLLOW_LINKS))
                throw stale();
        }
        try {
            var real = target.base.toRealPath();
            var parent = target.base;
            for (Path part : target.base.relativize(target.file.getParent())) {
                Path next = parent.resolve(part);
                if (Files.notExists(next, LinkOption.NOFOLLOW_LINKS)) break;
                if (!Files.isDirectory(next, LinkOption.NOFOLLOW_LINKS)
                    || !next.toRealPath().equals(real.resolve(target.base.relativize(next)))) throw stale();
                parent = next;
            }
            if (!Files.isDirectory(parent) || !Files.isWritable(parent)) throw stale();
        } catch (IOException ex) {
            throw stale();
        }
    }
    @Override public void apply(String title) {
        WriteCommandAction.writeCommandAction(source.getProject()).withName(title).withGlobalUndo()
            .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION).run(() -> {
                var created = create();
                // The platform handles VFS undo for files tracked by Local History. Other roots
                // and headless IDEs need a reversible operation of their own.
                if (!LocalHistory.getInstance().isUnderControl(created.getFirst())) {
                    UndoManager.getInstance(source.getProject()).undoableActionPerformed(new CreationUndo(created));
                }
            });
    }
    private final class CreationUndo extends GlobalUndoableAction {
        private List<VirtualFile> created;
        CreationUndo(List<VirtualFile> created) {
            super(source.getVirtualFile());
            this.created = created;
        }
        @Override public void undo() throws UnexpectedUndoException {
            var header = created.getFirst();
            try {
                if (!header.isValid() || !header.isWritable() || !header.getPath().equals(preview.path())
                    || !Files.isRegularFile(target.file, LinkOption.NOFOLLOW_LINKS)
                    || FileDocumentManager.getInstance().isFileModified(header)
                    || Files.size(target.file) != preview.after().length()
                    || !Files.readString(target.file).equals(preview.after())) throw stale();
                header.delete(this);
                for (int i = 1; i < created.size(); i++) {
                    var dir = created.get(i);
                    if (!dir.isValid() || !dir.isWritable() || dir.getChildren().length != 0) break;
                    try (var children = Files.list(dir.toNioPath())) {
                        if (children.findAny().isPresent()) break;
                    }
                    dir.delete(this);
                }
            } catch (IOException | IllegalArgumentException ex) {
                throw new UnexpectedUndoException("Cannot safely remove the created GLSL header.");
            }
        }
        @Override public void redo() throws UnexpectedUndoException {
            try {
                var again = prepare(source, caret, target.file);
                if (!again.preview.equals(preview) || !again.target.equals(target)) throw stale();
                created = again.create();
            } catch (IllegalArgumentException ex) {
                throw new UnexpectedUndoException("The original GLSL header destination is no longer available.");
            }
        }
    }
    private List<VirtualFile> create() {
        check();
        var parent = LocalFileSystem.getInstance().findFileByNioFile(target.base);
        if (parent == null) throw stale();
        applied = true;
        var created = new ArrayDeque<VirtualFile>();
        try {
            for (Path part : target.base.relativize(target.file.getParent())) {
                String name = part.toString();
                if (name.isEmpty()) continue;
                var dir = parent.findChild(name);
                if (dir == null) {
                    dir = parent.createChildDirectory(this, name);
                    created.push(dir);
                }
                if (!dir.isDirectory() || !dir.isWritable() || dir.is(VFileProperty.SYMLINK)) throw stale();
                parent = dir;
            }
            String name = target.file.getFileName().toString();
            if (parent.findChild(name) != null || !Files.notExists(target.file, LinkOption.NOFOLLOW_LINKS)) throw stale();
            var header = parent.createChildData(this, name);
            created.push(header);
            VfsUtil.saveText(header, preview.after());
            return List.copyOf(created);
        } catch (IOException | RuntimeException failure) {
            for (var fresh : created) {
                try {
                    if (fresh.isValid() && (!fresh.isDirectory() || fresh.getChildren().length == 0))
                        fresh.delete(this);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            if (failure instanceof RuntimeException ex) throw ex;
            throw new IllegalArgumentException("Cannot create " + preview.path(), failure);
        }
    }
}
