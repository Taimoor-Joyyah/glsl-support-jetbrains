package com.glslsupport.ide;

import com.glslsupport.lang.*;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.codeInspection.*;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.*;
import com.intellij.openapi.project.*;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.*;
import java.util.*;
import org.jetbrains.annotations.NotNull;

final class InspectionFixes {
    private InspectionFixes() {}
    static LocalQuickFix[] forFinding(
        PsiFile file, PipelineContexts.Context context, Editing.Finding issue, boolean live) {
        var fixes = new ArrayList<LocalQuickFix>();
        String key = ProjectAccess.key(file);
        var syntax = context.graph().files.get(key);
        var revision = Diagnostics.Revision.of(file);
        if (live || issue.rule() == Editing.Rule.DUPLICATE_MACRO) {
            for (var choice : InspectionRepairs.choices(context.graph(), key, issue, context.config())) {
                var edit = new Edit(revision, issue, choice, false);
                fixes.add(issue.rule() == Editing.Rule.DUPLICATE_MACRO ? new MacroCleanup(edit) : edit);
            }
        }
        if (live) {
            if (!issue.related().isEmpty()) fixes.add(new Related(revision, issue));
            switch (issue.rule()) {
                case SHADOWING -> {
                    fixes.add(new Inspect(revision, issue, Action.RENAME, null));
                    fixes.add(new Inspect(revision, issue, Action.USAGES, null));
                }
                case UNUSED_LOCAL, UNUSED_PARAMETER -> fixes.add(new Inspect(revision, issue, Action.USAGES, null));
                case MISSING_VERSION -> fixes.add(new Inspect(revision, issue, Action.VARIANT, null));
                case DUPLICATE_MACRO, CONDITIONAL_MACRO -> {
                    if (issue.rule() == Editing.Rule.CONDITIONAL_MACRO)
                        fixes.add(new Inspect(revision, issue, Action.VARIANT, null));
                    else if (!issue.related().isEmpty()) fixes.add(new Inspect(revision, issue, Action.COMPARE, null));
                    fixes.add(new Inspect(revision, issue, Action.TRACE, null));
                }
                default -> {
                    String name = builtin(syntax, issue);
                    if (name != null) fixes.add(new Inspect(revision, issue, Action.REFERENCE, name));
                }
            }
            var suppression = InspectionSuppressions.suppress(key, syntax, issue);
            if (suppression != null) {
                boolean directive =
                    syntax.code.get(syntax.indexAt(issue.start())).kind() == Lexer.Kind.DIRECTIVE;
                String label = directive ? "Suppress for this directive" : "Suppress for this statement";
                fixes.add(new Edit(revision, issue, new InspectionRepairs.Choice(label, suppression), true));
            }
        }
        return fixes.toArray(LocalQuickFix[]::new);
    }

    private static String builtin(Syntax syntax, Editing.Finding issue) {
        return switch (issue.rule()) {
            case CLAMP_BOUNDS -> "clamp";
            case SMOOTHSTEP_EDGES -> "smoothstep";
            case POW_DOMAIN -> "pow";
            case ZERO_NORMALIZE -> "normalize";
            case SINGULAR_INVERSE -> "inverse";
            case TEXEL_FETCH_BOUNDS -> "texelFetch";
            case DIVERGENT_BARRIER -> "barrier";
            case BITFIELD_RANGE, MATH_DOMAIN -> {
                int start = syntax.indexAt(issue.start());
                String name = null;
                for (int i = start - 1; i > Math.max(0, start - 64); i--) {
                    if (syntax.word(i).equals("(") && syntax.match[i] > start && syntax.ident(i - 1)) {
                        name = syntax.word(i - 1);
                        break;
                    }
                }
                yield name;
            }
            case DISCARDED_RESULT, DERIVATIVE_IN_BRANCH -> syntax.word(syntax.indexAt(issue.start()));
            default -> null;
        };
    }

