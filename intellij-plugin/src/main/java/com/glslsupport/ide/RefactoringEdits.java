package com.glslsupport.ide;

import com.glslsupport.lang.*;
import com.glslsupport.bridge.NativeCompiler;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.*;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.*;
import java.util.*;

/** Plan against committed PSI on a background read action. Only the exact preview can be applied. */
public final class RefactoringEdits {
    private RefactoringEdits() {}

    public record Preview(String path, String before, String after) {}
    private record Input(PsiFile file, Document document, long stamp, long diskStamp) {}
    private record Configuration(String root, ShaderConfig.Effective settings) {}
    private record Revision(long settings, long selection, long files) {
        static Revision current(Project project) {
            return new Revision(Settings.of(project).changes.getModificationCount(),
                PipelineContexts.of(project).selectionChanges.getModificationCount(),
                PipelineContexts.of(project).shaderStructure.getModificationCount());
        }
    }
    private static IllegalArgumentException stale() {
        return new IllegalArgumentException("Shader inputs changed. Run the refactoring again.");
    }
    public static final class Plan implements Actions.PreviewPlan {
        private final Project project;
        private final Revision revision;
        private final Map<String, Input> inputs;
        private final Set<String> missing;
        private final long structure;
        private final List<Preview> files;
        private final List<String> contexts;
        private boolean applied;
        final Map<String, List<Editing.Change>> changes = new LinkedHashMap<>();

        private Plan(Builder b) {
            project = b.project;
            revision = b.revision;
            inputs = Map.copyOf(b.inputs);
            missing = Set.copyOf(b.missing);
            structure = VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.getModificationCount();
            contexts = List.copyOf(b.labels);
            for (var edit : b.edits)
                changes.computeIfAbsent(edit.file(), k -> new ArrayList<>()).add(edit);
            if (changes.isEmpty()) throw new IllegalArgumentException("No active declaration to refactor");
            var result = new ArrayList<Preview>();
            changes.forEach((path, edits) -> {
                String before = inputs.get(path).document().getText();
                var after = new StringBuilder(before);
                edits.sort(Comparator.comparingInt(Editing.Change::start).reversed());
                int limit = before.length();
                for (var edit : edits) {
                    if (edit.end() > limit)
                        throw new IllegalArgumentException("Conflicting changes in " + path);
                    after.replace(edit.start(), edit.end(), edit.text());
                    limit = edit.start();
                }
                result.add(new Preview(path, before, after.toString()));
            });
            files = List.copyOf(result);
            check();
        }
        public List<Preview> files() { return files; }
        public List<String> contexts() { return contexts; }

