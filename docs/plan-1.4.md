# GLSL Support 1.4 release plan

> **Historical draft.** The [GLSL Support release plan](release-plan.md) supersedes this breakdown. It assigns each stage its own release and makes `#include` support optional and off by default starting with 1.4.

**Proposed goal** — Help shader authors resolve problems at the caret and edit shared code without breaking another pipeline. A developer should be able to see which configuration failed, understand why, preview a repair and undo it as one change.

This plan starts from **1.3.1** (`0beba93`). Keep Windows x64, IntelliJ Platform 261+, Java 21 bytecode, the Java editing model and the bundled native compiler. Keep the existing project settings, pipeline selector, validation delay and on-save checks. All items below are proposed work.

## Recommended changes

| Priority | What the developer gets | Why it belongs here |
| --- | --- | --- |
| P0 | Rename, Inline and navigation respect pipeline macros, profile and stage. | An edit that compiles in the open configuration can break another one. |
| P0 | **Add include** imports a missing helper. A failed include shows its actual search paths. | The editor can currently suggest or create a header the compiler cannot find. |
| P0 | Each inspection has its own severity, suppression and relevant Alt+Enter actions. Compiler errors lead to the failing file and configuration. | Five checks currently share one profile entry. Only the missing-version inspection attaches a fix. |
| P1 | GLSL-specific warnings for invalid `clamp` and `smoothstep` arguments and accidental integer division. | These mistakes can pass validation and still change the rendered image. |
| P1 | Completion ranks compatible values, shows the right overload and offers to import missing helpers. | The current lookup can display and insert the wrong kind of symbol. |
| P1 | **Introduce Local Variable** complements Inline and Extract Function. | Give a meaningful name to one calculation without disturbing its evaluation order. |

P0 blocks release. Build P1 on the same context, type and edit checks. If capacity is tight, trim Introduce Local Variable first, then automatic include suggestions in completion. Keep the explicit **Add include** action.

### Workflow to demonstrate

1. Open a header used by the Day and Night pipelines. Run **Validate All**. Select **Night · Fragment** to see the failing token and the chain of active includes. Returning to Day restores the previous view without changing team settings.
2. Type `vec3 n = decodeNormal(sampled);`. With the helper missing, choose **Add #include "lighting/normal.glslh"**. The preview shows the header path and insertion point. If two headers qualify, show both paths and signatures.
3. At `smoothstep(1.0, 0.0, x)`, choose **Make fade descend**. Preview `(1.0 - smoothstep(0.0, 1.0, x))`. The alternative **Swap edges** gives an ascending fade. Neither choice is automatic.
4. Rename a shared helper. The preview includes a closed file used only by Night. Apply, validate both pipelines, then undo once. All touched files return to their original text.

### Ideas adapted from other editors

