# Project settings and pipelines

## GLSL Support pages in 1.5

Open **Settings → Languages & Frameworks → GLSL Support**. Expand the group or follow a link on the main page. The five pages appear in this order.

| Page | What to configure |
| --- | --- |
| **Editor** | Compiler diagnostics and delay, completion, hints, highlighting, folding, formatting and the prefix for ignored unused names. |
| **Targets** | The default API, the fallback shader stage and target overrides for files and folders. |
| **Includes** | Enable header lookup and arrange search directories in priority order. |
| **Stage Macros** | Associate a macro name with a shader stage for automatic stage detection. |
| **Pipelines** | Assign shaders and variants to stages and override definitions for one pipeline. |

**Reset** restores the current page. **Apply** checks pending changes together, including stage macros used by pipelines. **Cancel** discards unapplied changes.

On **Editor**, turn off automatic parentheses to insert only the completed function name, or limit parameter hints to literal arguments. You can dim inactive branches and unreachable statements independently. You can also disable folding for conditional regions or multiline comments while keeping function folding. To exempt unused locals and input parameters whose names start with a particular prefix, enter an identifier prefix such as `unused_`. An empty prefix exempts nothing.

Use **Configure GLSL inspection severity and scope…** to open **Editor → Inspections → GLSL**. Inspection profiles control the 26 rules individually. Turning off compiler diagnostics leaves local inspections available. See the [inspection catalog](plan-1.5.md#inspection-catalog) for defaults, examples and fixes.

## GLSL code style in 1.5

Open **Settings → Editor → Code Style → GLSL**. The preview tracks your changes before you click **Apply**, even when editor formatting is disabled. Use **Reset** to restore the saved values or **Cancel** to discard changes. Choose the project scheme to share the style with the team or use your IDE scheme for a personal preference. These controls also apply to **Reformat Code** on a selection. The switches for enabling file, selection and on-type formatting remain on **GLSL Support → Editor**.

| Page | Examples |
| --- | --- |
| Tabs and Indents | Set tab width, indent size and continuation indent independently. A fresh scheme uses four columns for a wrapped argument. A closing parenthesis on its own line aligns with the line that opened the list. |
| Spaces | Set spaces around operator families, commas, semicolons in loop headers and ternary punctuation. Configure parentheses for declarations, calls and control statements separately. Adjust inner spaces for calls, declarations, groups and indices. The formatter retains separators needed to keep tokens distinct. |
| Wrapping and Braces | Choose brace placement independently for functions, structs and interface blocks, and control statements. Keep braces on the same line, use a new line, shift the brace or shift both brace and body. The wrapped-header option moves the brace when a function or control header spans lines. Set placement of `else` and the `while` of a `do` loop. Configure switch labels and alignment of wrapped parameters and arguments. |
| Blank Lines | Limit blank lines in declarations and code separately. |

For **Allman**, choose **Next line** in all three brace groups. For a **K&R** layout, start function braces on a new line, keep control braces at the end of the line and leave `else` beside the closing brace. For **Stroustrup**, also move `else` to a new line. The formatter preserves existing parameter and argument line breaks. Alignment uses the first argument on the opening line when present, otherwise the continuation indent applies.

## Includes

GLSL `#include` is optional. In 1.4.0 it starts **off** in a new project, on upgrade from 1.3.1 and when importing older project settings. To use headers, select **Settings → Languages & Frameworks → GLSL Support → Includes → Enable GLSL #include support**. Add any directories you need in search order and click **Apply**. The change takes effect immediately in this project. **Cancel** discards the pending edits.

| Directive | Search order when enabled |
| --- | --- |
| `#include "common.glslh"` | Start in the directory of the file containing the directive, then use the configured directories in order. This also works with an empty list. |
| `#include <common.glslh>` | Use the configured directories in order. The first match wins. |

Quick Documentation on the path shows the selected file and search order. The editor and compiler use unsaved header text. A shader can still restrict the include extension. Adding an extension directive alone cannot turn on the project setting.

When disabled, the plugin keeps your directory list and suspends header context pins. You can edit headers independently. Active includes produce a compiler diagnostic with **Open Include Settings**. Comments and inactive branches remain quiet. Path completion, navigation, header creation from an include and the `inc` live template become available when you enable support. After changing the setting, wait for fresh inspector results before exporting SPIR-V. Click **Rerun** on stale pipeline results.

## Project file

Use **View → Tool Windows → GLSL Pipelines**, or **Settings → Languages & Frameworks → GLSL Support → Pipelines**. Add a named graphics, compute, mesh, ray-tracing, or custom pipeline. Assign shader files to its stages by browsing or typing a project path. Empty stage slots are optional. The variant column accepts a variant name or ID. The definitions table completes macro names from the assigned shaders, their headers, and their variants. Use **Save** in the tool window, **Apply** in Settings, or **Validate** to save and link the selected pipeline. On **Targets**, choosing a shader suggests an API using the path settings, stage and source. Both OpenGL and Vulkan accept common extensions such as `.vert`. You can override the suggestion.

The project file is `.idea/glslSupport.xml`. Copy the example into that location or merge its `GlslSupport` component into the existing file. Close the project before editing externally so a running IDE cannot overwrite unsaved settings. The example is exercised by the installed-plugin test. [Complete project XML example](../test-data/editor/glslSupport.xml)

| Setting | Accepted values and behavior |
| --- | --- |
| `target`, `targets` | `0` selects OpenGL. `10` through `14` select Vulkan 1.0 through 1.4. Path rules match files or directories. The longest matching path wins. |
| `includesEnabled` | Defaults to false. Set `<option name="includesEnabled" value="true" />` inside `GlslSupport` to opt in. The example project enables this explicitly. |
| `includes` | Ordered project-relative or absolute directory paths. Use forward slashes in shared configuration. Saved paths alone never turn on include support. |
| `fallback`, `stageMacros` | Use the stage names below. A variant stage takes precedence over a stage macro, the shader filename extension, and the project fallback, in that order. |
| `files` | Keys are project-relative shader paths. `active` is a variant ID. Variants accept `id`, `name`, `stage`, `target`, `version`, `profile`, and a `macros` map. Version zero preserves the source directive. Explicit versions accept `core`, `compatibility`, `es`, or an empty profile. |
| `pipelineDefinitions` | Give each pipeline a unique name. Type is `Graphics`, `Compute`, `Mesh`, `Ray tracing`, or `Custom`. Target `-1` uses stage targets, which must agree when linked. A pipeline target overrides all stage targets. |
| `stages`, `definitions` | Bind a file and optional variant to a stage. An omitted stage uses the file configuration. An omitted variant uses the active variant. Pipeline macros override the same names in stage variants for this link. |
| `validationDelaySeconds` | Use `0` to validate after each edit, or `5` through `10` for a delay. The default is `6`. |
| Editor preferences in 1.5 | `insertParentheses`, `dimInactive`, `dimUnreachable`, `foldDirectives` and `foldComments` default to true. `literalHintsOnly` defaults to false. `ignoredUnusedPrefix` defaults to an empty string. |
| Editor switches | Boolean options `diagnostics`, `builtins`, `semantic`, `colors`, `inlays`, `signatures`, `format`, `range`, and `onType` default to true. Set `imported` to true for an explicitly authored configuration that has already accounted for legacy settings. |

Stage names are `VERTEX`, `TESS_CONTROL`, `TESS_EVAL`, `GEOMETRY`, `FRAGMENT`, `COMPUTE`, `TASK`, `MESH`, `RAYGEN`, `INTERSECTION`, `ANY_HIT`, `CLOSEST_HIT`, `MISS`, and `CALLABLE`.

## Pipeline contexts in the editor

The GLSL status-bar selector defaults to **Auto**. A shader assigned to one pipeline stage uses that stage's variant, target and definitions. An included header inherits the translation unit that includes it. Auto uses the file's active variant when it finds zero or multiple matching stages. Choose a stage or **File variant** explicitly to pin your preference for that file. The IDE saves these choices in your local project workspace. Deleting a pinned binding restores Auto.

In 1.4, hover over a macro name or open **Quick Documentation**. The tooltip shows the definition, source and expansion at the cursor. For example, if a pipeline defines `SAMPLES` as `4`, hovering over `TWICE(SAMPLES)` for `#define TWICE(n) ((n) * 2)` shows the expanded expression and its integer result of 8. The same macro can give a different answer in another pipeline or after a later definition. When two active inclusions disagree, select a specific shader context or use the trace to inspect each expansion.

Open **Show Include and Macro Trace** from the shader editor to inspect the compiler's include choices, active macro definitions, removals and conditional results. Double-click a source directive to open it. To compare, choose another saved variant of the same root shader. Both columns use the selected pipeline's overrides. Bold rows show differences. Incomplete shaders show the events the compiler collected and its diagnostics.

**Validate All** links each configured pipeline on demand, including single-stage compute pipelines. A failed pipeline has its own entry in the results tree. Select an entry to read its compiler log, or expand a stage-interface mismatch to navigate to its declarations. **Show SPIR-V → Export SPIR-V…** saves the validated binary for the currently displayed context.

### Diagnostics and safe refactoring

Place the caret on a local variable or one of its uses and invoke **Refactor → Inline**. The GLSL action can inline constructors, arithmetic and read-only math such as `normalize` when the inputs stay stable. Assignments, shadowing, calls through writable parameters and uncertain macro references can prevent the edit.

Select an expression, a whole initialized declaration or consecutive statements inside a function. Invoke **Extract Method** or **Extract GLSL Function** and enter the helper name. The preview shows the generated parameters and call site. For a selected declaration or return statement the helper computes the value, leaving the original binding or return in place. A group of statements can return one newly declared local needed later. If the code has several outputs declared inside the selection or branches out of it, use a smaller selection.

Live diagnostics follow the selected context. Saving checks all standalone variants of the root shader and its selected pipeline stage. The **Auto** stage in a pipeline respects the chosen variant's stage before trying the file extension. A fragment variant in a `.vert` file can therefore coexist with a separate vertex stage.

When multiple contexts report the same error, the diagnostic lists them together. Use **Open failing line** to jump there, or **Inspect include chain** to follow a header error back to its root. **Switch to failing context** pins the corresponding stage or variant locally. It leaves the project's active variant unchanged. Choose **Auto** to clear the pin.

**Rename**, **Inline GLSL Local Variable** and **Extract GLSL Function** check references across the project's configured file variants and pipeline bindings, including closed files. Review the contexts and each file's diff, then choose **Apply refactoring**. One undo restores the affected files. If a file changes while you review the preview, run the action again. The plugin can decline an edit when a dependency is missing, a branch has no known active configuration, a macro obscures a use or an expression could change evaluation order.

### Pipeline and trace shortcuts

- Type a pipeline name in the focused pipeline list or the status-bar selector to find it.
- In a trace comparison, select **Differences only** to hide matching entries. Select a directive and press **Enter** to open its source.
- When validation results show **Inputs changed**, click **Rerun**. A single-pipeline run checks that pipeline again. After **Validate All**, it checks every pipeline currently configured.