        public void check() {
            if (applied || project.isDisposed() || !revision.equals(Revision.current(project))) throw stale();
            if (structure != VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.getModificationCount())
                for (var path : missing)
                    if (LocalFileSystem.getInstance().findFileByPath(path) != null) throw stale();
            for (var entry : inputs.entrySet()) {
                var input = entry.getValue();
                if (!input.file().isValid() || !entry.getKey().equals(ProjectAccess.key(input.file()))
                    || input.document().getModificationStamp() != input.stamp()
                    || input.file().getVirtualFile().getModificationStamp() != input.diskStamp())
                    throw stale();
            }
            changes.forEach((path, edits) -> {
                var input = inputs.get(path);
                var doc = input.document();
                if (!input.file().isWritable() || !doc.isWritable()
                    || edits.stream().anyMatch(c -> c.start() == c.end() ? doc.getOffsetGuard(c.start()) != null
                        : doc.getRangeGuard(c.start(), c.end()) != null))
                    throw new IllegalArgumentException("Cannot edit read-only source " + path);
            });
        }
        void write() {
            // Check the entire input set inside the write action before touching any document.
            check();
            applied = true;
            var manager = PsiDocumentManager.getInstance(project);
            var touched = new ArrayDeque<Preview>();
            try {
                for (var file : files) {
                    var doc = inputs.get(file.path()).document();
                    touched.push(file);
                    for (var edit : changes.get(file.path()))
                        doc.replaceString(edit.start(), edit.end(), edit.text());
                    if (!file.after().contentEquals(doc.getImmutableCharSequence())) throw stale();
                }
                for (var file : files)
                    manager.commitDocument(inputs.get(file.path()).document());
            } catch (RuntimeException failure) {
                for (var file : touched) {
                    var doc = inputs.get(file.path()).document();
                    try {
                        if (!file.before().contentEquals(doc.getImmutableCharSequence())) doc.setText(file.before());
                        manager.commitDocument(doc);
                    } catch (RuntimeException rollback) {
                        failure.addSuppressed(rollback);
                    }
                }
                throw failure;
            }
        }
        public void apply(String title) {
            WriteCommandAction.writeCommandAction(project).withName(title).withGlobalUndo()
                .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION).run(this::write);
        }
    }

    private static final class Builder {
        final Project project;
        final Revision revision;
        final Map<String, Input> inputs = new LinkedHashMap<>();
        final Set<String> missing = new HashSet<>();
        Editing.Change missingInclude;
        final Set<Editing.Change> edits = new LinkedHashSet<>();
        final Set<String> labels = new LinkedHashSet<>();
        final Set<Configuration> seen = new HashSet<>();
        Builder(PsiFile file) {
            project = file.getProject();
            revision = Revision.current(project);
        }
        IllegalArgumentException error(String path, int at, String reason) {
            var input = inputs.get(path);
            var line = input == null ? "" : ":" + (1 + input.document().getLineNumber(at));
            return new IllegalArgumentException(Settings.relative(project, path) + line + " — " + reason);
        }
        private void remember(Workspace w) {
            for (String path : w.inputPaths())
                if (!w.files.containsKey(path)) missing.add(path);
        }
        private void capture(String path, Syntax source) {
            ProgressManager.checkCanceled();
            var input = inputs.computeIfAbsent(path, key -> {
                var psi = ProjectAccess.psi(project, key);
                if (psi == null) throw stale();
                var manager = PsiDocumentManager.getInstance(project);
                var doc = manager.getDocument(psi);
                if (doc == null || !manager.isCommitted(doc)) throw stale();
                return new Input(
                    psi, doc, doc.getModificationStamp(), psi.getVirtualFile().getModificationStamp());
            });
            if (!source.source.contentEquals(input.document().getImmutableCharSequence())) throw stale();
        }
        boolean add(PipelineContexts.Context context) {
            ProgressManager.checkCanceled();
            var root = ProjectAccess.key(context.root());
            labels.add(Settings.relative(project, root) + " · " + context.label());
            var w = context.graph();
            if (!seen.add(new Configuration(root, context.config()))) return false;
            // A newly created higher priority header outside the project can shadow
            // a previously resolved include without touching any open document.
            remember(w);
            for (String path : w.visible(root)) {
                var source = w.files.get(path);
                capture(path, source);
                for (var inc : source.includes)
                    if (w.active(path, inc.start()) && w.include(path, inc) == null &&
                        (missingInclude == null || !path.equals(missingInclude.file()) ||
                            inc.start() != missingInclude.start()))
                        throw error(
                            path, inc.start(), context.label() + " has an unresolved or disabled include");
            }
            return true;
        }
    }

    private record Validation(String context, NativeCompiler.Request request) {
        Validation(PipelineContexts.Context context, NativeCompiler.Operation operation) {
            this(Diagnostics.Origin.of(context).label(), context.request(operation));
        }
    }
    private record Repair(Plan plan, List<Validation> requests) {}

    /**
     * Called on a worker only after an explicit repair request. Native compilation runs outside the read lock.
     */
    static Plan repair(PsiFile file, Diagnostics.Revision revision, Editing.Finding issue,
        InspectionRepairs.Choice selected, Diagnostics.Issue diagnostic) {
        var repair = ReadAction.computeBlocking(() -> prepareRepair(file, revision, issue, selected, diagnostic));
        return verify(repair, Map.of());
    }
    private static Plan verify(Repair repair, Map<String, String> extraHeaders) {
        var plan = repair.plan();
        var compiler = CompilerSupport.of(plan.project);
        for (var validation : repair.requests()) {
            var request = validation.request();
            ProgressManager.checkCanceled();
            var units = new ArrayList<NativeCompiler.Unit>();
            var headers = new LinkedHashMap<>(request.headers());
            headers.putAll(extraHeaders);
            for (var unit : request.units()) {
                String text = unit.text();
                for (var preview : plan.files())
                    if (preview.path().equals(unit.path())) text = preview.after();
                units.add(new NativeCompiler.Unit(unit.path(), text, unit.config()));
            }
            for (var preview : plan.files())
                headers.replace(preview.path(), preview.after());
            var result = compiler.analyze(new NativeCompiler.Request(request.vulkan(), request.operation(),
                units, headers, request.includeRoots(), request.includesEnabled()));
            if (!result.success()) {
                ProgressManager.checkCanceled();
                // An unchanged first error can mask later errors. Explain it, but never accept an unverified edit.
                var baseline = compiler.analyze(request);
                String root = units.getFirst().path();
                var original = baseline.diagnostics(root);
                var failure = result.diagnostics(root).stream()
                    .filter(d -> d.severity().equals("ERROR")).findFirst().orElse(null);
                boolean existing = failure != null && original.contains(failure);
                String reason = existing ? "An existing compiler error prevents verification"
                    : request.operation() == NativeCompiler.Operation.LINK ? "Link failed" : "Compilation failed";
                String detail = failure == null ? result.log().lines().filter(line -> !line.isBlank())
                    .findFirst().orElse(root) : Settings.relative(plan.project, failure.file()) + ":" +
                    failure.line() + " — " + failure.message();
                throw new IllegalArgumentException(reason + " in " + validation.context() + "\n" + detail);
            }
        }
        return plan;
    }

    private static Repair prepareRepair(PsiFile file, Diagnostics.Revision revision, Editing.Finding issue,
        InspectionRepairs.Choice selected, Diagnostics.Issue diagnostic) {
        if (!file.isValid() || !revision.equals(Diagnostics.Revision.of(file))) throw stale();
        var b = new Builder(file);
        String key = ProjectAccess.key(file);
        var requests = new ArrayList<Validation>();
        var pipelines = new LinkedHashSet<String>();
        for (var c : PipelineContexts.of(b.project).affected(file)) {
            var w = c.graph();
            if (!w.visible(ProjectAccess.key(c.root())).contains(key)) continue;
            if (c.pipeline() != null) pipelines.add(c.pipeline());
            if (!b.add(c)) continue;
            if (issue == null && diagnostic == null) {
                if (!selected.equals(InspectionRepairs.entryPoint(w, key)))
                    throw b.error(key, 0, "Cannot generate an entry point in " + c.label());
                b.edits.add(selected.edit());
                requests.add(new Validation(c, NativeCompiler.Operation.CHECK));
                if (c.pipeline() == null) requests.add(new Validation(c, NativeCompiler.Operation.LINK));
                continue;
            }
            int at = issue == null ? diagnostic.start() : issue.start();
            if (!w.certain(key, at)) throw b.error(key, at, "Uncertain preprocessing in " + c.label());
            if (w.active(key, at)) {
                boolean same;
                if (issue == null) {
                    same = CompilerAdvice.at(w, key, at, diagnostic.compilerMessage()).choices().contains(selected);
                } else {
                    same = w.inspections(key, ProgressManager::checkCanceled).contains(issue) &&
                           InspectionRepairs.choices(w, key, issue, c.config()).contains(selected);
                }
                if (!same) throw b.error(key, at, "The proposed repair differs in " + c.label());
                b.edits.add(selected.edit());
            }
            requests.add(new Validation(c, NativeCompiler.Operation.CHECK));
        }
        return withPipelines(b, requests, pipelines);
    }

    private static Repair withPipelines(Builder b, List<Validation> requests, Set<String> pipelines) {
        for (String name : pipelines) {
            var input = CompilerSupport.pipelineInput(b.project, name);
            for (var stage : input.stages())
                b.add(stage);
            requests.add(new Validation("pipeline " + name, input.request()));
        }
        return new Repair(new Plan(b), requests);
    }

    static Plan cleanup(java.util.function.Supplier<List<MacroCleanup.Selection>> selected) {
        var repair = ReadAction.computeBlocking(() -> prepareCleanup(selected.get()));
        return verify(repair, Map.of());
    }
    private static Repair prepareCleanup(List<MacroCleanup.Selection> selected) {
        var b = new Builder(selected.getFirst().file());
        var files = new LinkedHashSet<PsiFile>();
        var edits = new LinkedHashMap<Editing.Change, InspectionFixes.Edit>();
        for (var entry : selected) {
            var file = entry.file();
            var fix = entry.fix();
            var change = fix.choice().edit();
            if (file.getProject() != b.project || !file.isValid() || !file.isWritable()
                || !ProjectAccess.key(file).equals(change.file()) || fix.suppression()
                || fix.issue().rule() != Editing.Rule.DUPLICATE_MACRO || !change.text().isEmpty()
                || !fix.revision().equals(Diagnostics.Revision.of(file))) throw stale();
            var previous = edits.putIfAbsent(change, fix);
            if (previous != null && !previous.equals(fix)) throw stale();
            files.add(file);
        }

        // Work backwards. Removing the second definition first would invalidate the
        // third definition in a chain and would shift later UTF-16 offsets.
        var ordered = new ArrayList<>(edits.keySet());
        ordered.sort(Comparator.comparing(Editing.Change::file)
            .thenComparing(Comparator.comparingInt(Editing.Change::start).reversed()));
        var requests = new ArrayList<Validation>();
        var pipelines = new LinkedHashSet<String>();
        for (var context : PipelineContexts.of(b.project).affected(files)) {
            var graph = context.graph();
            var root = ProjectAccess.key(context.root());
            var visible = graph.visible(root);
            if (ordered.stream().noneMatch(edit -> visible.contains(edit.file()))) continue;
            if (context.pipeline() != null) pipelines.add(context.pipeline());
            if (!b.add(context)) continue;
            var sources = new LinkedHashMap<>(graph.files);
            for (var change : ordered) {
                ProgressManager.checkCanceled();
                String key = change.file();
                if (!visible.contains(key)) continue;
                var selectedFix = edits.get(change);
                var issue = selectedFix.issue();
                var syntax = graph.files.get(key);
                if (!graph.certain(key, change.start()) || !graph.active(key, change.start())
                    || InspectionSuppressions.suppressed(syntax, issue)
                    || !graph.inspections(key, ProgressManager::checkCanceled).contains(issue)
                    || !InspectionRepairs.choices(graph, key, issue, context.config()).contains(selectedFix.choice()))
                    throw b.error(key, change.start(), "Cannot remove this definition in " + context.label());
                b.edits.add(change);
                sources.put(key, new Syntax(syntax.source.substring(0, change.start())
                    + syntax.source.substring(change.end())));
                graph = new Workspace(sources, context.includeRoots(), context.config(), root, graph.includesEnabled());
            }
            requests.add(new Validation(context, NativeCompiler.Operation.CHECK));
        }
        if (!b.edits.equals(edits.keySet())) throw stale();
        return withPipelines(b, requests, pipelines);
    }

    record HeaderPlan(Repair repair, Map<String, String> additions) {
        Plan verified() {
            try {
                return verify(repair, additions);
            } catch (IllegalStateException | LinkageError ex) {
                throw new IllegalArgumentException(
                    "Native validation is unavailable. No include was changed.", ex);
            }
        }
    }
    static HeaderPlan header(PsiFile file, Editing.Change edit, int at, HeaderRepairs.Candidate choice) {
        var b = new Builder(file);
        var contexts = PipelineContexts.of(b.project);
        var header = ProjectAccess.psi(b.project, choice.header());
        if (header == null) throw stale();
        String key = edit.file();
        var extra = ProjectAccess.sources(header);
        if (extra.files.containsKey(key) || extra.files.get(choice.header()).hasVersion())
            throw new IllegalArgumentException(
                "The selected header is a shader root or creates an include cycle.");
        var additions = new LinkedHashMap<String, String>();
        extra.files.forEach((k, v) -> additions.put(k, v.source));
        // A header can have different nested dependencies in each consuming stage.
        if (choice.function() == null) b.missingInclude = edit;
        var requests = new ArrayList<Validation>();
        var pipelines = new LinkedHashSet<String>();
        for (var c : contexts.affected(file)) {
            var w = c.graph();
            String root = ProjectAccess.key(c.root());
            if (!w.visible(root).contains(key)) continue;
            if (c.pipeline() != null) pipelines.add(c.pipeline());
            if (!b.add(c)) continue;
            if (!w.active(key, at) || !w.includesAllowed(key, at) || w.visible(root).contains(choice.header()))
                throw b.error(key, at, "Inactive or already included in " + c.label());
            var sources = new LinkedHashMap<>(w.files);
            sources.putAll(extra.files);
            var before = sources.get(key).source;
            var after =
                new Syntax(before.substring(0, edit.start()) + edit.text() + before.substring(edit.end()));
            sources.put(key, after);
            var next = new Workspace(sources, c.includeRoots(), c.config(), root, true);
            b.remember(next);
            for (var path : next.visible(root)) {
                if (!path.equals(key)) b.capture(path, next.files.get(path));
            }
            var inserted =
                after.includes.stream()
                    .filter(
                        inc -> inc.start() >= edit.start() && inc.end() <= edit.start() + edit.text().length())
                    .findFirst()
                    .orElseThrow(RefactoringEdits::stale);
            if (!next.certain(key, inserted.start()) || !choice.header().equals(next.include(key, inserted)))
                throw b.error(key, at, "The header is shadowed, cyclic or incomplete in " + c.label());
            if (choice.function() != null) {
                var hits = next.resolve(key, at + edit.text().length());
                if (hits.size() != 1 || !choice.header().equals(hits.getFirst().file()) ||
                    !choice.function().equals(hits.getFirst().symbol()))
                    throw b.error(key, at, "The selected overload cannot be verified in " + c.label());
            }
            b.edits.add(edit);
            requests.add(new Validation(c, NativeCompiler.Operation.CHECK));
        }
        return new HeaderPlan(withPipelines(b, requests, pipelines), additions);
    }

    public static Plan rename(PsiElement declaration, String name) {
        if (!declaration.isValid()) throw stale();
        var file = declaration.getContainingFile();
        var s = SymbolNavigation.symbol(declaration);
        if (s == null) throw stale();
        if (!s.local() && file.getName().toLowerCase(Locale.ROOT).endsWith(".glslh")
            && !Settings.of(file.getProject()).getState().includesEnabled)
            throw new IllegalArgumentException(file.getName() + " — enable includes to check the header's users");
        return symbolEdits(file, new Workspace.Location(ProjectAccess.key(file), s), Objects.requireNonNull(name));
    }
    public static Plan inline(PsiFile file, int offset) {
        var graph = ProjectAccess.graph(file);
        var key = ProjectAccess.key(file);
        var model = graph.files.get(key);
        var hits = graph.resolve(key, offset);
        int i = model.indexAt(offset);
        if (hits.isEmpty() && model.ident(i - 1) && model.code.get(i - 1).end() == offset)
            hits = graph.resolve(key, offset - 1);
        if (hits.isEmpty()) {
            for (var s : model.symbols)
                if (s.kind() == Syntax.Kind.LOCAL && s.start() <= offset && offset <= s.at()) {
                    hits = graph.resolve(key, s.at());
                    break;
                }
        }
        if (hits.size() != 1 || hits.getFirst().symbol().kind() != Syntax.Kind.LOCAL)
            throw new IllegalArgumentException("Place the caret on an active local variable");
        return symbolEdits(file, hits.getFirst(), null);
    }
    private static Plan symbolEdits(PsiFile file, Workspace.Location target, String name) {
        var b = new Builder(file);
        var provider = PipelineContexts.of(b.project);
        var s = target.symbol();
        var inactive = new HashSet<Workspace.Use>();
        var active = new HashSet<Workspace.Use>();
        var checked = new LinkedHashMap<PipelineContexts.Context, Set<Editing.Change>>();
        for (var c : provider.affected(file)) {
            if (!b.add(c)) continue;
            var w = c.graph();
            if (!w.visible(ProjectAccess.key(c.root())).contains(target.file())
                && w.certain(ProjectAccess.key(c.root()), 0)) {
                checked.put(c, Set.of());
                continue;
            }
            if (!w.certain(target.file(), s.at()))
                throw b.error(target.file(), s.at(), "Uncertain declaration in " + c.root().getName() + " · " + c.label());
            if (!w.active(target.file(), s.at())) {
                checked.put(c, Set.of());
                continue;
            }
            if (w.mayExpand(s.name()) || name != null && w.mayExpand(name))
                throw b.error(target.file(), s.at(), "Macro expansion may use this name in " + c.label());
            for (String path : w.visible(target.file())) {
                if (s.local() && !path.equals(target.file())) continue;
                for (var t : w.files.get(path).code) {
                    if (!t.text().equals(s.name()) || s.local() && (t.start() < s.at() || t.start() >= s.scopeEnd()))
                        continue;
                    if (!w.certain(path, t.start()))
                        throw b.error(path, t.start(), "Uncertain reference in " + c.label());
                    var use = new Workspace.Use(path, t.start(), t.end());
                    if (w.active(path, t.start())) active.add(use);
                    else inactive.add(use);
                }
            }
            try {
                var changes = name == null ? Editing.inline(w, target) : Editing.rename(w, target, name);
                b.edits.addAll(changes);
                checked.put(c, Set.copyOf(changes));
            } catch (IllegalArgumentException ex) {
                throw b.error(target.file(), s.at(), c.label() + " — " + ex.getMessage());
            }
        }
        inactive.removeAll(active);
        for (var use : inactive)
            throw b.error(use.file(), use.start(), "No active configuration can resolve this reference");

        // A changed header can also be used from a root where the target is not even included.
        var touched = b.edits.stream().map(Editing.Change::file).distinct().filter(path -> !path.equals(target.file()))
            .map(path -> b.inputs.get(path).file()).toList();
        if (!touched.isEmpty())
            for (var other : provider.affected(touched))
                if (b.add(other)) checked.put(other, Set.of());
        checked.forEach((c, changes) -> {
            var w = c.graph();
            for (var edit : b.edits) {
                int at = edit.text().isEmpty() ? s.at() : edit.start();
                if (w.files.containsKey(edit.file()) && w.active(edit.file(), at) && !changes.contains(edit))
                    throw b.error(edit.file(), at, "Different binding in " + c.root().getName() + " · " + c.label());
            }
        });
        return new Plan(b);
    }

    public static Plan extract(PsiFile file, int start, int end, String name) {
        var text = file.getViewProvider().getContents();
        if (start < 0 || end > text.length()) throw stale();
        while (start < end && Character.isWhitespace(text.charAt(start))) start++;
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
        if (start >= end) throw new IllegalArgumentException("Select an expression or complete statements");
        var b = new Builder(file);
        String key = ProjectAccess.key(file);
        if (!ProjectAccess.graph(file).active(key, start))
            throw b.error(key, start, "Select active code");
        List<Editing.Change> expected = null;
        List<List<Workspace.Location>> bindings = null;
        for (var c : PipelineContexts.of(b.project).affected(file)) {
            if (!b.add(c)) continue;
            var w = c.graph();
            var model = w.files.get(key);
            if (!w.visible(ProjectAccess.key(c.root())).contains(key)
                && w.certain(ProjectAccess.key(c.root()), 0)) continue;
            if (!w.certain(key, start) || !w.active(key, start))
                throw b.error(key, start, "Selection is inactive or uncertain in " + c.label());
            var refs = new ArrayList<List<Workspace.Location>>();
            for (int i = model.indexAt(start); i < model.code.size() && model.code.get(i).start() < end; i++) {
                if (!model.ident(i)) continue;
                int at = model.code.get(i).start();
                if (!w.certain(key, at) || w.mayExpand(model.word(i)))
                    throw b.error(key, at, "Uncertain or macro-generated reference in " + c.label());
                refs.add(w.resolve(key, at));
            }
            List<Editing.Change> changes;
            try {
                changes = Editing.extract(w, key, start, end, name);
            } catch (IllegalArgumentException ex) {
                throw b.error(key, start, c.label() + " — " + ex.getMessage());
            }
            if (w.mayExpand(name) || expected != null && (!expected.equals(changes) || !bindings.equals(refs)))
                throw b.error(key, start, "Conflicting function or reference in " + c.label());
            bindings = refs;
            expected = changes;
            b.edits.addAll(changes);
        }
        return new Plan(b);
    }
}
