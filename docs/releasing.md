# Testing and releasing

Keep every beta local and test it on **Windows x64 only**. Wait for the developer to say **“make release”** for the current version. From 1.4.0 onward, start that release step with the [experimental native checks](release-plan.md#experimental-platform-checks) on Windows ARM64, Linux x64, Linux ARM64, macOS Intel and macOS Apple Silicon. Use available command-line tools and record gaps. All five remain experimental. IDE installation and in-IDE testing remain Windows x64 only.

## Windows x64 checks

Use a JDK 25 toolchain with the 2026.1 IntelliJ Platform SDK. See the repository README for build prerequisites.

| Check | Coverage |
| --- | --- |
| `checkNative` | Tests the C ABI, stage compilation and linking, reflection, SPIR-V, ownership and concurrency. |
| `checkLanguage` and `checkBridge` | Run reusable JUnit editor, compiler integration, reference cache and source-validation tests. |
| `checkIde` | Installs the ZIP into separate IntelliJ IDEA, PyCharm and CLion test profiles and exercises project and editor workflows. |
| `checkKhronosReference` | Builds a fresh cache from the 499 verified Khronos originals and compares each formatted file byte for byte. |
| `checkOfflineReference` | Populates the disk cache from the finished plugin, opens it in Chromium with networking disabled and checks every equation, deferred script and cross-reference. |
| `checkDistribution` and `verifyPlugin` | Check the contents of the final ZIP and run JetBrains Plugin Verifier against the installed test hosts. |
| `benchmarks` | Measures editing, workspace indexing, recompilation after a header edit and process memory. |

Run `.\gradlew.bat checkAll --continue` for development and beta checks. Run `.\gradlew.bat checkAll --continue -Pstaged` on the staged universal ZIP for a stable release. After the headless CLion test exits, run `scripts/ide-test.ps1 -IdeHome '<CLion installation>' -DocsWindow`. Both checks use the same plugin directory and must run sequentially. The graphical check exercises refactoring previews, macro hover, the Chromium tool window, cross-language selection, live swizzle diagnostics, the pipeline context selector, batch validation, trace comparison and SPIR-V export. Test reports are under `build/reports`, `build/verification` and `build/ide-tests`.

`GLSL_IDEA_263` can point to an installed IntelliJ IDEA 2026.3. Otherwise the harness downloads and verifies that distribution. `GLSL_TEST_IDES` accepts additional paths separated by semicolons. To activate a CLion test installation, run `scripts/open-clion-test-profile.ps1`, activate it through JetBrains and close the window before testing.

The offline verifier checks IntelliJ APIs. Each run keeps the tested ZIP and its SHA-256 in `build/verification/<run>/input`, alongside the run’s log and per-IDE verdicts. The release checks validate each PE, ELF and Mach-O header and the complete set of native paths. Windows tests also check each host’s x64 launch record and load the bundled compiler inside the IDE.

If a CLion patch update creates a new test profile, set `GLSL_CLION_TEST_BUILD` to the earlier activated test build number on the same platform line. Only the test configuration is reused. The new build keeps separate plugins, indexes, logs and test projects.

## Release regression tests

Use the baseline IDEA SDK after building the development ZIP with the smoke plugin. Each upgrade check verifies the previous installer checksum and opens a disposable Unicode-path project in three separate IDE processes.

For 1.5, run `-InspectionUpgrade`. It opens the shipped 1.4.0 plugin with the combined GLSL inspection disabled at warning severity. The next launch must preserve that setting on all five successors, leave new rules independent and retain the explicit include preference. The restart also verifies all seven editor preferences. Use `-Upgrade` for the separate 1.3.1 include migration check.

```powershell
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -Fresh
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -InspectionUpgrade
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -Upgrade
.\scripts\compare-releases.ps1
```

The comparison uses the previous release's benchmark source and installer alongside the new ones. It runs five JVMs per version, alternating the order, and writes the measurements and medians to `build/reports/<version>/comparison.json`. Run it while other tests are idle.

For the optional OpenGL Engine regression, pass the checkout root as `-ShaderProject` to the baseline IDEA test. The script copies shader sources, rendering fixtures and GLSL project settings to a disposable project. The [inspection test](../intellij-plugin/src/ideTest/java/com/glslsupport/tests/EngineInspections.java) adds paired good and suspicious expressions to in-memory requests. It compares existing findings, checks new IDs in active and inactive branches, compiles standalone variants and links pipelines. It expects the three mesh modes, two depth modes and three tone mappers. The same test formats each copied shader and header in memory under 11 styles. Each style must preserve every token except whitespace, including comments and directives. Formatting the result a second time must leave it unchanged. The IDE also checks Rename on the Camera block instance, Inline and Extract on the cubemap shader and macro hover on the geometry pass. The checkout stays untouched.

```powershell
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -ShaderProject $env:GLSL_ENGINE_PROJECT
```

Keep the beta local under `build/distributions`. Follow the [release sequence](release-plan.md#how-each-release-advances) before changing the stable version or updating release files.

## Native release packages

Every stable release from 1.4.0 uses one `GLSL-Support-OpenGL-Vulkan-<version>.zip` for GitHub and JetBrains Marketplace. Keep a single JAR and a single set of licenses. The IDE JVM selects the library in `GLSLSupport/lib/native/{win,linux,mac}-{x64,arm64}/`. Leave OS and CPU dependencies out of the shared descriptor.

1. After release approval, run `python scripts/check-ide-targets.py`. The [JetBrains catalog](https://data.services.jetbrains.com/products/releases?code=IIU,CL,PCP&latest=true&type=release) must list a compatible IntelliJ IDEA, CLion or PyCharm installer for each target. A saved response can be passed as a file. If support changes, update the target list, CI matrices, loader tests and documentation together before continuing.
2. On `release/<version>`, set the stable version and change notes. Prepare the Windows x64 input with the commands below. This intermediate ZIP is used only to build the universal package. Local betas take the Windows-only path automatically and cannot enter the stable workflow.

```powershell
.\gradlew.bat checkNative
.\scripts\package.ps1 -WindowsOnly
python scripts/test-native-package.py windows-x86_64 build/compiler --windows-only
python scripts/stage-native.py --seed
```

3. Commit the input, checksum and source changes to the release branch and push it. The [native workflow](../.github/workflows/native.yml) checks IDE availability and builds the other five libraries on matching runners. Each runs CTest, verifies dependencies and exports, then runs the bridge and compiler tests against the shared JAR. Each internal artifact contains its library and hashes of the library and Windows input. A manual run with a staged input only creates artifacts.
4. On a release-branch push the [assembler](../scripts/stage-native.py) checks these hashes, replaces the temporary Windows input and its checksum with a single universal ZIP and checksum in `dist/`, and commits the result to that branch. Fast-forward to this commit. Review the checks and run the [Windows suite](#windows-x64-checks) with `-Pstaged`. This tests the actual staged bytes even if relinking the local DLL changes timestamps. The packaging regression tests exercise missing and swapped binaries, incorrect checksums, tag mismatches and staging in a temporary directory.
5. If an input changes, prepare a fresh candidate and repeat the affected tests before publication. Keep prior versions in `dist/`. Only Windows x64 gets installed IDE tests. Record command-line results separately, including Linux toolchains and the absence of Developer ID signing, notarization and IDE validation on macOS.

To check a staged universal archive on Linux x64 or WSL, use a native JDK 21 or later and run `python3 scripts/test-native-package.py linux-x86_64 --smoke`. During preparation, use the following commands with the Windows input in `dist/` to test a freshly compiled Linux library.

```sh
cmake -S native -B build/native -DCMAKE_BUILD_TYPE=Release
cmake --build build/native --target compiler_tests --parallel 4
ctest --test-dir build/native --no-tests=error --output-on-failure
python3 scripts/test-native-package.py linux-x86_64 build/native --stage
```

## Preparing the reference edition

The maintained XHTML, styles and rendering assets are under `intellij-plugin/src/main/resources/reference_pages`. The plugin includes the search index, original notices, stylesheet, offline equation renderer and 45 supplemental pages. The checked-in editions of the 499 official pages are test expectations. The installed plugin downloads originals from the Khronos GitHub repository and formats them locally.

1. Update the pinned Khronos revision in the preparation script and `ReferenceLibrary`. Run `python scripts/sync-reference-pages.py --refresh`. Review the page changes and attribution. The registry index supplies symbol aliases.
2. Run `python scripts/reference-pack.py --catalog build/reference-generated` to validate the edition and prepare the resources for the installer. Commit the reviewed fixtures and checksums together.
3. Run the source, cache and offline-render checks before publishing. The SHA-256 catalog identifies the disk-cache edition.

The MathJax loader in `reference_pages/mathjax/MathJax.js` preserves the Khronos edition's script URL. It loads only local TeX, MathML, SVG and New Computer Modern font components. Check the runtime and font archive pins together when upgrading. The offline test verifies each equation independently, including pages that mix prefixed and unprefixed MathML.

## Publishing a release

For each stable feature release, including 1.5, 1.6 and subsequent milestones, refresh [overview.md](../overview.md) against the verified installer and release notes. Keep it ready to paste into the JetBrains Marketplace description as a raw HTML fragment. Check feature names, defaults, platform coverage, download behavior, privacy and the AI disclosure. Exclude planned and beta-only features. Recheck the file after publication and revise it for patches that change a public claim.

1. Prepare `docs/release-<version>.md` and update the README download link and platform coverage. Confirm the verified installer hash matches the staged one. Run `python scripts/stage-native.py --verify` to produce a release directory containing exactly the universal ZIP and a one-line `SHA256SUMS` in `build/release/<version>/`. The manifest in `dist/` retains earlier releases.
2. Commit the scoped changes and fast-forward `main`. On installer changes, the [publication workflow](../.github/workflows/publish.yml) verifies metadata, hashes and IDE availability, then runs the same ZIP on each matching OS and CPU using a command-line JVM. Wait for those checks to pass. Push only the approved stable tag, for example `v1.5.0`. The tag reruns the checks and can publish only from a commit on `main`. Download both GitHub assets and verify the ZIP against the local SHA-256.
3. For a separate JetBrains Marketplace submission, open the existing [GLSL Support listing](https://plugins.jetbrains.com/plugin/36406-glsl-support-opengl-vulkan-) and choose **Upload Update**. Use the one verified universal ZIP, apply the publisher’s [signing procedure](https://plugins.jetbrains.com/docs/intellij/plugin-signing.html) as applicable and submit one stable update. Leave the checksum file on GitHub. [JetBrains update instructions](https://plugins.jetbrains.com/docs/marketplace/plugin-updates.html)
