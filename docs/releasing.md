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

Run `.\gradlew.bat checkAll --continue` for the release gates. After the headless CLion test exits, run `scripts/ide-test.ps1 -IdeHome '<CLion installation>' -DocsWindow`. Both checks use the same plugin directory and must run sequentially. The graphical check exercises refactoring previews, macro hover, the Chromium tool window, cross-language selection, live swizzle diagnostics, the pipeline context selector, batch validation, trace comparison and SPIR-V export. Test reports are under `build/reports`, `build/verification` and `build/ide-tests`.

`GLSL_IDEA_263` can point to an installed IntelliJ IDEA 2026.3. Otherwise the harness downloads and verifies that distribution. `GLSL_TEST_IDES` accepts additional paths separated by semicolons. To activate a CLion test installation, run `scripts/open-clion-test-profile.ps1`, activate it through JetBrains and close the window before testing.

The offline verifier checks IntelliJ APIs. Each run keeps the tested ZIP and its SHA-256 in `build/verification/<run>/input`, alongside the run’s log and per-IDE verdicts. Its `-ignore-os-arch` option applies to synthetic OS and architecture modules. The release checks read the native DLL’s PE header and each IDE’s Windows x64 launch record, then load the compiler inside those IDEs.

If a CLion patch update creates a new test profile, set `GLSL_CLION_TEST_BUILD` to the earlier activated test build number on the same platform line. Only the test configuration is reused. The new build keeps separate plugins, indexes, logs and test projects.

## Release regression tests

For the 1.4 clean install and upgrade checks, use the baseline IDEA SDK after building the ZIP with the smoke plugin. The upgrade check verifies the previous installer checksum and opens a disposable Unicode-path project in three separate IDE processes. It checks 1.3.1, the first launch of 1.4 and the next launch after opting in.

```powershell
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -Fresh
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -Upgrade
.\scripts\compare-releases.ps1
```

The comparison uses the previous release's benchmark source and installer alongside the new ones. It runs five JVMs per version, alternating the order, and writes the measurements and medians to `build/reports/<version>/comparison.json`. Run it while other tests are idle.

For the optional OpenGL Engine regression, pass the checkout root as `-ShaderProject` to the baseline IDEA test. The script copies shader sources, rendering fixtures and GLSL project settings to a disposable test project. It checks Rename on the Camera block instance, Inline and Extract on the cubemap shader, macro hover on the geometry pass and the saved pipelines. The checkout stays untouched.

```powershell
.\scripts\ide-test.ps1 -IdeHome $env:GLSL_IDE_HOME -ShaderProject $env:GLSL_ENGINE_PROJECT
```

Keep the beta local under `build/distributions`. Follow the [release sequence](release-plan.md#how-each-release-advances) before changing the stable version or updating release files.

## Native release packages

1. Run `python scripts/check-ide-targets.py` after approval. It reads [JetBrains release metadata](https://data.services.jetbrains.com/products/releases?code=IIU,CL,PCP&latest=true&type=release) for IntelliJ IDEA, CLion and PyCharm. A saved response can be passed as a file for offline review. Confirm that each OS and CPU pair has a matching installer at or above the platform baseline. Exclude targets that fail this check from packaging and downloads.
2. Build the stable Windows x64 ZIP. Run `python scripts/test-native-package.py windows-x86_64 build/compiler` and the Windows checks. Stage the tested Windows ZIP and checksum in `dist` on `release/<version>`. Use the same ZIP for the rest of the release.
3. The [native checks](../.github/workflows/native.yml) run only for release branches or manual dispatch. Each runner builds the C++ compiler with its platform SDK, runs CTest and packages its library with the tested Java plugin. The only JAR change is the OS and CPU dependencies in `META-INF/plugin.xml`. The [package check](../scripts/test-native-package.py) verifies the native format, inspects dependencies and exports, loads the actual packaged library and runs compiler and bridge tests without an IDE.
4. A successful release-branch run stages the checked installers on that branch. A manual run only produces artifacts. Review the job logs, checksums and [archive comparison](../scripts/stage-native.py) before bringing the changes to `main`. Any subsequent change to the binary, JAR or descriptor requires a new test of that package. Never offer a package for a different CPU as a substitute.
5. Apple builds use ad hoc signing. Record the absence of Developer ID signing, notarization or macOS IDE validation. Report the tested Linux distribution and toolchain. Command-line tests do not establish compatibility with every distribution.

For a local Linux test, provide a native JDK 21 or later and the Windows candidate in `dist`. Set `JAVA_HOME` and use an isolated build directory. The same commands run under WSL.

```sh
cmake -S native -B build/native -DCMAKE_BUILD_TYPE=Release
cmake --build build/native --target compiler_tests --parallel 4
ctest --test-dir build/native --no-tests=error --output-on-failure
python3 scripts/test-native-package.py linux-x86_64 build/native --base dist
```

## Preparing the reference edition

The maintained XHTML, styles and rendering assets are under `intellij-plugin/src/main/resources/reference_pages`. The plugin includes the search index, original notices, stylesheet, offline equation renderer and 45 supplemental pages. The checked-in editions of the 499 official pages are test expectations. The installed plugin downloads originals from the Khronos GitHub repository and formats them locally.

1. Update the pinned Khronos revision in the preparation script and `ReferenceLibrary`. Run `python scripts/sync-reference-pages.py --refresh`. Review the page changes and attribution. The registry index supplies symbol aliases.
2. Run `python scripts/reference-pack.py --catalog build/reference-generated` to validate the edition and prepare the resources for the installer. Commit the reviewed fixtures and checksums together.
3. Run the source, cache and offline-render checks before publishing. The SHA-256 catalog identifies the disk-cache edition.

The MathJax loader in `reference_pages/mathjax/MathJax.js` preserves the Khronos edition's script URL. It loads only local TeX, MathML, SVG and New Computer Modern font components. Check the runtime and font archive pins together when upgrading. The offline test verifies each equation independently, including pages that mix prefixed and unprefixed MathML.

## Publishing a release

1. After approval and the applicable experimental checks, update the descriptor version and change notes. Verify the stable Windows x64 archive with the full suite and graphical CLion test. Recheck experimental binaries with the available tools and record the results separately.
2. Copy the checked installers and checksums to `dist/`. Mark experimental targets in the download list. Prepare `docs/release-<version>.md` and run `python scripts/stage-native.py --verify`. Commit the scoped changes and fast-forward `main`. After checking the remote commit, push only the approved stable tag, such as `v1.4.0`. The [publication workflow](../.github/workflows/publish.yml) checks that the tagged commit is on `main`, verifies the IDE download list and publishes the exact ZIPs from `dist` with a release-specific SHA-256 list. Verify that each ZIP downloaded from GitHub has the same SHA-256 as the tested local artifact.
3. For a separate JetBrains Marketplace submission, select each matching ZIP from `build/distributions`, enter the public GitHub source and support links, select the MIT license for original code, and complete the publisher information. The [platform dependencies](https://plugins.jetbrains.com/docs/marketplace/os-architecture-specific-plugin-versions.html) identify the intended OS and architecture. JetBrains reviews new listings. [Marketplace upload instructions](https://plugins.jetbrains.com/docs/marketplace/uploading-a-new-plugin.html) · [Approval guidelines](https://plugins.jetbrains.com/docs/marketplace/jetbrains-marketplace-approval-guidelines.html)
