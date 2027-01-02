package com.glslsupport.ide;

import com.glslsupport.lang.Editing.Rule;
import com.intellij.codeInspection.*;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.*;
import com.intellij.psi.util.PsiTreeUtil;
import com.glslsupport.lang.InspectionSuppressions;
import java.util.Map;
import org.jdom.Element;
import org.jetbrains.annotations.*;

public abstract class Inspections extends LocalInspectionTool {
    private final Rule rule;
    private Inspections(Rule rule) {
        this.rule = rule;
    }

    public static final class UnusedLocal extends Inspections {
        public UnusedLocal() {
            super(Rule.UNUSED_LOCAL);
        }
    }
    public static final class Shadowing extends Inspections {
        public Shadowing() {
            super(Rule.SHADOWING);
        }
    }
    public static final class DuplicateMacro extends Inspections {
        public DuplicateMacro() {
            super(Rule.DUPLICATE_MACRO);
        }
    }
    public static final class UnreachableCode extends Inspections {
        public UnreachableCode() {
            super(Rule.UNREACHABLE_CODE);
        }
    }
    public static final class MissingVersion extends Inspections {
        public MissingVersion() {
            super(Rule.MISSING_VERSION);
        }
    }
    public static final class EmptyControlBody extends Inspections {
        public EmptyControlBody() {
            super(Rule.EMPTY_CONTROL_BODY);
        }
    }
    public static final class UnusedParameter extends Inspections {
        public UnusedParameter() {
            super(Rule.UNUSED_PARAMETER);
        }
    }
    public static final class ConditionalMacro extends Inspections {
        public ConditionalMacro() {
            super(Rule.CONDITIONAL_MACRO);
        }
    }
    public static final class AssignmentInCondition extends Inspections {
        public AssignmentInCondition() {
            super(Rule.ASSIGNMENT_IN_CONDITION);
        }
    }
    public static final class ClampBounds extends Inspections {
        public ClampBounds() {
            super(Rule.CLAMP_BOUNDS);
        }
    }
    public static final class SmoothstepEdges extends Inspections {
        public SmoothstepEdges() {
            super(Rule.SMOOTHSTEP_EDGES);
        }
    }
    public static final class IntegerDivision extends Inspections {
        public IntegerDivision() {
            super(Rule.INTEGER_DIVISION);
        }
    }
    public static final class ZeroDivisor extends Inspections {
        public ZeroDivisor() {
            super(Rule.ZERO_DIVISOR);
        }
    }
    public static final class MathDomain extends Inspections {
        public MathDomain() {
            super(Rule.MATH_DOMAIN);
        }
    }
    public static final class PowDomain extends Inspections {
        public PowDomain() {
            super(Rule.POW_DOMAIN);
        }
    }
    public static final class ZeroNormalize extends Inspections {
        public ZeroNormalize() {
            super(Rule.ZERO_NORMALIZE);
        }
    }
    public static final class SingularInverse extends Inspections {
        public SingularInverse() {
            super(Rule.SINGULAR_INVERSE);
        }
    }
    public static final class ShiftCount extends Inspections {
        public ShiftCount() {
            super(Rule.SHIFT_COUNT);
        }
    }
    public static final class BitfieldRange extends Inspections {
        public BitfieldRange() {
            super(Rule.BITFIELD_RANGE);
        }
    }
    public static final class UnsignedZeroComparison extends Inspections {
        public UnsignedZeroComparison() {
            super(Rule.UNSIGNED_ZERO_COMPARISON);
        }
    }
    public static final class DiscardedResult extends Inspections {
        public DiscardedResult() {
            super(Rule.DISCARDED_RESULT);
        }
    }
    public static final class SelfAssignment extends Inspections {
        public SelfAssignment() {
            super(Rule.SELF_ASSIGNMENT);
        }
    }
    public static final class OverlappingOutputs extends Inspections {
        public OverlappingOutputs() {
            super(Rule.OVERLAPPING_OUTPUTS);
        }
    }
    public static final class TexelFetchBounds extends Inspections {
        public TexelFetchBounds() {
            super(Rule.TEXEL_FETCH_BOUNDS);
        }
    }
    public static final class DivergentBarrier extends Inspections {
        public DivergentBarrier() {
            super(Rule.DIVERGENT_BARRIER);
        }
    }
    public static final class DerivativeInBranch extends Inspections {
        public DerivativeInBranch() {
            super(Rule.DERIVATIVE_IN_BRANCH);
        }
    }

