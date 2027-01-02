package com.glslsupport.ide;
import com.glslsupport.bridge.*;
import com.glslsupport.lang.*;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.lang.annotation.*;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.fileEditor.*;
import com.intellij.openapi.fileEditor.ex.*;
import com.intellij.openapi.project.*;
import com.intellij.openapi.util.*;
import com.intellij.psi.*;
import java.util.*;
import org.jetbrains.annotations.*;

public final class Diagnostics
    extends ExternalAnnotator<Diagnostics.Input, Diagnostics.Report> implements DumbAware {
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("'([^']+)'");
    static final Key<Long> SAVED = Key.create("glslsupport.savedVariants");
    record Job(Origin origin, Workspace graph, NativeCompiler.Request request) {
        Job(PipelineContexts.Context c) {
            this(Origin.of(c), c.graph(), c.request(NativeCompiler.Operation.CHECK));
        }
    }
    public record Origin(String root, String pipeline, String assigned, String variantId, String variantName,
                         ShaderConfig.Stage stage) {
        static Origin of(PipelineContexts.Context c) {
            return new Origin(ProjectAccess.key(c.root()), c.pipeline(), c.assignedStage(), c.variantId(),
                c.variantName(), c.config().stage());
        }
        String label() {
            return (pipeline == null ? "File" : pipeline) + " · " + stage + " · " + variantName
                + " · " + root.substring(root.lastIndexOf('/') + 1);
        }
    }
    public record Site(String file, int start, int end, int line) {
        public String toString() { return file + ":" + line; }
    }
    public record Source(Origin origin, Site failure, List<Site> chain) {}
    private record KeyedIssue(HighlightSeverity severity, int start, int end, String message, Site failure,
                              CompilerAdvice advice, String compilerMessage) {}
    public record Revision(long document, long psi, long settings, long choices, long structure) {
        static Revision of(PsiFile file) {
            var project = file.getProject();
            return new Revision(file.getModificationStamp(),
                com.intellij.psi.util.PsiModificationTracker.getInstance(project).getModificationCount(),
                Settings.of(project).changes.getModificationCount(),
                PipelineContexts.of(project).selectionChanges.getModificationCount(),
                com.intellij.openapi.vfs.VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS.getModificationCount());
        }
    }
    public record Input(Project project, String main, Syntax file, List<Job> jobs, Revision stamp) {}
    public record Report(Revision stamp, List<Issue> issues) {
        public List<com.intellij.codeInsight.intention.IntentionAction> actions(Issue issue) {
            return DiagnosticActions.actions(issue, stamp);
        }
    }
    public record Issue(HighlightSeverity severity, int start, int end, String message, List<Source> sources,
                        CompilerAdvice advice, String compilerMessage) {
        public Issue(HighlightSeverity severity, int start, int end, String message, List<Source> sources) {
            this(severity, start, end, message, sources, null, message);
        }
        public Issue(HighlightSeverity severity, int start, int end, String message, List<Source> sources,
                     CompilerAdvice advice) {
            this(severity, start, end, message, sources, advice, message);
        }
    }
    @Override
    public Input collectInformation(@NotNull PsiFile file, @NotNull Editor editor, boolean hasErrors) {
        return collectInformation(file);
    }
    @Override
    public Input collectInformation(@NotNull PsiFile file) {
        if (!(file instanceof GlslLanguage.File))
            return null;
        var revision = Revision.of(file);
        var settings = Settings.of(file.getProject());
        if (!settings.getState().diagnostics
            || CompilerSupport.of(file.getProject()).waiting(file.getVirtualFile()))
            return null;
        var jobs = new ArrayList<Job>();
        var document = PsiDocumentManager.getInstance(file.getProject()).getDocument(file);
        boolean saved =
            document != null && Objects.equals(document.getUserData(SAVED), document.getModificationStamp());
        var compiler = CompilerSupport.of(file.getProject());
        var contexts = PipelineContexts.of(file.getProject());
        var context = contexts.current(file);
        var roots = context.pipeline() != null || !contexts.automatic(file) || !contexts.matches(file).isEmpty()
            ? List.of(context.root()) : compiler.owners(file);
        if (roots.isEmpty()) roots = List.of(file);
        if (context.pipeline() != null)
            jobs.add(new Job(context));
        for (var root : roots) {
            if (saved) {
                for (var v : settings.variants(root)) jobs.add(new Job(contexts.build(root, null, "", v.id)));
            } else if (context.pipeline() == null) {
                jobs.add(new Job(context.root() == root ? context : contexts.standalone(root)));
            }
        }
        var watched = new HashSet<String>();
        for (var job : jobs) {
            watched.addAll(job.graph.inputPaths());
            job.request.units().forEach(unit -> watched.add(unit.path()));
        }
        watched.remove(ProjectAccess.key(file));
        compiler.track(file, watched, roots.size() == 1 && roots.getFirst().equals(file));
        return new Input(file.getProject(), ProjectAccess.key(file), ProjectAccess.model(file), jobs, revision);
    }
    @Override
    public Report doAnnotate(Input input) {
        if (input == null)
            return null;
        var merged = new LinkedHashMap<KeyedIssue, Set<Source>>();
        for (var job : input.jobs) {
            com.intellij.openapi.progress.ProgressManager.checkCanceled();
            NativeCompiler.Result result;
            try {
                result = CompilerSupport.of(input.project).analyze(job.request);
            } catch (LinkageError | IllegalStateException e) {
                return new Report(input.stamp,
                    List.of(new Issue(HighlightSeverity.WARNING, 0, Math.min(1, input.file.source.length()),
                        "GLSL compiler unavailable: " + e.getMessage(), List.of())));
            }
            String root = job.request.units().getFirst().path();
            var diagnostics = result.diagnostics(root);
            boolean disabledInclude = !job.request.includesEnabled() && diagnostics.stream()
                .anyMatch(d -> d.message().contains(DiagnosticActions.DISABLED));
            for (var d : diagnostics) {
                boolean local = d.file().equals(input.main);
                if (!local && !root.equals(input.main))
                    continue;
                var chain = chain(job.graph, root, d.file());
                var model = job.graph.files.get(d.file());
                int offset = model == null ? 0 : NativeCompiler.offset(model.source, d.line(), d.column());
                int a = 0, b = 0;
                boolean ambiguous = false;
                if (local) {
                    a = NativeCompiler.offset(input.file.source, d.line(), d.column());
                    b = input.file.source.indexOf('\n', a);
                    if (b < 0)
                        b = input.file.source.length();
                    if (disabledInclude && d.message().contains(DiagnosticActions.DISABLED)) {
                        int lineStart = NativeCompiler.offset(input.file.source, d.line(), 0);
                        for (var inc : input.file.includes)
                            if (inc.start() >= lineStart && inc.start() < b) {
                                a = inc.start();
                                b = inc.end();
                                break;
                            }
                    }
                    int op = input.file.indexAt(a);
                    if (d.message().contains("swizzle") && d.message().contains("duplicate components")
                        && d.column() > 0 && op >= 2 && input.file.word(op - 2).equals(".")
                        && input.file.ident(op - 1)) {
                        var selector = input.file.code.get(op - 1);
                        a = selector.start();
                        b = selector.end();
                    }
                    var quoted = QUOTED.matcher(d.message());
                    if (quoted.find()) {
                        String word = quoted.group(1);
                        int from = input.file.source.lastIndexOf('\n', Math.max(0, a - 1)) + 1;
                        int nearest = -1, distance = Integer.MAX_VALUE;
                        for (int i = input.file.indexAt(from);
                            i < input.file.code.size() && input.file.code.get(i).start() < b; i++) {
                            var token = input.file.code.get(i);
                            if (!token.text().equals(word))
                                continue;
                            if (d.message().contains("swizzle") && !input.file.word(i - 1).equals("."))
                                continue;
                            int delta = d.column() > 0 ? Math.abs(token.start() - a) : 0;
                            if (delta < distance) {
                                distance = delta;
                                nearest = i;
                            } else if (delta == distance) nearest = -1;
                        }
                        ambiguous = nearest < 0 && distance != Integer.MAX_VALUE;
                        if (nearest >= 0) {
                            var token = input.file.code.get(nearest);
                            a = token.start();
                            b = token.end();
                            if (d.message().contains("unknown swizzle selection")) {
                                for (int n = 0; n < word.length(); n++) {
                                    if ("xyzwrgbastpq".indexOf(word.charAt(n)) < 0) {
                                        a += n;
                                        b = a + 1;
                                        break;
                                    }
                                }
                            }
                        }
                    }
                } else if (!chain.isEmpty()) {
                    var inc = chain.getFirst();
                    a = inc.start();
                    b = inc.end();
                }
                var msg = local ? d.message() : d.file() + ":" + d.line() + " — " + d.message();
                if (local && job.request.includesEnabled() && msg.contains("include") && msg.contains("header")) {
                    int lineStart=NativeCompiler.offset(input.file.source,d.line(),0);
                    int lineEnd=input.file.source.indexOf('\n',lineStart);
                    if (lineEnd<0) lineEnd=input.file.source.length();
                    for (var inc:input.file.includes) {
                        if (inc.start()<lineStart || inc.end()>lineEnd || job.graph.include(input.main,inc)!=null) continue;
                        a=inc.start();
                        b=inc.end();
                        msg+=" · Searched "+String.join(", ",Workspace.includeDirectories(input.main,inc.system(),job.request.includeRoots()));
                        break;
                    }
                }
                var failure = new Site(d.file(), local ? a : offset, local ? b : offset, d.line());
                var advice = local && !ambiguous ? CompilerAdvice.at(job.graph, input.main, a, d.message()) : null;
                if (advice!=null && !advice.explanation().isBlank()) msg += " · "+advice.explanation();
                var issue = new KeyedIssue(d.severity().equals("WARNING") ? HighlightSeverity.WARNING :
                    HighlightSeverity.ERROR, a, b, msg, failure, advice, d.message());
                if (model != null)
                    merged.computeIfAbsent(issue, k -> new LinkedHashSet<>()).add(new Source(job.origin, failure, chain));
                else
                    merged.computeIfAbsent(issue, k -> new LinkedHashSet<>());
            }
        }
        var issues = new ArrayList<Issue>();
        merged.forEach((i, sources) -> {
            var labels = sources.stream().map(s -> s.origin.label()).distinct().toList();
            String suffix = labels.isEmpty() ? "" : " [" + String.join(", ", labels) + "]";
            issues.add(new Issue(i.severity, i.start, i.end, i.message + suffix, List.copyOf(sources),
                i.advice, i.compilerMessage));
        });
        return new Report(input.stamp, issues);
    }
    static List<Site> chain(Workspace graph, String root, String wanted) {
        if (!graph.includesEnabled() || wanted.equals(root) || !graph.files.containsKey(wanted)) return List.of();
        var sites = new ArrayList<Site>();
        return findPath(graph, root, wanted, sites, new HashSet<>()) ? List.copyOf(sites) : List.of();
    }
    private static boolean findPath(Workspace graph, String path, String wanted, List<Site> sites, Set<String> seen) {
        if (sites.size() >= 64 || !seen.add(path)) return false;
        var syntax = graph.files.get(path);
        for (var inc : syntax.includes) {
            String next = graph.include(path, inc);
            if (next == null) continue;
            int line = 1;
            for (int i = 0; i < inc.start(); i++) if (syntax.source.charAt(i) == '\n') line++;
            sites.add(new Site(path, inc.start(), inc.end(), line));
            if (next.equals(wanted) || findPath(graph, next, wanted, sites, seen)) return true;
            sites.removeLast();
        }
        return false;
    }
    @Override
    public void apply(@NotNull PsiFile file, Report report, @NotNull AnnotationHolder holder) {
        if (report == null) return;
        if (!report.stamp.equals(Revision.of(file))
            || !PsiDocumentManager.getInstance(file.getProject()).isCommitted(file.getViewProvider().getDocument())) {
            // A concurrent VFS refresh or PSI commit can invalidate the final pass after
            // typing. Discard its diagnostics, but don't leave the editor without a pass.
            var compiler = CompilerSupport.of(file.getProject());
            var target = file.getVirtualFile();
            if (target != null && target.isValid() && !compiler.waiting(target)) compiler.schedule(target);
            return;
        }
        for (var i : report.issues) {
            int len = file.getTextLength();
            int a = Math.min(i.start, len), b = Math.min(i.end, len);
            var annotation = holder.newAnnotation(i.severity, i.message);
            if (b > a)
                annotation.range(new TextRange(a, b));
            else
                annotation.fileLevel();
            report.actions(i).forEach(annotation::withFix);
            annotation.create();
        }
    }
    public static final class Saved implements FileDocumentManagerListener {
        @Override
        public void beforeDocumentSaving(@NotNull Document doc) {
            var v = FileDocumentManager.getInstance().getFile(doc);
            if (v == null || v.getFileType() != GlslLanguage.Type.INSTANCE)
                return;
            doc.putUserData(SAVED, doc.getModificationStamp());
            for (var p : ProjectManager.getInstance().getOpenProjects()) {
                if (p.isDisposed() || !com.intellij.openapi.roots.ProjectFileIndex.getInstance(p).isInContent(v)
                    && !FileEditorManager.getInstance(p).isFileOpen(v))
                    continue;
                CompilerSupport.of(p).ready(v);
                var f = PsiManager.getInstance(p).findFile(v);
                if (f != null)
                    DaemonCodeAnalyzer.getInstance(p).restart(f, "GLSL shader saved");
            }
        }
    }
}
