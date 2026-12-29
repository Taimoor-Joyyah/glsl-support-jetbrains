# GLSL Support 1.4 beta 1

**Archived local test build · 1.4.0-beta.1 · Windows x64 · IntelliJ Platform 2026.1 or newer**

Choose **Settings → Plugins → ⚙ → Install Plugin from Disk**. Select `GLSL-Support-OpenGL-Vulkan-1.4.0-beta.1-windows-x86_64.zip` from `build/distributions` and restart. Check that **GLSL Support (OpenGL/Vulkan)** displays version `1.4.0-beta.1`.

Projects that use headers need **Settings → Languages & Frameworks → GLSL Support → Includes → Enable GLSL #include support**. The switch starts off for new projects and upgrades from 1.3.1. An existing opt-in stays enabled. Saved paths, variants and pipelines are preserved.

## What to try in CLion

Use a scratch copy for refactoring tests. Review the preview before applying each change, then undo and check the original shader.

| Test | Action | Expected result |
| --- | --- | --- |
| Shared header | Rename a uniform block instance from a header reached more than once through an include guard. | The preview lists its declaration and active references, including closed files. Comments stay intact. One undo restores every file. |
| Inline | Put the caret on the name or immediately after it, then choose **Refactor → Inline**. | The preview replaces reads with a typed expression. Reading a swizzle is allowed. Modifying it blocks the edit. |
| Extract Function | Select an expression or an indented declaration, including its newline, and invoke **Extract Method**. | The preview adds a typed function before the enclosing function and replaces the selected computation with a call. |
| Macro hover | Hover over a macro in ordinary code and in a conditional directive. Change the active pipeline in the status bar and hover again. | The tooltip shows the definition, active expansion and source. Expressions made of supported integer operators also show the computed result. |
| Cancel and undo | Cancel one preview, then apply a second preview and undo once. | Cancel leaves the document untouched. Undo restores the original source. |

Use this standalone vertex shader to try local Rename, Inline, Extract Function and macro hover without enabling includes.

```glsl
#version 460 core
#define BASE 3
#define TWICE(n) ((n) * 2)
const int count = TWICE(BASE);

void main() {
    float a = 0.5;
    float gain = max(a * 2.0, 0.25);
    gl_Position = vec4(gain);
}
```

Hover over `TWICE(BASE)` to see 6. Inline `gain`, undo, then extract its declaration as `getGain`. The generated helper should accept `in float a` and return `float`.

## Limits

Inline operates on initialized local variables. An input that may change, a write through an argument or an unknown call can block the edit. Extract Function accepts expressions and straight-line statements. It can return one new local that is used later. Ambiguous references, missing dependencies or conflicting variant bindings can prevent a preview.

Macro documentation follows the selected shader context and the definitions in force at the cursor. A bare function-like macro needs an invocation for argument substitution. An incomplete or cyclic invocation can show only its definition. If a repeated header sees conflicting definitions, use **Show Include and Macro Trace** from the owning shader.

## Windows x64 verification

The beta passed 136 Java tests, including the 84 language tests, and 16 native tests. The installed plugin and Plugin Verifier checks passed on IDEA 261.24374.151 and 263.7307.200, PyCharm 262.10315.174 and CLion 263.9005.122. Separate checks covered a clean installation, upgrade from 1.3.1, restart and graphical CLion previews.

On a disposable copy of the OpenGL Engine shaders, renaming `camera` in `Camera.glsl` changed 118 identifiers across 29 files and preserved comments. All 53 pipelines linked before and after the rename. One undo restored all 29 files. Inline and Extract Function each passed the same link and undo checks on the skybox shader. Macro hover showed the active `MESH_VARIANT` definition and value for each pipeline tested (1, 2 and 3).

These are medians across 15 fresh JVM runs per version on the same Windows x64 machine. The [benchmark](../benchmarks/ShaderBenchmark.java) measures the language core and compiler outside the IDE.

| Measurement | 1.3.1 | Beta 1 | Change |
| --- | ---: | ---: | ---: |
| Index 257 files | 121.115 ms | 138.979 ms | +14.7% |
| Check 64 shaders after editing one header | 7.587 ms | 8.139 ms | +7.3% |
| Warm completion, 95th percentile | 20.6 µs | 18.8 µs | −8.7% |
| Warm inspections, median | 0.516 ms | 0.337 ms | −34.7% |

Indexing and checks after a header edit took longer. Only one of the 64 shaders recompiled with includes enabled. With includes disabled, none recompiled. See [Testing and releasing](releasing.md#release-regression-tests) for the comparison and regression commands.

## Release status

The developer approved 1.4.0 after this beta. See the [1.4.0 release record](release-1.4.0.md) for the universal installer, checksum and experimental platform coverage. These measurements and the hash below apply to the earlier Windows beta only.

## Build details

The [native compiler](../native/CMakeLists.txt) uses glslang 16.7.0, SPIRV-Tools v2026.5 and SPIRV-Headers 1.4.370.0. The offline equation renderer uses MathJax and New Computer Modern fonts 4.1.3. See the [third-party notices](../licenses/NOTICE.txt). The build uses Gradle 9.9.4, JUnit 6.1.3 and Plugin Verifier 1.411.

The tested ZIP has SHA-256 `4b61ddf5650e7d3714b09c96d64bcadd4ec8a011624d3b97f0faf46ab2dae9f2`. Keep the Java plugin and native DLL from this ZIP together.
