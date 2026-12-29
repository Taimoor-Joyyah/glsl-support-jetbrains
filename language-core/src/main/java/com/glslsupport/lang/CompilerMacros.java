package com.glslsupport.lang;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** glslang 16.7 TParseVersions::getPreamble for GLSL source checks, links and traces. */
final class CompilerMacros {
    private CompilerMacros() {}
    private static final Pattern VERSION =
        Pattern.compile("#\\s*version\\s+(\\d{3})\\b(?:\\s+(core|compatibility|es)\\b)?");
    // predefined.tsv records each capability's minimum desktop and ES versions. Zero means unavailable.
    private record Capability(String name, int desktop, int es) {}
    private static final List<Capability> CAPABILITIES = capabilities();
    private static List<Capability> capabilities() {
        var result = new ArrayList<Capability>();
        try (var reader = new BufferedReader(new InputStreamReader(
                 Objects.requireNonNull(CompilerMacros.class.getResourceAsStream("/glsl/predefined.tsv")),
                 StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                var fields = line.split("\t");
                result.add(new Capability(fields[0], Integer.parseInt(fields[1]), Integer.parseInt(fields[2])));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.copyOf(result);
    }
    static void add(Map<String, String> values, String source, int version, String profile, ShaderConfig.Stage stage) {
        if (version <= 0) {
            version = 110;
            profile = "";
            for (int pos = 0; pos < source.length();) {
                var token = Lexer.next(source, pos, source.length());
                pos = token.end();
                if (token.trivia()) continue;
                var directive = VERSION.matcher(token.text().replaceAll("/\\*.*?\\*/", " "));
                if (directive.lookingAt()) {
                    version = Integer.parseInt(directive.group(1));
                    profile = directive.group(2);
                }
                break;
            }
        }
        // These versions unambiguously identify ES, even if the profile token is still being typed.
        boolean es = version == 100 || version == 300 || version == 310 || version == 320;
        values.put("__VERSION__", Integer.toString(version));
        if (es) {
            values.put("GL_ES", "1");
        } else {
            if (version >= 150) {
                values.put("GL_core_profile", "1");
                if ("compatibility".equals(profile)) values.put("GL_compatibility_profile", "1");
            }
            if (!values.containsKey("VULKAN")) values.put("GL_ARB_bindless_texture", "1");
            if (stage != null) values.put(stageMacro(stage), "1");
        }
        // GL_GOOGLE_include_directive advertises compiler support, even when header access is off.
        for (var cap : CAPABILITIES) {
            int minimum = es ? cap.es : cap.desktop;
            if (minimum != 0 && version >= minimum) values.put(cap.name, "1");
        }
    }
    private static String stageMacro(ShaderConfig.Stage stage) {
        return switch (stage) {
            case TESS_CONTROL -> "GL_TESSELLATION_CONTROL_SHADER";
            case TESS_EVAL -> "GL_TESSELLATION_EVALUATION_SHADER";
            case RAYGEN -> "GL_RAY_GENERATION_SHADER_EXT";
            case VERTEX, GEOMETRY, FRAGMENT, COMPUTE -> "GL_" + stage + "_SHADER";
            default -> "GL_" + stage + "_SHADER_EXT";
        };
    }
}
