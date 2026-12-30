# GLSL Support 1.4.0

**30 December 2026 · IntelliJ Platform 2026.1+**

## Installing or upgrading

[Download the universal ZIP](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/releases/download/v1.4.0/GLSL-Support-OpenGL-Vulkan-1.4.0.zip) for Windows, Linux or macOS. Select **Settings → Plugins → Install Plugin from Disk** and restart. The plugin loads the library for the running IDE's OS and architecture. The universal installer replaces the original six platform downloads. If you already installed a working 1.4.0 build, you can keep using it.

**GLSL includes now start disabled**, including on upgrade from 1.3.1. If your project uses headers, enable **Settings → Languages & Frameworks → GLSL Support → Includes → Enable GLSL #include support** and click **Apply**. Saved search paths, variants and pipeline definitions are retained. Projects that already opted in during the beta keep that setting.

## Editing and compilation

- Hover over a macro for its active definition, source and expansion. Supported integer expressions show their computed value. Changing the selected pipeline updates the result.
- Rename follows guarded includes and checks affected variants, shared headers and closed shader files. Preview the changes file by file. One undo restores the entire edit.
- **Inline** handles initialized local variables, including safe reads of swizzles. **Extract Method** creates a GLSL function from an expression or straight-line statements. It can return one newly declared local. Both actions explain conflicts when a safe edit cannot be established.
- Follow a compiler error to its failing file, include chain or shader context. The editor and compiler share stage, profile and pipeline selection.
- The native compiler uses glslang 16.7.0, SPIRV-Tools v2026.5 and SPIRV-Headers 1.4.370.0. Offline equations use MathJax 4.1.3 with New Computer Modern fonts.

## Platform coverage

The [JetBrains installer catalog](https://data.services.jetbrains.com/products/releases?code=IIU,CL,PCP&latest=true&type=release) listed matching downloads for all six targets in IntelliJ IDEA 2026.3.2, CLion 2026.3.2.1 and PyCharm 2026.3.2. The archive includes a single plugin JAR and one native library per platform under `GLSLSupport/lib/native/`.

| Target | Status | Verification |
| --- | --- | --- |
| Windows x64 | Fully tested | Windows 11, MSVC 19.52, x64 JVM, installed IDEs and Plugin Verifier |
| Windows ARM64 | Experimental | Windows 11 ARM64, MSVC 19.52 and ARM64 JVM |
| Linux x64 | Experimental | Ubuntu 22.04, GCC 11.4 and x64 JVM. Additional WSL 2 tests on Ubuntu 24.04 and 26.04 |
| Linux ARM64 | Experimental | Ubuntu 22.04, GCC 11.4 and ARM64 JVM |
| macOS Intel | Experimental | macOS 15.8.3, Apple Clang 17 and x64 JVM |
| macOS Apple Silicon | Experimental | macOS 15.8.3, Apple Clang 17 and ARM64 JVM |

Only Windows x64 was tested inside an IDE. The experimental builds have no installed IDE coverage. The Linux libraries use glibc and the system C++ runtime. Both macOS libraries have ad hoc signatures. They have no Developer ID signature or Apple notarization.

## Verification

The [source for the universal installer](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/tree/c6f6943e7a046fe84c636d57d41067e1859a9d93) is at commit `c6f6943`. The `v1.4.0` tag preserves the original packaging. The five experimental libraries are byte-identical to the original downloads. The rebuilt Windows x64 library differs only in linker timestamps.

- [Universal ZIP checks on all six platforms](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/actions/runs/52632099862) verified the same SHA-256, selected the expected library for each JVM, checked 14 C and JNI exports and passed 240 compiler operations per platform. Windows x64 and Linux x64 under WSL also passed 53 bridge tests each.
- The Windows suite passed 137 Java tests, including 84 language tests, and all 16 native tests. Installed plugin tests and Plugin Verifier passed for IntelliJ IDEA 261.24374.151 and 263.7307.200, PyCharm 262.10315.174 and CLion 263.9005.122. Graphical CLion, clean installation, upgrade from 1.3.1 and restart passed.
- In a disposable copy of the OpenGL Engine shaders, renaming `camera` in `Camera.glsl` changed 118 identifiers across 29 files. All 53 pipelines linked before and after. One undo restored every file. Inline and Extract Function each preserved the skybox link. The macro tooltip tracked all three `MESH_VARIANT` values.
- The reference checks reproduced 499 Khronos pages byte for byte and rendered 544 offline pages with 859 equations and no external requests.
- The original [native release checks](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/actions/runs/52623719631) ran CTest and exercised the packaged libraries outside an IDE. Each platform passed 16 native tests, 53 Java bridge tests and 240 compiler operations. The bridge tests are part of the 137 Java tests on Windows x64. The Linux x64 library also passed the same tests under WSL 2 on Ubuntu 26.04. The separate Ubuntu 24.04 test used a local build.

Compared with 1.3.1 on the same Windows machine, five fresh JVMs per version showed a median indexing time of 147.94 ms for 257 files, up from 132.62 ms in 1.3.1. Checking 64 shaders after editing one header took 10.13 ms, up from 9.97 ms. One shader recompiled. Warm completion at the 95th percentile improved from 18.8 to 13.3 µs. Median warm inspection time improved from 0.43 to 0.39 ms. These measurements cover the language core and compiler outside the IDE.

[Universal ZIP SHA-256](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/releases/download/v1.4.0/SHA256SUMS) · [Build and test instructions](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/blob/c6f6943e7a046fe84c636d57d41067e1859a9d93/docs/releasing.md)