    /** Let the IDE own profile and scope persistence. Copy each legacy element before changing its ID. */
    public abstract static class Migrate extends com.intellij.codeInspection.ex.InspectionElementsMergerBase {
        private static final String OLD = "GlslSupportAnalysis";
        private final Rule rule;
        Migrate(Rule rule) {
            this.rule = rule;
        }
        @Override
        public @NotNull String getMergedToolName() {
            return rule.id();
        }
        @Override
        public String @NotNull[] getSourceToolNames() {
            return new String[] {OLD};
        }
        @Override
        public String @NotNull[] getSuppressIds() {
            return getSourceToolNames();
        }
        @Override
        protected Element merge(@NotNull Map<String, Element> settings, boolean defaults) {
            var legacy = settings.get(OLD);
            if (legacy == null || settings.containsKey(rule.id())) return null;
            var result = (Element)legacy.clone();
            result.setAttribute("class", rule.id());
            return result;
        }
    }
    public static final class MigrateUnusedLocal extends Migrate {
        public MigrateUnusedLocal() {
            super(Rule.UNUSED_LOCAL);
        }
    }
    public static final class MigrateShadowing extends Migrate {
        public MigrateShadowing() {
            super(Rule.SHADOWING);
        }
    }
    public static final class MigrateDuplicateMacro extends Migrate {
        public MigrateDuplicateMacro() {
            super(Rule.DUPLICATE_MACRO);
        }
    }
    public static final class MigrateUnreachableCode extends Migrate {
        public MigrateUnreachableCode() {
            super(Rule.UNREACHABLE_CODE);
        }
    }
    public static final class MigrateMissingVersion extends Migrate {
        public MigrateMissingVersion() {
            super(Rule.MISSING_VERSION);
        }
    }

    @Override
    public @NotNull String getShortName() {
        return rule.id();
    }

    @Override
    public @NotNull PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder, boolean onTheFly) {
        return new PsiElementVisitor() {
            @Override
            public void visitFile(@NotNull PsiFile f) {
                if (!(f instanceof GlslLanguage.File)) return;
                var context = PipelineContexts.of(f.getProject()).current(f);
                var graph = context.graph();
                var key = ProjectAccess.key(f);
                var syntax = graph.files.get(key);
                if (syntax == null || !syntax.source.contentEquals(f.getViewProvider().getContents())) return;
                var prefix = Settings.of(f.getProject()).getState().ignoredUnusedPrefix;
                for (var report : graph.inspections(key, ProgressManager::checkCanceled)) {
                    if (rule != report.rule() || InspectionSuppressions.suppressed(syntax, report)) continue;
                    if ((rule == Rule.UNUSED_LOCAL || rule == Rule.UNUSED_PARAMETER) && !prefix.isEmpty() &&
                        report.end() - report.start() >= prefix.length() &&
                        syntax.source.startsWith(prefix, report.start()))
                        continue;
                    ProgressManager.checkCanceled();
                    var first = f.findElementAt(report.start());
                    var last = f.findElementAt(report.end() - 1);
                    if (first == null || last == null) continue;
                    var anchor = first == last ? first : PsiTreeUtil.findCommonParent(first, last);
                    if (anchor == null) continue;
                    var range = new TextRange(report.start(), report.end())
                                    .shiftLeft(anchor.getTextRange().getStartOffset());
                    holder.registerProblem(anchor, range, report.message(),
                        InspectionFixes.forFinding(f, context, report, onTheFly));
                }
            }
        };
    }
}