- Use [CLion inspection profiles](https://www.jetbrains.com/help/clion/customizing-profiles.html), [problem fixes](https://www.jetbrains.com/help/clion/resolving-problems.html) and [suppression](https://www.jetbrains.com/help/clion/disabling-and-enabling-inspections.html) as the model for severity, preview and selected batch fixes. Keep results in the IDE's Problems and inspection views.
- Adapt [CLion auto-import](https://www.jetbrains.com/help/clion/creating-imports.html) and [Introduce Variable](https://www.jetbrains.com/help/clion/extract-variable.html) to explicit GLSL types and the project's include order.
- [Shader Validator](https://github.com/antaalt/shader-validator) exposes dependencies for the active variant. Show the relevant branch of that tree from a diagnostic, using the existing Trace view.
- [GLSL Support for IntelliJ, plugin 6993](https://plugins.jetbrains.com/plugin/6993-glsl-support) calls out macro navigation, include roots and overloaded functions. [GLSL-VSCode-include](https://github.com/luis-herasme/GLSL-VSCode-include) uses scope and stage in completion and supports swizzles. Apply those ideas to the exact declaration, overload and vector width under the caret.

## Evidence from 1.3.1

Focused probes used the JAR and DLL from the [packaged release](../dist/GLSL-Support-OpenGL-Vulkan-1.3.1-windows-x86_64.zip), checked against [SHA256SUMS](../dist/SHA256SUMS). These exercised the language core and compiler directly. The IDE observations below come from source review.

| Reproduction | Observed result | Regression requirement |
| --- | --- | --- |
| Put a second read of `gain` under `#ifdef NIGHT` in the fixture below. | Both configurations compiled. Applying the Day-only core Inline or Rename edits left an undeclared `gain` in Night. | Cover all affected references or stop before writing. Exercise the real IDE actions with `NIGHT` supplied only by a pipeline. |
| Define `READ_GAIN` as `gain` and read the local only through `vec4(READ_GAIN)`. | glslang accepted it. The editor reported an unused local. | No unused warning or deletion where a macro can read the local. |
| Check `GL_core_profile`, `GL_compatibility_profile`, `GL_GOOGLE_include_directive` and the no-version OpenGL default `__VERSION__ == 110`. | Java marked tested branches inactive that glslang compiled. In 460 compatibility the DLL defined both profile macros. | Compare editor ranges with native TRACE for each fixture, including source and virtual versions. |
| Put `defs.glslh` beside the shader, outside configured roots. | Quoted inclusion compiled. Angle brackets failed. Completion and Create Missing Include can still use the sibling directory for both forms. | Every path offered must resolve to the displayed file using that delimiter. |
| Start an `if (false)` body with a newline. | The reported span started on whitespace. The IDE clips it to the first PSI leaf. | Highlight the executable statement, preserving comments and indentation. |

Use this vertex shader as the smallest cross-configuration test. Set `NIGHT=1` only on the Night pipeline. Leave it undefined in Day.

```glsl
#version 460 core
void main() {
    float gain = 1.0;
    gl_Position = vec4(gain);
#ifdef NIGHT
    gl_Position.x += gain;
#endif
}
```

## Inspections and Alt+Enter

Expose **eight independent inspections** under **Editor → Inspections → GLSL**. The first five replace the combined `GlslSupportAnalysis` entry. Defaults below apply to fresh profiles. Every rule gets a description, example, stable ID, severity control, **Suppress for this statement or directive** and **Edit inspection settings**. Suppression must leave compiler diagnostics visible.

| Rule and default | Actions offered | When to withhold an edit |
| --- | --- | --- |
| `GlslUnusedLocal` · weak warning | **Remove declaration** for a single unused local with no initializer or a proven pure initializer. **Keep call as statement** turns `float old = advance();` into `advance();` when discarding the return value is valid. | Check other configurations and macro uses. Leave multi-declarators, control headers, ambiguous references and attached comments intact. Never delete an effectful call. |
| `GlslShadowing` · weak warning | **Rename inner declaration** with conflict checks, **Go to hidden declaration** or **Find usages**. | Require a real hidden declaration in the enclosing scope. Exclude unrelated struct fields, separate functions and inactive alternatives. |
| `GlslDuplicateMacro` · weak warning | **Go to previous definition**, **Compare definitions** or **Remove repeated definition** for identical adjacent directives. | Respect `#undef`, includes, conditional branches and the order of definitions. Different replacements need an explicit decision. Preserve comments. |
| `GlslUnreachableCode` · weak warning | **Remove unreachable statements** after an unconditional exit or **Go to controlling condition** for a constant branch. | Require complete statements in the same block. Stop at labels, directives, comments or uncertain control flow. Keep the live `else` branch. |
| `GlslMissingVersion` · weak warning | **Add #version…** shows compatible choices for this root and target. **Configure variant version…** opens the override. | Skip headers, included fragments and virtual overrides. Avoid forcing `460 core` on ES, compatibility or unknown targets. |
| `GlslClampBounds` · warning | For `clamp(x, 1.0, 0.0)`, **Swap bounds** or **Open clamp reference**. | Warn only for a proven minimum greater than the maximum. Equal bounds are legal. |
| `GlslSmoothstepEdges` · warning | For descending edges offer **Swap edges** and **Make fade descend**. For equal edges offer **Use step for a hard cutoff** with a preview of the threshold behavior. | Equal edges cannot be repaired by swapping. Do not assume that the user meant a hard cutoff or a particular fade direction. |
| `GlslIntegerDivision` · weak warning | In `float w = 1 / 2;`, explain that the result is zero. Offer **Use floating-point division** → `1.0 / 2.0` or **Keep integer result explicitly** → `float(1 / 2)`. | Require positive, unsuffixed decimal literals without leading zeros, a nonzero remainder and a directly assigned scalar float. Skip explicit casts, intentional integer contexts and unsupported conversions. |

Limit the two built-in range checks to resolved scalar float built-ins with finite literal bounds whose ordering is certain at the effective precision. Skip custom overloads, vectors, macro-generated expressions and incomplete calls. The [GLSL built-in function rules](https://docs.vulkan.org/glsl/latest/chapters/builtinfunctions.html) specify different equality behavior for `clamp` and `smoothstep`. The [operator rules](https://docs.vulkan.org/glsl/latest/chapters/operators.html) determine the arithmetic type before assignment.

### Compiler errors and intentions

Attach repairs to the existing compiler diagnostic when it has a reliable token and matching source context. Never create a second red underline for the same fault. Keep the raw compiler message and log available.

| Situation | Choices and safeguards |
| --- | --- |
| Mixed vector selectors | For `vec2 v` and `v.xg`, offer **Use xy**, **Use rg** or **Use st**. All preserve component indices. For `v.xz`, show valid components without guessing a replacement. Never turn a repeated write destination into a different write. |
| Missing include or unknown helper | **Correct path**, **Create guarded header in…**, **Open include settings** or **Add include from…** for a matching exported helper. List searched directories in order. Reject cycles, overwrites and creation outside the selected writable project root. |
| Extension or entry point | Show the specific **Require GL_…** action only when catalog and active directives support it. Offer alternatives when multiple extensions apply. **Generate main** distinguishes a prototype from a body and is available only in a root shader. |
| Header or alternate-variant failure | **Open failing line**, **Inspect include chain** or **Switch to failing context**. Show the variant, pipeline, stage and root. Navigation alone must leave shared settings and workspace pins unchanged. If attribution is ambiguous, offer the candidates. |

Only the proven redundant, adjacent macro removal qualifies for batch cleanup initially. Preserve line numbers by leaving a blank line and revalidate each edit after earlier changes. All other source repairs require an individual choice. Use the IDE's [quick-fix preview](https://plugins.jetbrains.com/docs/intellij/code-intentions-preview.html) for local edits and a file-by-file diff for changes spanning files. One undo restores the whole operation, including a newly created header.

## Implementation order

### 1. Establish one interpretation of each shader · P0

- [ ] Add the failing fixtures above to [language-core tests](../language-core/src/test/java/com/glslsupport/lang) and [bridge tests](../native-bridge/src/test/java/com/glslsupport/bridge). Cover desktop core, compatibility, ES, Vulkan, nested headers, virtual versions and an unsaved edit. Compare Java branch selection with native TRACE. Treat unsupported expressions as uncertain for edits.
- [ ] Make `ShaderConfig`, `Conditions` and `PreprocessorTrace` agree on predefined macros. Centralize stage resolution in `PipelineContexts` and use it in `PipelinePanel` for draft display and duplicate checks. Preserve Auto during save. A `.vert` assigned a fragment variant must round-trip alongside a vertex shader without becoming a second vertex stage.
- [ ] Share ordered include candidates across `Workspace`, `ProjectAccess`, completion, diagnostics and file creation. Test duplicate basenames, quotes, angle brackets, missing directories and a newly created higher-priority file. Keep watched paths for missing candidates.

**Exit check** — Switching the active pipeline updates highlighting, navigation, completion and validation together. The same include resolves to the same physical file in Java and glslang.

### 2. Protect edits and locate failures · P0

- [ ] In [ShaderRename](../intellij-plugin/src/main/java/com/glslsupport/ide/ShaderRename.java) and `Actions`, enumerate affected standalone variants and configured pipeline bindings through [PipelineContexts](../intellij-plugin/src/main/java/com/glslsupport/ide/PipelineContexts.java). Deduplicate equivalent compilation inputs and physical edit ranges. Preserve the names of all affected contexts for the preview. Include closed files and unsaved headers.
- [ ] For Rename, Inline and Extract Function, block a conflicting binding, unresolved macro use or uncertain inactive reference with a reason and location. Use the same checks for inspection edits that remove or rename code. Recheck document versions, include dependencies and configuration after preview. Cancel stale edits before the first write.
- [ ] In [Diagnostics](../intellij-plugin/src/main/java/com/glslsupport/ide/Diagnostics.java) and `PipelineValidation`, retain context IDs, original file and range, related locations and compiler text as separate fields. Merge identical errors while preserving every affected context. Keep live checks on the selected context. Save still checks standalone variants and the selected pipeline stage. **Validate All** covers all configured pipelines.
- [ ] Resolve header errors through active include sites. Reuse `PreprocessorTrace.Site.callers` on demand in `TraceInspector`. If the same header occurs under `#if 0` and later in active code, navigate to the active occurrence. Offer the original header directly when the chain is incomplete.
- [ ] Filter type and implementation targets in `SymbolNavigation` by visibility and activity in the originating context. Switch between mutually exclusive definitions and verify that navigation follows the selected branch.

**Exit check** — Day and Night both compile after each supported edit. A conflicting fixture explains the conflict and changes zero files. A context switch during preview invalidates the edit.

### 3. Deliver the individual inspections · P0

- [ ] Extend [Editing.Finding](../language-core/src/main/java/com/glslsupport/lang/Editing.java) with a rule ID, exact range, related symbols and facts needed to construct fixes. Cache a single pass per file and effective context. Register separate [local inspection tools](https://plugins.jetbrains.com/docs/intellij/code-inspections.html) and descriptions in the plugin. Use the configured severity and highlight meaningful tokens across PSI leaves.
- [ ] Migrate an explicitly disabled or customized `GlslSupportAnalysis` profile to its five successors without overwriting newer preferences. Honor existing suppressions. Test fresh, disabled and custom-severity profiles, including project inspection runs.
- [ ] Deliver the first five rows and compiler actions above in `Inspections`, `Intentions` and `Diagnostics`. Replace the test that assumes a hard-coded version with explicit profile cases. Test both the presence and the absence of each action.
- [ ] Use the symbol index for **Add include**. Find headers reachable through the configured search order that are still missing from the shader. Show path and signature. Check that the proposed include resolves the call, respects guards and macro order, and fits after required version and extension directives. Withhold the edit when placement is uncertain.

**Exit check** — Disabling shadowing leaves unused locals enabled. Suppressing one occurrence leaves the next visible. The editor and **Inspect Code** agree on local findings for the same context. Missing native support leaves Java inspections usable.

### 4. Improve completion and add shader-specific checks · P1

- [ ] Return active, scoped candidates with declaration, owner, type, signature and origin from [Workspace](../language-core/src/main/java/com/glslsupport/lang/Workspace.java). Share them across `EditorFeatures`, `Calls` and `SymbolNavigation`. Rank exact matches first in assignments, returns and known argument positions. Keep basic suggestions when the expected type is unclear. Avoid parameter hints that depend on an ambiguous overload.
- [ ] Test an inactive `float shade()` and an active `vec3 shade`. Accepting the variable must insert `shade` without parentheses. Verify same-named struct fields, nested calls, user overloads and type or implementation navigation after a variant switch.
- [ ] Reuse **Add include** in completion. List unimported functions below in-scope candidates, label the header and insert the call and directive in one undoable operation only when that item is chosen.
- [ ] Implement the three numerical rules against this type information. Cover reversed, equal and correctly ordered bounds, intentional truncation, user functions, disabled branches and unsupported types. Compile the proposed replacements and verify the exact resulting expressions.
- [ ] Add **Introduce Local Variable** to Refactor through the standard IDE action. Begin with one selected, pure, typed expression inside a straight-line statement. For example, extract `uv * scale` to `vec2 scaledUv = uv * scale;` immediately above its use. Infer the full expression type from both operands. Preserve precision and suggest a conflict-free name. Refuse short-circuit operands, loop conditions, side effects, macro expansions and uncertain evaluation order.

**Exit check** — Run the demonstration from the start of this plan in CLion. Completion, parameter info, quick documentation and navigation identify the same symbol. Every offered repair has an expected diff, a negative test and an undo test.

### 5. Verify and package

- [ ] Extend [installed IDE tests](../intellij-plugin/src/ideTest/java/com/glslsupport/tests) in `EditorUpgrade`, `PipelineEditing` and `IdeSmoke`. Exercise real Alt+Enter actions, previews, cancellation, undo, batch cleanup and profile persistence. Test UTF-8 source with UTF-16 editor offsets, CRLF, repeated include sites, read-only files and a missing DLL.
- [ ] Keep compiler work and project scans off the UI thread. Run expensive cross-context checks on demand. A keystroke must not trigger project-wide revalidation. An on-demand trace must not run for every annotation.
- [ ] Compare five fresh JVM runs per version on the same machine using [ShaderBenchmark](../benchmarks/ShaderBenchmark.java). Investigate a sustained regression above 20% in median inspection time or completion p95 before shipping. Keep one recompilation per 64 requests after the fixture edit, and 128 unused locals out of 256. Measure changed inputs separately from cache hits.
- [ ] Follow [the release checklist](releasing.md). Run `.\gradlew.bat checkAll --continue` and the graphical CLion check. Verify the packaged ZIP on the supported IDE matrix, update the descriptor and change notes, and document inspection IDs, profile migration and examples in the settings guide.

**Baseline for comparison** — Three fresh OpenJDK 25 processes with `-Xmx512m` ran the checked-in benchmark against the 1.3.1 ZIP. The medians across runs were **22.4 µs** for warm completion p95, **0.459 ms** for warm inspection median and **129.288 ms** for source indexing. Each run recompiled **1 of 64** requests. These measure the core on this machine. Time the actual IDE popup separately.
