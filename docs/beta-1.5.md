# GLSL Support 1.5 beta 3

This local test build targets Windows x64 and IntelliJ Platform 2026.1 or newer. In **Settings → Plugins**, open the gear menu and choose **Install Plugin from Disk**. Select `build/distributions/GLSL-Support-OpenGL-Vulkan-1.5.0-beta.3-windows-x86_64.zip` and restart the IDE.

The ZIP is 6,034,422 bytes. Its SHA-256 digest is `3B8351C91EF0C4EB534B8BB2638FD2C70A9219A62DB18A6EF8DCDA994409CE6B`. A matching `.sha256` file sits beside the ZIP.

## What changed

* [Issue #1](https://github.com/Taimoor-Joyyah/glsl-support-jetbrains/issues/1) is fixed for whole files and selections. Reformatting keeps wrapped parameters and arguments indented and lines up closing parentheses with their opening statements.
* Choose a [GLSL code style](project-settings.md#glsl-code-style-in-15) under **Editor → Code Style → GLSL**. Set brace placement independently for functions, control statements and declarations. Adjust tabs, continuation indent, alignment, blank lines and spacing.
* The inspection review covered nested calls, vector bounds, swizzle writes, shadowing across headers, multi-statement branches and partially typed declarations. Fixes preserve the selected profile, grouping, byte order mark and unrelated statements.
* Set the severity and scope of each of the [26 GLSL inspections](plan-1.5.md#inspection-catalog) in your inspection profile. A new profile enables 22. Unused parameters, likely misspelled conditional macros, assignments in conditions and derivatives in branches are opt-in.
* **Alt+Enter** shows alternatives where intent matters. Check a preview before applying it. The plugin rechecks source changes against the affected variants and pipelines. It leaves the source alone if it cannot verify the repair.
* [GLSL Support settings](project-settings.md#glsl-support-pages-in-15) have five pages. Start with **Editor** for the seven new preferences. Use **Targets**, **Includes**, **Stage Macros** and **Pipelines** for project configuration.

## Try the formatter

Choose **Next line** for function braces and **End of line** for control statements. Set continuation indent to four. Format the file below. Then remove indentation on just the two `edge` lines, select them and reformat. The arguments should return to eight columns. The surrounding lines should stay unchanged.

```glsl
#version 450
float fade(
    float edge,
    float x
)
{
    if (x < 0.0) {
        return 0.0;
    }
    return smoothstep(
        edge - 0.1,
        edge + 0.1,
        x
    );
}
```

## Try the fixes

Create a scratch fragment shader with the following contents. The examples deliberately include mistakes.

```glsl
#version 460 core
layout(location = 0) out vec4 color;
void main() {
    float weight = 1 / 2;
    float fade = smoothstep(1.0, 0.0, weight);
    vec3 direction = vec3(1.0);
    normalize(direction);
    color = vec4(direction, clamp(fade, 1.0, 0.0));
}
```

| Select | What to check |
| --- | --- |
| `1 / 2` | Compare **Use floating-point division** with **Keep integer result explicitly**. The first yields 0.5 and the second preserves 0. Dismiss one preview, apply the other and undo once. |
| `smoothstep` edges | **Swap edges** produces an increasing fade. **Make fade descend** preserves the decreasing direction. Equal edges should offer a hard cutoff. |
| `normalize(direction)` | **Assign result to direction** evaluates the call once. A read-only argument should have no assignment fix. |
| `clamp` bounds | Preview **Swap bounds**. Suppress this statement instead, then remove the suppression. Other warnings should remain. |
| A mixed swizzle | Replace `direction` in the color constructor with `direction.xgb`. Compare equivalent selector families. A write to `direction.xx` should explain the repeated component without guessing a replacement. |

## Check project behavior

1. In a new `.frag` file containing only `void main() {}`, use **Configure variant version…** on the missing version warning. The Shader Variants window should show that file. Closing the window without applying changes should leave the source and project configuration untouched.
2. Open **Settings → Languages & Frameworks → GLSL Support**. Change an Editor preference and an include directory. Reset only Includes, then cancel the dialog. Reopen it and check the original values.
3. Turn on includes in a scratch project with two writable search directories. Try creating a missing header from a quoted include and an angle-bracket include. Only the quoted form should offer the shader's own directory unless you explicitly configured it. Cancel once before creating a file.
4. Open **Editor → Inspections → GLSL**, customize one severity in a project scope and restart. Check that unrelated rules and scope settings remain unchanged.
5. Try the same shader under two variants. Change a macro or edit an included file while a preview is open. A stale preview must never overwrite newer work. Check that an unresolved compiler error still appears when a local inspection is suppressed.

The plugin can prove only the cases described in the [catalog](plan-1.5.md#inspection-catalog). Runtime texture sizes, uniform values and the intended appearance of a shader still need review in the application.
