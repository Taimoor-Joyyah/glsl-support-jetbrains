# GLSL Support 1.6 · Desktop Core and OpenGL ES

**Release goal.** Open a shader and see the language, available functions and valid edits for its actual target. Change the target and see every editor feature and compiler request agree, including for a shared header open in two pipelines. Ship after [1.5 inspections](plan-1.5.md), before [1.7 completion](release-plan.md#170--completion-and-introduce-local-variable).

## Supported languages

| API | Language directives | Core stages added at this level |
| --- | --- | --- |
| OpenGL 3.3 Core | `#version 330 core` | Vertex, fragment, geometry |
| OpenGL 4.0–4.2 Core | `400 core`, `410 core`, `420 core` | Tessellation control and evaluation from 400 |
| OpenGL 4.3–4.6 Core | `430 core`, `440 core`, `450 core`, `460 core` | Compute from 430 |
| OpenGL ES 3.0 | `#version 300 es` | Vertex, fragment |
| OpenGL ES 3.1 | `#version 310 es` | Compute |
| OpenGL ES 3.2 | `#version 320 es` | Geometry and tessellation control and evaluation |

These eleven targets are required. Follow the [desktop specifications](https://registry.khronos.org/OpenGL/index_gl.php) and [ES specifications](https://registry.khronos.org/OpenGL/index_es.php). Extensions can add capabilities. Keep existing Vulkan 1.0–1.4 targets, SPIR-V environments and extension stages working. Keep compiler support for existing out-of-scope sources. Label them accurately and avoid inventing a Core equivalent. No desktop 3.2 or older, Compatibility profiles, ES 2.0, WebGL validation, automated porting or simultaneous portability analysis in this release.

## What a developer should see

- **Project and directory defaults.** Under GLSL Support → Targets, offer Auto, OpenGL Core, OpenGL ES and the existing Vulkan targets. Use a family-specific list of valid versions. Allow directory or file overrides for mixed desktop and mobile projects. Preserve existing project choices, include opt-in, variant IDs, pipeline definitions and user pins.
- **Visible context.** Show e.g. “OpenGL ES 3.1 · 310 es · Compute” in the shader context widget. Identify the source of the version, the selected root and any virtual override. Provide actions to open the controlling directive or setting and reset a virtual override. Never silently rewrite the source.
- **Completion and help.** In 330 Core, omit `bitfieldExtract` unless a supported extension supplies it. Explain its minimum version or extension when the developer types the name. Under 300 es, omit `dFdxFine`. In 460 Core fragment shaders expose the matching signature. Preserve navigation to a user-defined function of the same name.
- **Creating shaders.** Offer legal stage templates for the selected target. Generate an appropriate version, ES precision declarations where required, legal outputs and stage layouts. Keep existing custom templates. An ES 3.0 compute request explains the minimum ES version, without silently upgrading the project.
- **Inspections and Alt+Enter.** Respect the 1.5 inspection profile and suppression. Explain unavailable identifiers, invalid qualifiers, unsupported stages, missing fragment precision and mismatched directives using the compiler diagnostic where present. Offer explicit previewable choices only when supported. Preserve the original log.

## Resolution contract

1. Resolve the existing pipeline binding, variant, most specific file or folder rule and project default. Treat Vulkan target version and GLSL source version as separate dimensions. OpenGL ES source validation uses glslang's ES parsing rules. Do not introduce an ES SPIR-V target by reusing desktop export.
2. An explicit virtual version overrides the root for that context only. Otherwise honor the legal source directive, including an omitted desktop Core qualifier. Validate a conflicting configured target separately and show both values. Do not infer desktop GLSL 3.00 from `300 es`. Reject invalid new family/version combinations in settings and preserve malformed existing text while typing.
3. With no directive, a deliberately configured fallback may supply a visible virtual version to both the editor and compiler. Auto retains the existing compiler behavior. Show missing-version assistance without guessing 460 or silently inserting a directive. Preserve BOM, license, comments and line endings. Respect the ES requirement for directive placement.
4. Included files inherit the translation unit's version, macros, stage and effective extensions at the inclusion site. Handle repeated inclusions and conflicting contexts. Standalone headers without a known root have incomplete information. Avoid categorical advice there.
5. Track `#extension` in preprocessing order across active branches, including `all`, `enable`, `require`, `warn`, `disable`, core promotion and vendor alternatives. A compiler-advertised extension macro does not by itself enable the feature. Never enable `#include` through a quick fix when support is off.

## glslang requirements

Add **Editor → Inspections → GLSL → glslang requirements** in 1.6. Enable the following four inspections by default at **Warning**. Each gets a stable ID, its own scope and severity, a description with a passing counterexample and statement-level suppression. Use only requirements reproduced by the bundled compiler for the effective target and operation. A shader can be valid for normal OpenGL compilation and still need edits for SPIR-V export. Avoid predictions about individual graphics drivers.

| Rule and action | OpenGL validation | OpenGL SPIR-V export | Vulkan 1.0–1.4 validation and export |
| --- | --- | --- | --- |
| `GlslGlslangIoLocation` — choose a free interface location | Quiet | Require location for eligible user inputs and outputs | Require location for eligible user inputs and outputs |
| `GlslGlslangBinding` — choose a binding in the correct namespace | Quiet | Uniform and storage blocks. A sampled texture alone needs no binding in the tested case. | Uniform and storage blocks, sampled textures and other separately proven opaque resources |
| `GlslGlslangUniformLocation` — choose a free uniform location | Quiet | Non-opaque default-block uniforms | Quiet. Apply the block rule instead. |
| `GlslGlslangUniformBlock` — move a compatible uniform to a block with explicit confirmation | Quiet | Quiet | Non-opaque uniforms outside blocks, including ones with an explicit location |

The [compiler matrix](../native-bridge/src/test/java/com/glslsupport/bridge/GlslangRequirementsTest.java) pins 14 declarations × six targets × two operations in a 450 Core fragment shader. It checks the source line and reason on failures and compiles corrected forms. See Khronos' glslang [interface checks](https://github.com/KhronosGroup/glslang/blob/main/glslang/MachineIndependent/ParseHelper.cpp#L8110-L8133) and [resource checks](https://github.com/KhronosGroup/glslang/blob/main/glslang/MachineIndependent/ParseHelper.cpp#L8324-L8342). Treat these examples as the initial evidence. Add a paired failing and passing native fixture before extending a rule to another shape, stage, profile, extension or operation. Repeat the matrix when upgrading glslang.

### Diagnostic ownership

1. Resolve the root, active pipeline stage, language, extensions, overrides and intended operation. For ordinary OpenGL projects offer **Check OpenGL SPIR-V export requirements** in Targets. Default to normal validation until export is selected or explicitly requested. Label an export-only warning “OpenGL SPIR-V export requires …”. Skip ineligible versions and unsupported operations. Never require a blanket `layout` on all desktop or ES sources.
2. When compiler diagnostics are disabled or unavailable, use the shared inspection pass to show the warning immediately for a proven violation. Do not invoke native compilation just to classify the warning. For example, under Vulkan flag the identifier in `out vec4 color;` and offer **Add output location…**.
3. When compiler diagnostics are enabled, attach the same explanation, related declarations and repair actions to the matching compiler error. Preserve the raw log, original severity and navigation. Match by current snapshot, root, stage, target, operation, source range and rule. Replace any fallback atomically, retire stale results and avoid flicker while checking edits. A successful diagnostic pass wins for its exact operation. A successful OpenGL CHECK cannot clear an independently requested export warning.
4. Suppression or disabling the inspection only affects the local warning. Keep errors and their fixes available. Debounce and invalidate on unsaved edits, include changes, target or variant switches, compiler availability and profile changes. No warnings for inactive code, uncertain macro expansion, unresolved shared-header contexts, built-in declarations or inherited layouts already satisfying the compiler.

### Safe edits and checks

- Merge into an existing qualifier, preserving comments, other keys, precision and line endings. For `layout(flat)` or another malformed list, avoid rewriting until the declaration is understood. Distinguish block, member and default layouts, explicit values, macros and implicit assignments. Never replace an existing binding or location to silence a different diagnostic.
- Show the occupied locations and bindings for the actual namespace, stage direction, descriptor set and pipeline. Count array and matrix spans, doubles, components and dual-source indices. Prefer a proven adjacent-stage match. Offer an explicit number chooser when several values are valid. Avoid auto-renumbering or inferring a host binding contract. Explain when the plugin cannot prove a free slot.
- A Vulkan loose uniform cannot be fixed by adding a location. Only offer a block edit when the declaration and uses are unambiguous and the developer confirms the resource layout and host changes. Otherwise explain the requirement and navigate to the declaration.
- Share one repair implementation across warning and error paths. Preview, cancel, recheck on apply, validate the affected operations and all affected variants and pipelines, then undo or redo as one edit. With diagnostics disabled keep the analysis local. Invoke validation only for an explicit repair check. Withhold edits requiring unavailable verification.
- [ ] Exercise both diagnostic modes, compiler unavailable and pending, rapid toggles, custom severity, suppression, duplicate reports at one line, successful recheck and unrelated errors. Assert identical choices and edits for equivalent warnings and errors.
- [ ] Include collisions, invalid values, qualified lists, block inheritance, built-ins, arrays, matrices, samplers, images, push constants, shader storage and uniform blocks, multiple sets, extensions, inactive arms, macro-only qualifiers, two roots for one header and changing a pin mid-preview. Check ordinary desktop and ES shaders stay quiet on export-only restrictions.

## Implementation sequence

| Work | Deliverable | Exit check |
| --- | --- | --- |
| 1. Context | Extend [ShaderConfig](../language-core/src/main/java/com/glslsupport/lang/ShaderConfig.java), settings, variants and pipeline resolution. Keep version, family, stage, origin, applicable extensions and certainty in an immutable context. | Round-trip 1.5 project data and all eleven targets. Match `__VERSION__`, `GL_ES` and profile macros against the bundled compiler. |
| 2. Availability | Generate reviewed metadata per overload, type, variable, keyword, qualifier, stage and extension. Extend [Catalog](../language-core/src/main/java/com/glslsupport/lang/Catalog.java) and layout data. Record provenance, aliases, minimum versions and overrides. | Deterministic generation. Check missing metadata, conflicting rules and duplicate signatures. Verify boundaries with positive and negative compiler probes. |
| 3. Editor | Use one availability query in completion, signature and parameter help, expression typing, highlighting, documentation, templates, 1.5 inspections and fixes. Keep unsupported names searchable in help. | For the same caret, every consumer agrees. User symbols, active macros and valid extension overloads survive filtering. |
| 4. Compiler and UI | Feed the same resolved inputs to CHECK, LINK, trace, layout and eligible SPIR-V operations. Handle unsupported operations with an explanation. Refresh open editors on target changes. | Switch targets twice with unsaved sources and shared headers. No stale diagnostics, leaked settings or writes to shader files. |
| 5. glslang inspections | Connect the [default-on category](#glslang-requirements) to the shared context, inspection profile, compiler errors and repair previews. | Run the compiler matrix and verify warning and error parity in each supported IDE. |
| 6. Windows beta | Update the supported-version table, limitations, screenshots and migration notes. Follow the [release matrix](release-plan.md#test-matrix-for-every-release). | Deliver the tested Windows x64 ZIP and checksum. Leave stable packaging and experimental checks for release approval. |

Share catalog data across projects. Cache by effective language and stage with extension state at the caret. Invalidate when a root, header dependency, setting or pin changes. No compiler launch, disk access or full-table rebuilding per keystroke. Keep the editor useful when native compilation is unavailable.

## Acceptance matrix

- [ ] Run vertex and fragment CHECK and LINK for **all 11** targets. For each target assert legal and illegal feature use, expected stage choices, completion, signature, help, template compilation and diagnostic ranges. Exercise desktop 330/400 tessellation, 420/430 compute, ES 300/310 compute and ES 310/320 geometry and tessellation.
- [ ] Cover ES precision, integer and floating overloads, sampler precision, missing or late directives, comments, disabled branches, layout bindings and output locations. Include a valid extension below core promotion, a disable after use and conflicting extension sources in headers.
- [ ] Open one shared file under 330 Core, 460 Core and 300 es. Switch roots, variants and pipelines, edit an unsaved dependency, disable includes and restart. Check candidate sets and logs after every transition.
- [ ] Run all 1.5 inspection fixtures at their valid targets. Test unavailable repairs, preview, cancel, undo, redo and suppression. Retest all five Vulkan environments and representative older inputs for regressions.
- [ ] Compare warm and cold completion, indexing, active inspections, memory and header invalidation with the 1.5 baseline. Investigate repeatable regressions. Test supported Windows IDEs and record actual builds, timing and exclusions.

**Starting evidence.** Small vertex and fragment pairs already passed CHECK and LINK in the released Windows x64 1.4.0 compiler at these eleven targets. The 1.4 editor offered `bitfieldExtract` under 330 Core and `dFdxFine` under 300 es where the same compiler rejected those calls. These are regression fixtures for 1.6. A successful compiler probe alone does not establish editor coverage.