    private enum Action { RENAME, USAGES, COMPARE, REFERENCE, TRACE, VARIANT }
    private record Inspect(Diagnostics.Revision revision, Editing.Finding issue, Action action, String name)
        implements LocalQuickFix {
        @Override public boolean startInWriteAction() { return false; }
        @Override public boolean availableInBatchMode() { return false; }
        @Override public @NotNull String getFamilyName() {
            return switch (action) {
                case RENAME -> "Rename inner declaration…";
                case USAGES -> "Find usages";
                case COMPARE -> "Compare definitions";
                case TRACE -> "Inspect macro trace";
                case VARIANT -> issue.rule() == Editing.Rule.MISSING_VERSION
                    ? "Configure variant version…" : "Open variant settings";
                case REFERENCE -> "Open " + name + " in OpenGL Docs";
            };
        }
        @Override public void applyFix(@NotNull Project p, @NotNull ProblemDescriptor problem) {
            var element = problem.getPsiElement();
            if (element == null || !element.isValid()) return;
            var file = element.getContainingFile();
            if (!revision.equals(Diagnostics.Revision.of(file))) return;
            if (action == Action.REFERENCE) {
                ReferenceDocs.openSymbol(p, name);
                return;
            }
            if (action == Action.COMPARE) {
                compare(p, file, issue.start(), issue.related().getFirst());
                return;
            }
            if (action == Action.VARIANT || action == Action.TRACE) {
                var origin = Diagnostics.Origin.of(PipelineContexts.of(p).current(file));
                if (action == Action.TRACE) TraceInspector.Open.show(file, origin);
                else Variants.open(p, origin, issue.rule() == Editing.Rule.MISSING_VERSION);
                return;
            }
            if (DumbService.isDumb(p)) {
                DumbService.getInstance(p).showDumbModeNotification("Retry this action after indexing finishes");
                return;
            }
            var symbol = ProjectAccess.model(file).declaration(issue.start());
            if (symbol == null) return;
            var named = ProjectAccess.named(file, new Workspace.Location(ProjectAccess.key(file), symbol));
            if (named == null) return;
            if (action == Action.RENAME) {
                com.intellij.refactoring.RefactoringActionHandlerFactory.getInstance().createRenameHandler()
                    .invoke(p, new PsiElement[]{named}, com.intellij.openapi.actionSystem.DataContext.EMPTY_CONTEXT);
            } else {
                var find = com.intellij.find.FindManager.getInstance(p);
                if (find.canFindUsages(named)) find.findUsages(named);
            }
        }
    }
    static void compare(Project project, PsiFile file, int current, Editing.Site site) {
        var previous = ProjectAccess.psi(project, site.file());
        if (previous == null) return;
        var left = ProjectAccess.model(previous);
        var right = ProjectAccess.model(file);
        int i = left.indexAt(site.start()), j = right.indexAt(current);
        if (i >= left.code.size() || j >= right.code.size()) return;
        var before = left.code.get(i);
        var after = right.code.get(j);
        if (before.kind() != Lexer.Kind.DIRECTIVE || after.kind() != Lexer.Kind.DIRECTIVE) return;
        var factory = com.intellij.diff.DiffContentFactory.getInstance();
        var type = GlslLanguage.Type.INSTANCE;
        var diff = new com.intellij.diff.requests.SimpleDiffRequest("Compare GLSL Macro Definitions",
            factory.create(project, before.text(), type), factory.create(project, after.text(), type),
            Settings.relative(project, site.file()) + " · previous definition",
            Settings.relative(project, ProjectAccess.key(file)) + " · current definition");
        com.intellij.diff.DiffManager.getInstance().showDiff(project, diff);
    }
    private record Related(Diagnostics.Revision revision, Editing.Finding issue) implements LocalQuickFix {
        @Override
        public @NotNull String getFamilyName() {
            return switch (issue.rule()) {
                case SHADOWING -> "Go to hidden declaration";
                case DUPLICATE_MACRO, CONDITIONAL_MACRO -> "Go to previous definition";
                case OVERLAPPING_OUTPUTS -> "Go to first output argument";
                case SELF_ASSIGNMENT -> "Go to assignment target";
                default -> "Go to controlling statement";
            };
        }
        @Override
        public boolean startInWriteAction() {
            return false;
        }
        @Override
        public boolean availableInBatchMode() {
            return false;
        }
        @Override
        public void applyFix(@NotNull Project p, @NotNull ProblemDescriptor problem) {
            var element = problem.getPsiElement();
            if (element == null || !revision.equals(Diagnostics.Revision.of(element.getContainingFile())))
                return;
            var site = issue.related().getFirst();
            var target = ProjectAccess.psi(p, site.file());
            if (target != null && target.getVirtualFile() != null)
                new OpenFileDescriptor(p, target.getVirtualFile(), site.start()).navigate(true);
        }
    }

