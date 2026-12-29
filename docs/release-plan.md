# GLSL Support release plan

Help shader authors work in JetBrains IDEs with the same confidence they expect from CLion's C++ tools. Start with consistent compiler and editor behavior, then build inspections, navigation, refactoring and C++ integration on that foundation.

**Each stage ships as its own release.** Finish one version before starting the next. Deliver a local Windows x64 beta for the developer to test. Wait for the developer to say **“make release”** for that version before preparing its stable distribution or pushing commits.

**From 1.4.0 onward, each stable release ships one universal ZIP.** GitHub and JetBrains Marketplace use the same installer. Windows x64 is the fully tested platform. Windows ARM64, Linux x64, Linux ARM64, macOS Intel and macOS Apple Silicon are experimental. Keep that label in the release notes and installation guide even when their command-line tests pass. Only build and distribute a native target if JetBrains provides a compatible IDE for that OS and CPU. Check the [official downloads](https://www.jetbrains.com/idea/download/other/) at every release.

**GLSL `#include` support is optional and off by default from 1.4 onward.** Developers enable it in project settings. The rule applies to every feature in this plan, including embedded shaders and previews.

## Release sequence

This is the proposed breakdown of the [original 1.4 draft](plan-1.4.md) and the subsequent feature suggestions. This document governs the new scope and order. The starting point is [1.3.1](../dist/GLSL-Support-OpenGL-Vulkan-1.3.1-windows-x86_64.zip), revision `0beba93`.

| Release | What ships | Proof required in addition to the common release checks |
| --- | --- | --- |
| 1.4.0 | Optional includes, consistent contexts, safe edits, macro hover and five experimental native targets | Test cross-pipeline edits on Windows x64. Check each experimental library in the universal installer without an IDE after approval. |
| 1.5.0 | Eight configurable inspections and compiler quick fixes | Preview, apply, suppress and undo fixes in real IDEs. |
| 1.6.0 | Type-aware completion and Introduce Local Variable | Completion, hints, docs and navigation agree on the selected symbol. |
| 1.7.0 | Preprocessed source and variant comparison | Verify expanded text against the compiler and navigate back to source. |
| 1.8.0 | Pipeline interfaces, resources and cross-stage navigation | Match declarations across stages and explain mismatches without guessing. |
| 1.9.0 | C++ and GLSL memory layout comparison in CLion | Compare known layouts with compiler measurements and shader reflection. |
| 1.10.0 | Embedded GLSL in C++ raw strings | Edit the shader and preserve every surrounding C++ character. |
| 1.11.0 | Control flow and data-flow inspections | Detect real uninitialized reads and missing writes without warning on valid paths. |
| 1.12.0 | Safe Delete and Change Signature | Update every proven reference in one undoable edit, or change nothing. |
| 1.13.0 | Live fragment shader preview | Check rendered pixels, stop a failed preview and keep the IDE responsive. |

Keep the IntelliJ Platform 261+ and Java 21 bytecode baseline. Preserve the local Java editor and native glslang and SPIRV-Tools compiler. Isolate CLion-only features so IntelliJ IDEA and PyCharm continue to load the common plugin.

## How each release advances

### Windows x64 beta

1. **Reproduce and implement.** Start from the last verified release. Implement the stage on Windows x64 first. Cover each reported defect with a failing case, plus normal operation, cancellation, error recovery and upgrade behavior. Keep expensive work off the UI thread and discard stale results.
2. **Test only Windows x64.** Use a beta version such as `1.5.0-beta.1`. Run the full [Windows x64 test matrix](#test-matrix-for-every-release) and the stage-specific tests. Fix failures, add regression coverage and repeat the affected checks and full suite. Keep experimental platform builds and tests out of this phase.
3. **Hand the beta to the developer.** Provide the local ZIP, checksum, test results and manual checklist. Keep it under `build/distributions`. For further fixes, increment the beta number, retest on Windows x64 and wait for feedback. Leave `dist`, stable metadata, commits, tags and remote repositories unchanged.

### After “make release”

4. **Check the experimental targets first.** Starting with 1.4.0, use the approved Windows code to prepare a versioned candidate on a release branch. Build and test the five ports to the extent possible using the [experimental platform checks](#experimental-platform-checks). Use command-line tools only. Do not install or run JetBrains IDEs on those platforms. Record what ran, what could only be inspected and what was unavailable.
5. **Fix and verify.** Resolve reproducible failures and rerun the relevant tests. Recheck shared changes on Windows x64. Missing hardware or toolchains are documented coverage gaps. They do not block a verified Windows x64 release. Do not distribute a known-broken binary or claim support was tested where no test ran.
6. **Prepare the stable distribution.** Finalize the version, change notes, migration guidance and platform status. Assemble the tested libraries with one plugin JAR. Run the full Windows x64 checks on the staged universal ZIP. Exercise that exact ZIP from the command line on each supported target.
7. **Distribute and push.** Follow [Testing and releasing](releasing.md). Keep one verified ZIP and checksum for the new version in `dist`, commit and push the release changes, then publish that ZIP and its `SHA256SUMS` file. Verify the downloaded hash and record the source revision, test reports and remaining experimental gaps.
8. **Close the stage.** Record the release date and results before starting the next stage. Apply the same beta and approval process to subsequent minor and patch releases. Approval applies to one version.

## 1.4.0 — Optional includes, reliable editing and universal installer

Version 1.4.0 shipped on 30 December 2026 after the [Windows x64 beta](beta-1.4.md) and developer approval. The universal installer includes native libraries for five additional platforms. See the [release record](release-1.4.0.md) for results and limitations. The next stage is 1.5.0, starting with a Windows x64 beta.

### Project setting

Add **Enable GLSL #include support** under **Settings → Languages & Frameworks → GLSL Support → Includes**. Default the checkbox to unchecked. Keep the directory list visible and disabled until the developer opts in. Explain that the feature lets the plugin resolve headers during editing and compilation.

The setting is a project-wide `includesEnabled` boolean in `.idea/glslSupport.xml`, separate from the ordered `includes` list. For example, a project that opts in stores this entry inside its existing `GlslSupport` component.

```xml
<option name="includesEnabled" value="true" />
```

| Scenario | Expected behavior |
| --- | --- |
| New project, missing flag, upgrade from 1.3.1 or import from GLSL Analyzer | Start off. Preserve existing directories, variants and pipeline definitions. Explain the change and provide a link to settings. |
| Off, with an active `#include "common.glslh"` | Keep the source and directive highlighting. Explain that includes are disabled and offer **Open Include Settings**. Do not resolve the path, import symbols, or silently compile as if the directive had succeeded. |
| Off, with a comment or inactive directive | Stay quiet. Keep ordinary preprocessing, macro navigation, non-include trace events, stage linking and standalone header editing available. |
| On, with `#include "common.glslh"` | Search beside the including file, then the configured roots in order. Use unsaved editor contents where available. |
| On, with `#include <common.glslh>` | Search configured roots only. Show the selected file and search order. Preserve source-level extension restrictions. |
| Apply, cancel or reopen | Apply takes effect immediately in this project. Cancel discards pending changes. Reopening restores the saved setting. Turning it off keeps paths available for later reuse. |

**Why a switch is necessary.** [The native compiler](../native/src/compiler.cpp) injects the include extension only for projects that opt in. [ProjectAccess](../intellij-plugin/src/main/java/com/glslsupport/ide/ProjectAccess.java) and [Workspace](../language-core/src/main/java/com/glslsupport/lang/Workspace.java) can find quoted headers beside the shader when there are no search roots. Clearing the list alone would leave this behavior in place.

- [x] Wire the flag through `Settings`, `SettingsUI`, migration, context snapshots, dependency discovery and every compiler request. Include the flag in cache identity. Version the [native request](../native/include/glsl_support.h) and [Java bridge](../native-bridge/src/main/java/com/glslsupport/bridge/NativeCompiler.java) together. Reject incompatible DLLs with a useful message.
- [x] When off, skip include discovery, missing-path watches, header snapshots and both native include callbacks. Omit the automatic extension directive and retain unrelated macro definitions. Neither a source `#extension` nor a compiler capability macro grants access to headers.
- [x] When off, disable include completion, navigation, imports, creation, path fixes and the `inc` template. Keep one actionable diagnostic per active problem. Preserve the raw compiler log. Avoid secondary missing-file warnings or unsafe edits based on incomplete resolution.
- [x] On a toggle, invalidate cached results, dependency owners and pending requests. Refresh diagnostics, trace, layout, pipeline results and SPIR-V. Block export of stale output. Suspend header context pins while disabled and restore still-valid ones on re-enable.
- [x] When on, share the same candidate order between the editor, compiler and fixes. Use active include sites to locate errors, even when the same header appears first under `#if 0`. Retain a link to the exact header and its include chain.

### Context, navigation and refactoring fixes

- [x] Align `ShaderConfig`, `Conditions` and `PreprocessorTrace` with the bundled compiler for source and virtual versions, desktop profiles, ES, Vulkan and predefined macros. Treat uncertain branches conservatively. Use one stage resolver for the pipeline editor, saved settings and validation. Preserve Auto on save.
- [x] Keep the source range, root, variant ID, pipeline, stage and related locations in [Diagnostics](../intellij-plugin/src/main/java/com/glslsupport/ide/Diagnostics.java). Merge duplicate messages while retaining every affected context. Offer **Open failing line**, **Inspect include chain** when enabled, and **Switch to failing context**. Navigation alone preserves shared settings and local pins.
- [x] Live validation uses the selected context. Save checks standalone variants and the selected pipeline stage. **Validate All** links all configured pipelines. Filter declaration, type and implementation targets by active branch in the originating context.
- [x] Make [Rename](../intellij-plugin/src/main/java/com/glslsupport/ide/ShaderRename.java), Inline and Extract Function check all affected file variants and pipeline bindings through [PipelineContexts](../intellij-plugin/src/main/java/com/glslsupport/ide/PipelineContexts.java). Include closed files and unsaved inputs. Deduplicate physical edits. Block ambiguous bindings, unsafe macro references or uncertain evaluation order with a reason and a location.
- [x] Preview all touched files. Recheck document, settings, context and dependency revisions before writing. Cancel a stale or partially writable operation without making changes. Apply as one undoable command. Reuse these checks for later fixes and refactorings.

### Release tests

Use this fixture with `NIGHT=1` supplied only by the Night pipeline. Leave it undefined in Day. The 1.3.1 core probes showed that applying Day-only Inline or Rename edits could leave Night with an undeclared `gain`.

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

- [x] Compile and link both configurations before and after each supported edit. Check exact preview, undo and redo. A conflicting binding or a configuration change during preview must leave all files untouched.
- [x] Reproduce the guarded-header Rename on a copy of the engine shaders. Verify the edited identifiers, link every saved pipeline and undo once. Check Inline and Extract Function on the skybox shader and macro hover after switching pipelines. See the [beta results](beta-1.4.md#windows-x64-verification).
- [x] Run off → on → off → on without restarting, with two projects open. Test empty and populated roots, a sibling header, duplicate basenames, unsaved nested headers, cycles, missing files, explicit source extensions, commented and inactive directives.
- [x] Exercise CHECK, LINK, TRACE, LAYOUT and SPIRV. With includes off, verify zero header lookups and no stale symbols or exports. With includes on, prove the right file was used. Re-enable existing include fixtures and the include benchmark explicitly.
- [x] Compare Java active ranges with native TRACE for `GL_core_profile`, `GL_compatibility_profile`, `GL_ES`, `VULKAN`, `GL_GOOGLE_include_directive` and the OpenGL no-version default. Verify a `.vert` assigned a fragment variant survives a settings round trip alongside a vertex shader.

### Native platform support

The plugin chooses a library using the IDE JVM’s OS and architecture. A single ZIP contains all supported binaries, the shared Java code and one set of notices. Keep the shared descriptor free of platform restrictions.

| Target | Status | Native library | When to test |
| --- | --- | --- | --- |
| Windows x64 | Fully tested | `glsl_support.dll` | Every beta and stable release, including installed IDEs |
| Windows ARM64 | Experimental | `glsl_support.dll` | After release approval, command line only |
| Linux x64 | Experimental | `libglsl_support.so` | After release approval, command line only |
| Linux ARM64 | Experimental | `libglsl_support.so` | After release approval, command line only |
| macOS Intel (x86_64) | Experimental | `libglsl_support.dylib` | After release approval, command line only |
| macOS Apple Silicon (ARM64) | Experimental | `libglsl_support.dylib` | After release approval, command line only |

### Native loader and packaging

- [x] Keep the 1.3.1 Windows x64 native path. Publish one `GLSL-Support-OpenGL-Vulkan-<version>.zip` per stable release. Select the JVM platform in [NativeCompiler](../native-bridge/src/main/java/com/glslsupport/bridge/NativeCompiler.java).
- [x] Keep one [C ABI](../native/include/glsl_support.h), JNI interface, compiler revision and shader fixture set. Preserve opt-in includes, stage settings and pipeline macros across upgrades.
- [x] Test Windows x64 loading, targeted diagnostics for an unavailable or incompatible library, clean installation, upgrade, restart and the complete Windows suite. Deliver the local beta and wait for **“make release”** before building or testing any other target.

### Experimental platform checks

Repeat these checks after release approval for 1.4.0 and every subsequent version. Windows x64 is the only target for installed IDE tests. Use available native tools, cross-compilers, WSL or existing authorized runners. Record which environment produced each result. Run [check-ide-targets.py](../scripts/check-ide-targets.py) against the JetBrains release catalog before starting. Omit targets without a matching IDE build for the supported platform baseline.

- [x] **Build each available target.** Adapt [CMake](../native/CMakeLists.txt), JNI headers and library exports to the target. Keep separate build directories. Use matching OS and CPU headers, library paths and filenames in [packaging](../scripts/native_package.py) and [archive validation](../scripts/check-distribution.py). Check the full set of libraries and reject partial archives.
- [x] **Select the right native library.** Match the architecture of the running JVM, including x64 and ARM64 aliases. Check that a missing library, wrong architecture or mismatched ABI reports the requested platform and keeps language editing available. Never load a different target as a fallback.
- [x] **Inspect every binary produced.** Verify the PE, ELF or Mach-O format, architecture, exported entry points, runtime dependencies, notices, plugin descriptor and SHA-256. Record any macOS signing or loading limitations. A cross-build or binary inspection alone provides no runtime result.
- [x] **Run what the environment supports.** Where execution is possible, run the native tests and a standalone JVM test against the packaged library. Exercise shader checks, linking, tracing, layout and SPIR-V generation with valid and invalid shaders, include toggles, Unicode paths, and LF and CRLF input. Use Linux x64 under WSL when available. Skip all in-IDE tests on experimental targets.
- [x] **Record one result per platform.** State whether the binary was built, inspected, loaded and exercised. Give the reason for each missing check, distinguish emulated runs from native runs, and record the universal archive checksum. Remove unsupported targets from the build and verification matrix before packaging. Keep the five ports labeled experimental.

## 1.5.0 — Inspections and Alt+Enter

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

### Compiler quick fixes and intentions

Attach repairs to the existing compiler diagnostic when it has a reliable token and matching source context. Never create a second red underline for the same fault. Keep the raw compiler message and log available.

| Situation | Choices and safeguards |
| --- | --- |
| Mixed vector selectors | For `vec2 v` and `v.xg`, offer **Use xy**, **Use rg** or **Use st**. All preserve component indices. For `v.xz`, show valid components without guessing a replacement. Never turn a repeated write destination into a different write. |
| Missing include or unknown helper with includes enabled | **Correct path**, **Create guarded header in…**, **Open include settings** or **Add include from…** for a matching helper in a reachable header. List searched directories in order. Reject cycles, overwrites and creation outside the chosen writable root. |
| Extension or entry point | Show the specific **Require GL_…** action only when catalog and active directives support it. Never offer an extension to bypass disabled includes. Offer alternatives when multiple extensions apply. **Generate main** distinguishes a prototype from a body and is available only in a root shader. |
| Header or alternate-variant failure | **Open failing line**, **Inspect include chain** when enabled or **Switch to failing context**. Show the variant, pipeline, stage and root. Navigation alone must leave shared settings and workspace pins unchanged. If attribution is ambiguous, offer the candidates. |

Only the proven redundant, adjacent macro removal qualifies for batch cleanup initially. Preserve line numbers by leaving a blank line and revalidate each edit after earlier changes. All other source repairs require an individual choice. Use the IDE's [quick-fix preview](https://plugins.jetbrains.com/docs/intellij/code-intentions-preview.html) for local edits and a file-by-file diff for changes spanning files. One undo restores the whole operation, including a newly created header.

### Implementation and release tests

- [ ] Extend [Editing.Finding](../language-core/src/main/java/com/glslsupport/lang/Editing.java) with stable IDs, source ranges, related declarations and evidence for fixes. Share one inspection pass per revision and context. Register [individual IDE inspections](https://plugins.jetbrains.com/docs/intellij/code-inspections.html) with descriptions. Preserve customized severities, disabled profiles and existing suppressions during migration.
- [ ] For **Add include**, show eligible paths and signatures from the symbol index. Check the chosen header resolves the call. Respect guards, version and extension directives, macro order and include groups. Withhold changes if insertion is ambiguous. With support off, no import or path repair should appear.
- [ ] Test every rule with positive, negative and incomplete input. Verify exact highlight, available actions, preview, cancel, apply, undo, redo and repeat invocation. Compile each intended repair. Disable one rule, suppress a single occurrence of another, restart and compare editor results with **Inspect Code**.
- [ ] Verify that `#define READ_GAIN gain` followed by a use of `READ_GAIN` protects the local. Highlight executable code after `if (false)` even if the body starts with a newline. Preserve side effects, comments and the live `else` branch.
- [ ] Check both fade directions, equal bounds, overloaded functions and `010 / 3`. Ensure legacy, ES and virtual versions never receive an unconditional `460 core` fix. Test swizzles as reads and writes. Verify the same error under two variants has one message with two contexts.

## 1.6.0 — Completion and Introduce Local Variable

- [ ] Give `EditorFeatures`, `Calls` and `SymbolNavigation` the same candidates with type, owner, signature, scope, stage and origin. Rank exact matches in assignments, returns and known argument positions. Keep ordinary suggestions for incomplete expressions. Show parameter names only when a reliable overload is known.
- [ ] When includes are enabled, list importable helpers below visible functions. Show the header and signature. Selecting one inserts the call and the verified include in one undoable operation. Reuse the explicit 1.5 action.
- [ ] Add **Introduce Local Variable** to the standard Refactor action. Extract one pure expression into an explicitly typed local immediately before its use. For `vec2 uv` and `float scale`, offer `vec2 scaledUv = uv * scale;`. Infer the whole expression, preserve precision and suggest a collision-free name.

**Release tests.** An inactive `float shade()` must not add parentheses when completing the active `vec3 shade`. Check same-named fields, nested calls, partial arguments, vector widths and output parameters. Verify hints, quick documentation and navigation agree. Refuse extraction from conditional evaluation, loop headers, writable arguments, macros or calls with side effects. Test both include modes and measure actual popup latency.

## 1.7.0 — Preprocessed shader source

- [ ] Add **Show Preprocessed GLSL** beside Trace in GLSL Inspector. Ask glslang for expanded text using the same stage, target, virtual version, ordered macros and allowed unsaved inputs. Preserve the existing trace of directives and branch decisions.
- [ ] Show a read-only view with an optional side-by-side variant diff. Retain a source map for known origins. Jump to a source line, macro invocation or definition where supported. Label generated or ambiguous text. Mark partial or stale output and show compiler errors.
- [ ] Extend the bridge and native operation together. Keep existing operation IDs stable. Reuse one tab per shader, cancel obsolete work and keep expansion on demand.

**Release tests.** Compare the output with a reference run of the pinned compiler under matching inputs. Cover nested and function-like macros, token pasting, repeated headers, `#line`, Unicode, CRLF, invalid source and a mid-request variant change. With includes off, test expansion of local macros and an active include failure without reading the header.

## 1.8.0 — Pipeline interfaces and cross-stage navigation

- [ ] Add a read-only **Pipeline Interfaces** view for the selected named pipeline. Show stage inputs and outputs, blocks, descriptor sets, bindings and resource types where available. Read typed compiler reflection and keep glslang as the authority on link failures.
- [ ] Add gutter navigation in both directions between stage inputs and outputs. Start with vertex to fragment, matching explicit locations and components or valid name-based links for the target. Show both sides of a mismatch. List candidates when uncertain and label unsupported stage pairs.
- [ ] Refresh after a stage, variant, target or permitted dependency changes. Keep the original validation log and mark stale rows. Avoid automatic edits to interface locations or bindings.

**Release tests.** Include different names at the same location, same names at conflicting locations, missing producers, arrays, blocks, overlapping components and incompatible types. Check OpenGL and Vulkan separately. Verify compute resources without a fictitious next stage. Confirm the selected variant and unsaved changes determine both navigation targets.

## 1.9.0 — C++ and GLSL layout comparison

- [ ] In CLion, let the developer pair a C++ record with a GLSL uniform block, storage block or push constant block. Reuse **Show GLSL Block Layout**. Isolate C++ integration behind an optional adapter.
- [ ] Verify access to trustworthy layout facts for the active C++ build configuration first. Use compiler measurements or explicitly imported compiler reports when editor data is insufficient. Show the target, build profile and evidence source. Label unknown size, alignment or offsets.
- [ ] Compare member offsets, sizes, alignment, padding, array stride, matrix stride and order where known. Jump to either declaration and show the first difference. Keep suggested padding changes read-only. For runtime arrays compare the known prefix and stride.

**Release tests.** Cross-check standard-layout C++ fixtures using `sizeof`, `alignof` and `offsetof` against compiler results and GLSL reflection. Include `vec3` padding, packed records, nested arrays, row-major matrices, `std140`, `std430`, target changes and driver-dependent layouts. Unsupported records or stale reports must never produce a false match. Verify loading without CLion.

## 1.10.0 — GLSL in C++ raw strings

- [ ] Add explicit GLSL injection for a single C++ raw string in CLion. Let the developer select the shader stage and target. Keep ordinary strings untouched.
- [ ] Reuse highlighting, completion, diagnostics and safe quick fixes. Translate shader ranges back to the C++ document. With includes enabled, use the containing source directory for quoted paths and the configured search order thereafter.
- [ ] Limit writes to the literal body. Refuse a replacement that would terminate the literal or cross host boundaries. Leave concatenated, generated or ambiguous strings unchanged.

**Release tests.** Cover custom delimiters, multiple literals, UTF-8 and UTF-16 offsets, CRLF, edits before the string, unsaved hosts, raw-string terminators and both include modes. Verify preview, undo and redo preserve all surrounding C++ text. Compile the host and extracted shader fixtures and confirm other IDEs load without C++ dependencies.

## 1.11.0 — Control flow and data-flow inspections

- [ ] Build a per-function model of branches, loops, early exits, parameter directions and reads and writes to individual vector components. Analyze the active configuration. Track unknown effects conservatively and reuse results between edits.
- [ ] Expose independent inspections using the 1.5 controls. Show the path that led to each warning. Check every proposed edit across the affected configurations before changing source.

| Finding | Alt+Enter choices | Guard |
| --- | --- | --- |
| Read before assignment | Show the path, navigate to the declaration or introduce a user-chosen initializer. | Avoid guessing values or treating a partially written vector as fully initialized. |
| Missing output assignment | Show the uncovered return path or navigate to the output. | Distinguish ordinary returns from discard. Check only required writes for the current contract. |
| Dead store | Remove a redundant store or preserve an effectful call as a statement. | Require a proven overwrite before any read. Exclude external storage, atomics and ambiguous aliases. |
| Suspicious control flow | Explain a proven constant condition or preview keeping the reachable branch. | Preserve side effects, loop behavior and scope. Merge with existing unreachable-code reports. |

**Release tests.** Cover branch joins, zero-trip loops, switch fallthrough, short-circuiting, early returns, partial swizzles, `out` and `inout`, macros and unknown callees. Include paired valid and invalid examples for every rule. Verify behavior after a context switch and measure analysis time on large functions.

## 1.12.0 — Safe Delete and Change Signature

- [ ] Link prototypes, definitions, overloads and call sites by resolved identity. Reuse 1.4's cross-context checks, 1.6's type information and 1.11's effect analysis. Show affected files and conflicts before applying.
- [ ] Deliver **Safe Delete** for project-private helpers, types and declarations. Show surviving references or remove an unused symbol. Protect entry points, stage interfaces, host-visible resources, generated names and unresolved external references.
- [ ] Deliver **Change Signature** for resolved user functions. Preview the prototype, definition and all calls. Require explicit expressions for added arguments. Refuse changes that alter overload resolution, reorder effects, discard required work or break output-argument rules.

**Release tests.** Include closed files, same-named overloads, shared prototypes, pipeline-only users, disabled includes, unsaved headers, read-only sources, cancellation and stale previews. Verify a rejected operation writes nothing. For accepted edits, compare every file, recompile and relink affected configurations, then undo and redo once.

## 1.13.0 — Live fragment shader preview

- [ ] Offer an explicit **Run Preview** and **Stop** in GLSL Inspector. Start with one OpenGL fragment shader, a supplied fullscreen vertex stage, bounded render size, simple uniforms and user-selected textures. Show unsupported targets and resources clearly.
- [ ] Run rendering in a separate local helper. Refresh only during an active preview session. Pass the selected snapshot and respect the include setting. Show errors against source and label the last valid frame when inputs change.
- [ ] Cap work, handle timeouts and stop the helper when the preview or project closes. A missing device, driver error or helper failure must leave editing, validation and export usable.

**Release tests.** Compare known solid colors, gradients and texture samples with documented pixel tolerances. Test uniform edits, rapid recompilation, resize, stop and restart, device loss, unsupported Vulkan input, driver errors, timeout and repeated project closure. Run on representative integrated and discrete GPUs. Check process and GPU resource cleanup and confirm no rendering starts merely by opening a project.

## Test matrix for every release

This full matrix applies to **Windows x64** for every beta and stable release. The [experimental platform checks](#experimental-platform-checks) apply to the other five targets only after release approval. Keep all earlier Windows regression cases in the [Gradle tasks](../build.gradle). Run the extra graphical CLion check after the headless tests close. Record the actual products and builds tested, since [host discovery](../scripts/hosts.ps1) can skip absent installations.

```powershell
.\gradlew.bat checkAll --continue
.\scripts\ide-test.ps1 -IdeHome '<CLion installation>' -DocsWindow
```

| Layer | Required evidence |
| --- | --- |
| [Language core](../language-core/src/test/java/com/glslsupport/lang) | Deterministic fixtures with source, expected ranges, candidate ordering, fixes and reasons for refusing unsafe edits. Include incomplete code, malformed directives, deep nesting and reproducible randomized edits. |
| [Native compiler](../native/tests) and [JNI bridge](../native-bridge/src/test/java/com/glslsupport/bridge) | Check OpenGL core, compatibility, ES and supported Vulkan targets. Exercise all operations and representative stages. Test ABI mismatches, unavailable DLL, concurrent requests, cancellation, repeated compilation, cache invalidation and memory ownership. |
| [Installed plugin](../intellij-plugin/src/ideTest/java/com/glslsupport/tests) | Clean install, upgrade from the preceding release, legacy configuration and restart. Cover the baseline IDEA 2026.1 host, IDEA 2026.3, PyCharm and CLion. Test real actions in `EditorUpgrade`, `PipelineEditing` and `IdeSmoke`, plus the graphical CLion workflow. |
| Project isolation and source integrity | Off and on in separate projects. Test toggles during analysis and preview, active and inactive branches, saved and unsaved files, paths with spaces, non-ASCII identifiers in paths, UTF-16 ranges, CRLF and LF. Check exact before-and-after text, one undo, redo and no partial writes. |
| Reliability and performance | Compare five fresh JVM runs with the last shipped version on the same machine. Track completion p95, inspection median, indexing, single-header recompilation, peak memory and UI responsiveness. Investigate sustained regressions above 20% before closing the release. Test changed inputs separately from cache hits. |
| Package and compatibility | Pass distribution checks, native loading, Plugin Verifier, Khronos integrity and offline rendering. Check IDE logs for unexpected errors. Verify version, notices, change notes, documentation, hash and the final installed artifact. |

**Performance reference.** Three OpenJDK 25 runs of [ShaderBenchmark](../benchmarks/ShaderBenchmark.java) against 1.3.1 with `-Xmx512m` gave median results of 22.4 µs for completion p95, 0.459 ms for inspection time and 129.288 ms for indexing. These measure the language core on one machine. Measure the IDE separately. Keep the 128 unused locals out of 256 assertion scoped to that rule. With includes enabled, the 64-request fixture must recompile exactly one affected shader. With includes disabled, a header edit must invalidate no dependent roots.

### Release record

Keep one record per version alongside the [release reports](releasing.md). A patch gets its own record and links to the failed scenario that prompted it.

| Record | What to capture |
| --- | --- |
| Candidate | Version, source revision, ZIP, SHA-256, platform and build environment |
| Developer approval | Windows x64 beta tested, feedback addressed and explicit “make release” instruction for this version |
| Experimental platforms from 1.4.0 | One row per OS and CPU, build and inspection results, runtime environment, commands, limitations and the shared installer checksum. In-IDE testing is out of scope. |
| Coverage | Exact test hosts, commands, fixtures, pass and fail counts, skips, benchmark comparison and report links |
| Fixes | Reproduction, cause, correction, regression test, focused retest and final full-suite result |
| Release | Distribution location, verified download hash, clean install, upgrade result, closure date and next stage |

## Design references

- Use [CLion inspection profiles](https://www.jetbrains.com/help/clion/customizing-profiles.html), [problem fixes](https://www.jetbrains.com/help/clion/resolving-problems.html) and [suppression](https://www.jetbrains.com/help/clion/disabling-and-enabling-inspections.html) as the model for severity, preview and selected batch fixes. Keep results in the IDE's Problems and inspection views.
- Adapt [CLion auto-import](https://www.jetbrains.com/help/clion/creating-imports.html) and [Introduce Variable](https://www.jetbrains.com/help/clion/extract-variable.html) to explicit GLSL types and the project's include order.
- [Shader Validator](https://github.com/antaalt/shader-validator) exposes dependencies for the active variant. Show the relevant branch of that tree from a diagnostic, using the existing Trace view.
- [GLSL Support for IntelliJ, plugin 6993](https://plugins.jetbrains.com/plugin/6993-glsl-support) calls out macro navigation, include roots and overloaded functions. [GLSL-VSCode-include](https://github.com/luis-herasme/GLSL-VSCode-include) uses scope and stage in completion and supports swizzles. Apply those ideas to the exact declaration, overload and vector width under the caret.
