# GLSL Support 1.5.0

[Download the universal ZIP](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/releases/download/v1.5.0/GLSL-Support-OpenGL-Vulkan-1.5.0.zip) and choose **Settings → Plugins → Install Plugin from Disk**. Select the ZIP without extracting it and restart your IDE. Requires IntelliJ Platform 2026.1 or later.

## Inspections and quick fixes

- Configure 26 GLSL inspections under **Editor → Inspections → GLSL**. Fresh profiles enable 22. Unused parameters, likely misspelled conditional macros, assignments in conditions and derivatives in branches are opt-in.
- Catch suspicious expressions such as integer division assigned to a float, reversed `clamp` bounds, invalid `smoothstep` edges, out-of-range bit operations and overlapping output arguments. Stage-specific checks cover texture access and workgroup barriers.
- Press **Alt+Enter** to compare repairs. A descending fade and a pair of accidentally reversed edges need different changes. Preview the exact edit and check it against affected variants and pipelines. Suppressing an inspection leaves compiler errors visible.
- Get help with mixed vector swizzles, invalid indices, missing extensions, header paths and a missing entry point. Follow a related declaration or compare two macro definitions when choosing an edit requires more context.

## Formatting and settings

- Choose brace placement for functions, structs, interface blocks and control statements in **Editor → Code Style → GLSL**. Preview indentation, alignment, operator spacing and blank lines as you change them, before applying the scheme.
- Wrapped function parameters and call arguments keep their continuation indentation when formatting a file or selection. Closing parentheses line up with the opening statement. This resolves [issue #1](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/issues/1).
- Open **Languages & Frameworks → GLSL Support → Editor** to adjust completion parentheses, parameter hints, dimming, folding and the prefix for intentionally unused names. Targets, Includes, Stage Macros and Pipelines have dedicated settings pages.

## Upgrading

The five original checks inherit the previous combined inspection's enablement, severity and scopes. Explicit settings for an individual check take precedence. Projects retain their existing include preference. For new projects, enable `#include` on the **Includes** page if needed.

## Platform coverage

Windows x64 is fully tested in the IDE. Windows ARM64, Linux x64 and ARM64, macOS Intel and Apple Silicon remain experimental with command-line coverage. Linux requires glibc and the system C++ runtime. The macOS libraries use ad hoc signatures without Developer ID signing or Apple notarization.

[Inspection catalog](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/v1.5.0/docs/plan-1.5.md#inspection-catalog) · [Code style guide](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/v1.5.0/docs/project-settings.md#glsl-code-style-in-15)
