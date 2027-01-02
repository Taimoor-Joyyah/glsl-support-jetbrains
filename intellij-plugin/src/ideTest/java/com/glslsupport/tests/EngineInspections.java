package com.glslsupport.tests;

import static com.glslsupport.tests.IdeSmoke.check;

import com.glslsupport.bridge.NativeCompiler;
import com.glslsupport.ide.*;
import com.glslsupport.lang.*;
import com.glslsupport.lang.Formatting.*;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiManager;
import java.nio.file.*;
import java.util.*;

/** Optional -ShaderProject regression. All mutations live in copies of compiler requests. */
final class EngineInspections {
    private static final String GOOD = """
        float inspectionProbe(float x) {
            float t = clamp(x, 0.0, 1.0);
            vec3 n = normalize(vec3(1.0));
            float w = 1.0 / 2.0;
            return n.x + t + w + smoothstep(0.0, 1.0, x);
        }
        """;
    private static final String BAD = """
        float inspectionProbe(float x) {
            float t = clamp(x, 1.0, 0.0);
            vec3 n = normalize(vec3(0.0));
            float w = 1 / 2;
            return n.x + t + w + smoothstep(1.0, 0.0, x);
        }
        """;
    private static final List<String> EXPECTED =
        List.of("GlslClampBounds", "GlslIntegerDivision", "GlslSmoothstepEdges", "GlslZeroNormalize");
    private final CompilerSupport compiler;
    private final Map<String,Set<String>> covered = new TreeMap<>();
    private int cases, requests;

    private EngineInspections(Project p) {
        compiler = p.getService(CompilerSupport.class);
    }
    static String verify(Project project, Path root) throws Exception {
        var test = new EngineInspections(project);
        var styles = styles();
        int formatted = 0;
        for (String folder : List.of("Engine/resources/shaders", "Tests/Engine/Rendering/Fixtures")) {
            try (var paths = Files.walk(root.resolve(folder))) {
                for (var path : paths.filter(Files::isRegularFile).sorted().toList()) {
                    boolean shader = ShaderConfig.Stage.fromPath(path.toString()).isPresent();
                    if (!shader && !path.toString().endsWith(".glsl") && !path.toString().endsWith(".glslh")) continue;
                    verifyStyles(path, Files.readString(path), styles);
                    formatted++;
                    if (!shader) continue;
                    var vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
                    String key = Workspace.path(root.relativize(path).toString());
                    var requests = ReadAction.nonBlocking(() -> {
                        var file = Objects.requireNonNull(PsiManager.getInstance(project).findFile(Objects.requireNonNull(vf)));
                        var options = Settings.of(project).getState().files.get(key);
                        var ids = options == null || options.variants.isEmpty() ? List.of("Default")
                            : options.variants.stream().map(v -> v.id).toList();
                        return ids.stream().map(id -> CompilerSupport.request(file, id, NativeCompiler.Operation.CHECK))
                            .toList();
                    }).inSmartMode(project).withDocumentsCommitted(project).executeSynchronously();
                    for (var request : requests) test.verify(request);
                }
            }
        }
        for (String name : Settings.of(project).pipelines().keySet()) {
            var request = ReadAction.nonBlocking(() -> CompilerSupport.pipeline(project, name))
                .inSmartMode(project).withDocumentsCommitted(project).executeSynchronously();
            test.verify(request);
        }
        for (String key : List.of("MESH_VARIANT", "GEOMETRY_DEPTH_ONLY", "TONE_MAPPING_VARIANT")) {
            var expected = key.equals("GEOMETRY_DEPTH_ONLY") ? Set.of("0", "1") : Set.of("1", "2", "3");
            check(test.covered.getOrDefault(key, Set.of()).containsAll(expected), "missing cases " + key + test.covered);
        }
        return test.cases + " inspection cases across " + test.requests + " compiler requests " + test.covered +
            ", " + formatted + " files formatted in " + styles.size() + " styles";
    }
    private static List<Style> styles() {
        var styles = new ArrayList<Style>();
        var defaults = Style.defaults(4, false);
        styles.add(defaults);
        for (Brace brace : Brace.values()) {
            for (boolean compact : List.of(true, false)) {
                styles.add(new Style(new Indent(2, 6, true, 4, true, true, compact),
                    new Blocks(brace, brace, brace, true, true, 0, 2),
                    compact ? EnumSet.noneOf(Space.class) : EnumSet.allOf(Space.class), defaults.spacedControls()));
            }
        }
        return styles;
    }
    private static List<String> significant(String source) {
        return Lexer.tokens(source).stream().filter(t -> t.kind() != Lexer.Kind.SPACE)
            .map(t -> t.kind() + ":" + t.text()).toList();
    }
    private static void verifyStyles(Path path, String source, List<Style> styles) {
        var tokens = significant(source);
        for (Style style : styles) {
            ProgressManager.checkCanceled();
            String formatted = Formatting.format(source, 0, source.length(), style).apply(source);
            String again = Formatting.format(formatted, 0, formatted.length(), style).apply(formatted);
            check(tokens.equals(significant(formatted)), "Formatter changed tokens in " + path + " " + style);
            check(formatted.equals(again), "Second format changed " + path + " " + style);
        }
    }
    private void verify(NativeCompiler.Request request) {
        ProgressManager.checkCanceled();
        var models = new LinkedHashMap<String, Syntax>();
        request.headers().forEach((path, text) -> models.put(path, new Syntax(text)));
        var changed = new ArrayList<NativeCompiler.Unit>();
        for (var unit : request.units()) {
            String path = unit.path();
            var expr = new StringBuilder("1");
            for (String name : List.of("MESH_VARIANT", "GEOMETRY_DEPTH_ONLY", "TONE_MAPPING_VARIANT")) {
                var value = unit.config().defines().get(name);
                if (value == null) continue;
                covered.computeIfAbsent(name, k -> new TreeSet<>()).add(value);
                expr.append(" && (").append(name).append(" == ").append(value).append(")");
            }
            var original = findings(request, unit, models, unit.text());
            for (boolean active : List.of(false, true)) {
                String source = unit.text() + "\n#if " + expr + "\n" + (active ? BAD : GOOD)
                    + "#else\n" + (active ? GOOD : BAD) + "#endif\n";
                var results = findings(request, unit, models, source);
                var existing = results.stream().filter(f -> f.start() < unit.text().length()).toList();
                var added = results.stream().filter(f -> f.start() >= unit.text().length())
                    .map(f -> f.rule().id()).sorted().toList();
                check(existing.equals(original), "probe changed existing findings in " + path);
                check(added.equals(active ? EXPECTED : List.of()), "probe " + path + " " + expr + " " + active + added);
                if (active) changed.add(new NativeCompiler.Unit(path, source, unit.config()));
                cases++;
            }
        }
        var result = compiler.analyze(new NativeCompiler.Request(request.vulkan(), request.operation(), changed,
            request.headers(), request.includeRoots(), request.includesEnabled()));
        check(result.success(), "compiler rejected inspection probe in " + changed.getFirst().path() + result.log());
        requests++;
    }
    private static List<Editing.Finding> findings(NativeCompiler.Request request, NativeCompiler.Unit unit,
                                                   Map<String,Syntax> headers, String text) {
        var sources = new LinkedHashMap<>(headers);
        sources.put(unit.path(), new Syntax(text));
        var graph = new Workspace(sources, request.includeRoots(), unit.config(), unit.path(), request.includesEnabled());
        return graph.inspections(unit.path(), ProgressManager::checkCanceled);
    }
}
