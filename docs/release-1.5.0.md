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

## Release checks

- Windows x64 passed all 16 native tests and 391 Java tests, including 309 language tests and 82 bridge tests.
- Installed plugin tests and JetBrains Plugin Verifier passed on IntelliJ IDEA 261.24374.151 and 263.7307.200, PyCharm 262.10315.174 and CLion 263.9005.122. The graphical CLion test changed the live preview three times without applying the scheme. Upgrade and restart tests passed from 1.4.0 and 1.3.1.
- The offline browser rendered 544 pages and 859 equations with no external requests. All 499 original Khronos pages matched byte for byte.
- A disposable OpenGL Engine project passed 340 inspection cases across 120 compiler requests and 715 formatting comparisons across 65 files. All 53 pipelines linked before and after a rename across 29 files. One undo restored the project.
- The [native checks](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/actions/runs/53333450302) passed on all five experimental targets. Each ran 16 native tests, 82 Java bridge tests and 240 compiler operations on its own OS and CPU.

[SHA-256 file](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/releases/download/v1.5.0/SHA256SUMS) for the 14,199,086-byte universal ZIP

`c6717c7cc879f549fc66423e7482b90a936d2fe6b533b854816e143f05b8db58`

[Inspection catalog](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/v1.5.0/docs/plan-1.5.md#inspection-catalog) · [Code style guide](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/v1.5.0/docs/project-settings.md#glsl-code-style-in-15) · [Build and test instructions](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/v1.5.0/docs/releasing.md)
