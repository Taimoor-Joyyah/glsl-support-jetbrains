package com.glslsupport.bridge;

import com.glslsupport.lang.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Exercise the installed library path and all JNI operations outside an IDE. */
public class PackagedCheck {
    public static void main(String[] args) throws Exception {
        var jar = Path.of(NativeCompiler.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var library = NativeCompiler.bundledPath(System.getProperty("os.name"), System.getProperty("os.arch"));
        if (args.length != 1 || !Files.isSameFile(jar.resolveSibling(library), Path.of(args[0])))
            throw new AssertionError("IDE runtime selected " + library + ", expected " + List.of(args));
        NativeCompiler.loadBundled(jar);
        int operations = 0;
        String prefix = System.getProperty("os.name").startsWith("Windows") ? "C:/" : "/";
        String root = prefix + "Shaders 项目/scene.vert", header = prefix + "Shaders 项目/α.glslh";
        String inner = prefix + "common dir/色.glsl";
        for (String nl : List.of("\n", "\r\n")) {
            String shader = String.join(nl, "#version 460", "// 😀", "#if 0", "#include \"α.glslh\"", "#endif",
                "#include \"α.glslh\"", "void main(){gl_Position=vec4(exposure);}", "");
            var heads = Map.of(header, "#include <色.glsl>" + nl, inner, "const float exposure=0.5;" + nl);
            var roots = List.of(prefix + "common dir");
            for (int target : List.of(0, 10, 11, 12, 13, 14)) {
                var cfg = new ShaderConfig.Effective(ShaderConfig.Stage.VERTEX, target, 0, "", Map.of());
                var unit = new NativeCompiler.Unit(root, shader, cfg);
                for (boolean enabled : List.of(false, true, false, true)) {
                    var graph = new Workspace(Map.of(root, new Syntax(shader), header, new Syntax(heads.get(header)),
                        inner, new Syntax(heads.get(inner))), roots, cfg, root, enabled);
                    if (graph.visible(root).size() != (enabled ? 3 : 1)
                        || graph.resolve(root, shader.indexOf("exposure")).size() != (enabled ? 1 : 0))
                        throw new AssertionError(graph.visible(root));
                    for (var op : NativeCompiler.Operation.values()) {
                        var request = new NativeCompiler.Request(target, op, List.of(unit), heads, roots, enabled);
                        var result = NativeCompiler.compile(request);
                        if (result.success() != enabled)
                            throw new AssertionError(op + " " + target + " " + result.log());
                        if (!enabled && (!result.log().contains(NativeCompiler.INCLUDES_DISABLED)
                            || result.diagnostics(root).stream().noneMatch(d -> d.line() == 6)))
                            throw new AssertionError(result.log());
                        operations++;
                    }
                }
            }
        }
        System.out.printf("PASS %d compiler operations on %s %s%n", operations,
            System.getProperty("os.name"), System.getProperty("os.arch"));
    }
}