    record Edit(Diagnostics.Revision revision, Editing.Finding issue, InspectionRepairs.Choice choice,
        boolean suppression) implements LocalQuickFix {
        @Override
        public @NotNull String getFamilyName() {
            return choice.title();
        }
        @Override
        public @NotNull String getName() {
            return choice.title();
        }
        @Override
        public boolean startInWriteAction() {
            return suppression;
        }
        @Override
        public boolean availableInBatchMode() {
            return false;
        }
        private boolean replace(PsiFile file) {
            var edit = choice.edit();
            var doc = file.getViewProvider().getDocument();
            if (doc == null || !doc.isWritable() || edit.end() > doc.getTextLength() ||
                (edit.start() == edit.end() ? doc.getOffsetGuard(edit.start()) != null
                                            : doc.getRangeGuard(edit.start(), edit.end()) != null))
                return false;
            doc.replaceString(edit.start(), edit.end(), edit.text());
            PsiDocumentManager.getInstance(file.getProject()).commitDocument(doc);
            return true;
        }
        @Override
        public @NotNull IntentionPreviewInfo generatePreview(@NotNull Project p, @NotNull ProblemDescriptor d) {
            var element = d.getPsiElement();
            if (element == null) return IntentionPreviewInfo.EMPTY;
            var copy = element.getContainingFile();
            if (copy.isPhysical() || copy == copy.getOriginalFile() ||
                !copy.textMatches(copy.getOriginalFile()) ||
                !revision.equals(Diagnostics.Revision.of(copy.getOriginalFile())))
                return IntentionPreviewInfo.EMPTY;
            return replace(copy) ? IntentionPreviewInfo.DIFF : IntentionPreviewInfo.EMPTY;
        }
        @Override
        public void applyFix(@NotNull Project p, @NotNull ProblemDescriptor d) {
            var element = d.getPsiElement();
            if (element == null || !element.isValid()) return;
            var file = element.getContainingFile();
            if (!file.isWritable() || !revision.equals(Diagnostics.Revision.of(file))) return;
            if (suppression) {
                replace(file);
                return;
            }
            verifiedRepair(p, file, revision, issue, choice, null);
        }
    }
    static void verifiedRepair(Project p, PsiFile file, Diagnostics.Revision revision, Editing.Finding issue,
        InspectionRepairs.Choice choice, Diagnostics.Issue diagnostic) {
        if (DumbService.isDumb(p)) {
            DumbService.getInstance(p).showDumbModeNotification(
                "Retry this GLSL repair after indexing finishes");
            return;
        }
        try {
            var plan = ProgressManager.getInstance().runProcessWithProgressSynchronously(
                (ThrowableComputable<RefactoringEdits.Plan, RuntimeException>)()
                    -> RefactoringEdits.repair(file, revision, issue, choice, diagnostic),
                "Checking GLSL Variants and Pipelines", true, p);
            if (plan != null) plan.apply(choice.title());
        } catch (IllegalArgumentException | IllegalStateException | LinkageError ex) {
            Messages.showWarningDialog(
                p, Objects.toString(ex.getMessage(), "Unable to verify this change"), choice.title());
        }
    }
}
