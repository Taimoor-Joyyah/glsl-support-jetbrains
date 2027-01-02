<p>Write, refactor and validate OpenGL and Vulkan shaders in your JetBrains IDE. When a shared header works in one pipeline but fails in another, switch to the failing stage, compare macro expansions and jump to the source. The bundled glslang compiler and SPIRV-Tools run locally.</p>

<h3>Write shaders with language-aware editing</h3>
<ul>
  <li>Work with vertex, fragment, geometry, tessellation, compute, task, mesh and ray-tracing shaders, plus shared GLSL headers.</li>
  <li>Complete built-in functions, layout qualifiers and struct fields. See parameter hints, signatures, symbol documentation and color previews as you type.</li>
  <li>Create shaders and guarded headers from templates. Use live templates, folding and the Structure view. Customize GLSL colors and format a file, a selection or code as you type.</li>
  <li>See a live preview under <strong>Editor → Code Style → GLSL</strong>. Choose brace placement separately for functions, control statements and structs. Adjust continuation indentation, argument alignment, spacing and blank lines.</li>
</ul>

<h3>Find mistakes that can still compile</h3>
<ul>
  <li>Configure 26 inspections under <strong>Editor → Inspections → GLSL</strong>. New profiles enable 22. Choose the severity and scope of each inspection or suppress it on one statement.</li>
  <li>Catch reversed clamp bounds, invalid smoothstep edges, unintended integer division, out-of-range shifts, overlapping output arguments and workgroup barriers reached by only one invocation.</li>
  <li>Press <strong>Alt+Enter</strong> to preview available fixes. For reversed <code>smoothstep</code> edges, compare swapping the edges with making the fade descend. The plugin checks the affected shader variants and pipelines before applying a repair.</li>
  <li>Follow a shadowed name to its declaration, compare macro definitions or find an alternative for an invalid vector swizzle. Local inspections remain available with compiler diagnostics turned off.</li>
</ul>

<h3>Customize your editor</h3>
<p>Open <strong>Languages &amp; Frameworks → GLSL Support → Editor</strong> to control completion parentheses, parameter hints, dimming and folding. Choose a prefix for intentionally unused locals and input parameters. Targets, Includes, Stage Macros and Pipelines have their own settings pages.</p>

<h3>See the shader your pipeline uses</h3>
<ul>
  <li>Choose OpenGL or Vulkan 1.0–1.4 for a project, folder or file. Create variants with their own stage, GLSL version, profile and ordered macro definitions.</li>
  <li>Search pipelines by name in settings or the status bar. Choose the stage that supplies the shader or header’s editing context, or let <strong>Auto</strong> select a unique match. Your selection stays local to your workspace.</li>
  <li>Hover over a macro to see where it came from, its active expansion and the value of supported integer expressions.</li>
  <li>Open <strong>Show Include and Macro Trace</strong> to compare variants side by side. Select <strong>Differences only</strong> to see which includes, macros and branches changed, then press Enter to open a directive.</li>
  <li>Share project settings in <code>.idea/glslSupport.xml</code>. If you use headers, enable <code>#include</code> under <strong>Settings → Languages &amp; Frameworks → GLSL Support → Includes</strong>. Includes start disabled, including on upgrade from 1.3.1. Saved search paths are preserved.</li>
</ul>

<h3>Find errors across files and shader stages</h3>
<ul>
  <li>Check unsaved edits immediately or after a delay of 5–10 seconds. Saving checks the root shader’s standalone variants and selected pipeline stage. Matching errors list the affected contexts together.</li>
  <li>Use <strong>Alt+Enter</strong> to open the failing line, inspect the include chain or switch to the shader context that produced an error.</li>
  <li>Define graphics, compute, mesh, ray-tracing and custom pipelines. Assign variants to stages and override macros for a pipeline.</li>
  <li>Run <strong>Validate</strong> or <strong>Validate All</strong> in GLSL Pipelines. Expand a stage mismatch in <strong>GLSL Inspector</strong> to jump to both declarations. Review the original compiler log and rerun validation when inputs change.</li>
</ul>

<h3>Navigate and refactor across the project</h3>
<ul>
  <li>Use Go to Declaration, Find Usages, Call Hierarchy and Search Everywhere to follow symbols and includes.</li>
  <li>Rename a symbol across files, including closed files, inline a local variable or extract a GLSL function. Review conflicts across affected variants and pipeline stages, preview changes file by file and undo the edit in one step.</li>
</ul>

<h3>Inspect memory layout and SPIR-V</h3>
<ul>
  <li>Place the caret in a block and open <strong>Show GLSL Block Layout</strong> to check member offsets, padding, array strides and matrix strides against your application’s data layout.</li>
  <li>Open <strong>Show SPIR-V</strong> to view validated disassembly beside the shader. Jump to source when debug locations are available and export the displayed module.</li>
</ul>

<h3>Look up OpenGL and GLSL without leaving the editor</h3>
<p>Open <strong>Tools → Search OpenGL Docs</strong> to search 901 names across 499 Khronos reference pages and 45 supplemental pages for OpenGL 4.6 and GLSL 4.60. Turn on <strong>Follow editor</strong> to look up symbols in shaders, C++ and Python, including <code>GL.glBindTexture</code> and <code>glad_glBindTexture</code>. Manual searches pin the result. Visited pages are cached locally. Download the full collection and both specifications for offline use.</p>

<h3>Compatibility and privacy</h3>
<p>Requires IntelliJ Platform 2026.1 or later. One installer covers six platforms. <strong>Windows x64</strong> is fully tested. Windows ARM64, Linux x64 and ARM64, and macOS on Intel and Apple Silicon are experimental and have passed command-line checks only. Linux requires glibc and the system C++ runtime. The macOS libraries are signed ad hoc and are not notarized.</p>
<p>Shader compilation and analysis run locally. The plugin does not upload shader source or project settings. Uncached reference pages are downloaded from the Khronos GitHub repository and specifications from the Khronos Registry.</p>

<p>AI-assisted tools were used during development.</p>
