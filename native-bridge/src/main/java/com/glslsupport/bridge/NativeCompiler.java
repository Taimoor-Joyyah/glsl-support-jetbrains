package com.glslsupport.bridge;

import com.glslsupport.lang.ShaderConfig;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public final class NativeCompiler {
    public static final String INCLUDES_DISABLED = "GLSL #include support is disabled";
    public enum Operation { CHECK, SPIRV, LAYOUT, LINK, TRACE }
    public record Unit(String path, String text, ShaderConfig.Effective config) {}
    public record Request(int vulkan, Operation operation, List<Unit> units, Map<String, String> headers,
        List<String> includeRoots, boolean includesEnabled) {
        public Request(int vulkan, Operation operation, List<Unit> units, Map<String, String> headers,
                       List<String> includeRoots) {
            this(vulkan, operation, units, headers, includeRoots, false);
        }
        public Request {
            units = List.copyOf(units);
            headers = includesEnabled ? Map.copyOf(headers) : Map.of();
            includeRoots = includesEnabled ? List.copyOf(includeRoots) : List.of();
        }
    }
    public record Diagnostic(String severity, String file, int line, int column, String message) {}
    public record Line(String file, int line) {}
    public record SourceMap(Map<Integer, Line> instructions, Map<Line, Integer> firstInstruction) {}
    public record TraceEvent(String file, int line, int depth, String kind, String name, String value) {}
    public record Result(boolean success, String log, String assembly, String layout, int[] words,
                         List<String> stageLogs, String linkLog, List<TraceEvent> trace) {
        public Result(boolean success, String log, String assembly, String layout, int[] words) {
            this(success, log, assembly, layout, words, List.of(), "", List.of());
        }
        public List<Diagnostic> diagnostics(String fallback) {
            var result = new ArrayList<Diagnostic>();
            for (String line : diagnosticLines(log)) {
                var match = MESSAGE.matcher(line);
                if (match.matches()) {
                    String message = match.group(5).strip();
                    if (!summary(message))
                        result.add(
                            new Diagnostic(match.group(1), match.group(2).equals("0") ? fallback : match.group(2),
                                Integer.parseInt(match.group(3)),
                                match.group(4) == null ? 0 : Integer.parseInt(match.group(4)), message));
                } else if ((line.startsWith("ERROR:") || line.startsWith("WARNING:")) && !summary(line))
                    result.add(new Diagnostic(line.startsWith("ERROR") ? "ERROR" : "WARNING", fallback, 1, 0,
                        line.substring(line.indexOf(':') + 1).strip()));
            }
            return result;
        }
        static boolean summary(String s) {
            return s.contains("compilation errors.") || s.contains("compilation error.")
                || s.contains("No code generated") || s.isBlank();
        }
        // glslang stops scanning at the first forbidden directive. If it was inside a conditional,
        // the unread #endif can produce a second error. Keep the full original log for the inspector.
        static String[] diagnosticLines(String log) {
            String[] lines = log.split("\\R");
            if (!log.contains(INCLUDES_DISABLED)) return lines;
            String file = null, row = null;
            for (int i = 0; i < lines.length; i++) {
                var match = MESSAGE.matcher(lines[i]);
                if (!match.matches() || !match.group(1).equals("ERROR")) {
                    file = null;
                    continue;
                }
                String message = match.group(5).strip();
                if (message.equals("'#include' : " + INCLUDES_DISABLED)) {
                    file = match.group(2);
                    row = match.group(3);
                } else if (match.group(2).equals(file) && match.group(3).equals(row)
                    && (message.equals("'' : missing #endif") || message.equals("'' : compilation terminated"))) {
                    lines[i] = "";
                } else {
                    file = null;
                }
            }
            return lines;
        }
        public Map<Integer, Line> instructions() {
            return sourceMap().instructions();
        }
        public SourceMap sourceMap() {
            var files = new HashMap<String, String>();
            var map = new LinkedHashMap<Integer, Line>();
            var first = new HashMap<Line, Integer>();
            Line current = null;
            int i = 0;
            for (String line : assembly.split("\n", -1)) {
                var path = SPV_STRING.matcher(line);
                if (path.matches())
                    files.put(path.group(1), path.group(2).replace("\\\\", "\\"));
                var loc = SPV_LINE.matcher(line);
                if (loc.matches()) {
                    String file = files.get(loc.group(1));
                    current = file == null ? null : new Line(file, Integer.parseInt(loc.group(2)));
                    if (current != null) first.putIfAbsent(current, i);
                } else if (line.strip().equals("OpNoLine") || line.strip().equals("OpFunctionEnd"))
                    current = null;
                if (current != null)
                    map.put(i, current);
                i++;
            }
            return new SourceMap(map, first);
        }
    }
    static final Pattern MESSAGE = Pattern.compile("^(ERROR|WARNING): (.+?):(\\d+):(?:(\\d+):)?\\s*(.*)$");
    private static final Pattern SPV_STRING = Pattern.compile("\\s*(%\\S+)\\s*=\\s*OpString\\s+\"(.*)\"\\s*");
    private static final Pattern SPV_LINE = Pattern.compile("\\s*OpLine\\s+(%\\S+)\\s+(\\d+)\\s+\\d+\\s*");
    private static volatile boolean loaded;
    private static native int abi();
    private static native byte[] invoke(byte[] input);
    private NativeCompiler() {}
    // The IDE may run under translation, so use the JVM's architecture, never the host CPU.
    static String bundledPath(String os, String arch) {
        String system = os.toLowerCase(Locale.ROOT);
        String cpu = switch (arch.toLowerCase(Locale.ROOT)) {
            case "x86_64", "amd64", "x64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> "";
        };
        if (!cpu.isEmpty()) {
            if (system.startsWith("windows"))
                return "native/win-" + cpu + "/glsl_support.dll";
            if (system.equals("linux"))
                return "native/linux-" + cpu + "/libglsl_support.so";
            if (system.equals("mac os x") || system.equals("macos") || system.equals("darwin"))
                return "native/mac-" + cpu + "/libglsl_support.dylib";
        }
        throw new UnsatisfiedLinkError("Unsupported GLSL compiler platform for this IDE runtime: " + os + " " + arch);
    }
    public static void loadBundled(Path jar) {
        if (loaded)
            return;
        String os = System.getProperty("os.name"), arch = System.getProperty("os.arch");
        Path library = jar.resolveSibling(bundledPath(os, arch));
        try {
            load(library);
        } catch (UnsatisfiedLinkError cause) {
            var error = new UnsatisfiedLinkError("Cannot load the GLSL compiler for " + os + " " + arch +
                " from " + library + ". Install the package matching your IDE runtime. " + cause.getMessage());
            error.initCause(cause);
            throw error;
        }
    }
    public static synchronized void load(Path library) {
        if (loaded)
            return;
        System.load(library.toAbsolutePath().toString());
        int version = abi();
        if (version != 3)
            throw new UnsatisfiedLinkError("Unsupported GLSL compiler ABI " + version +
                " (expected 3). Reinstall the matching GLSL Support plugin and restart the IDE.");
        loaded = true;
    }
    public static Result compile(Request request) {
        if (!loaded)
            throw new IllegalStateException("The bundled GLSL compiler is unavailable");
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(request.vulkan);
            out.writeInt(request.operation.ordinal());
            out.writeInt(request.includesEnabled ? 1 : 0);
            out.writeInt(request.units.size());
            for (var unit : request.units) {
                write(out, unit.path);
                write(out, unit.text);
                var config = unit.config;
                out.writeInt(config.stage().ordinal());
                out.writeInt(config.version());
                write(out, config.profile());
                out.writeInt(config.defines().size());
                for (var def : config.defines().entrySet()) {
                    write(out, def.getKey());
                    write(out, def.getValue());
                }
            }
            out.writeInt(request.headers.size());
            for (var h : request.headers.entrySet()) {
                write(out, h.getKey());
                write(out, h.getValue());
            }
            out.writeInt(request.includeRoots.size());
            for (var root : request.includeRoots) write(out, root);
            var result = new DataInputStream(new ByteArrayInputStream(invoke(bytes.toByteArray())));
            boolean success = result.readInt() != 0;
            String log = read(result), assembly = read(result), layout = read(result);
            int[] words = new int[count(result, 4)];
            for (int i = 0; i < words.length; i++) words[i] = result.readInt();
            var stageLogs = new ArrayList<String>();
            String linkLog = "";
            if (request.operation == Operation.LINK) {
                for (var unit : request.units) stageLogs.add(read(result));
                linkLog = read(result);
            }
            var trace = new ArrayList<TraceEvent>();
            if (request.operation == Operation.TRACE) {
                int events = count(result, 24);
                for (int i = 0; i < events; i++)
                    trace.add(new TraceEvent(read(result), result.readInt(), result.readInt(),
                        read(result), read(result), read(result)));
            }
            if (result.available() != 0)
                throw new IOException("Trailing native result data");
            return new Result(success, log, assembly, layout, words, List.copyOf(stageLogs),
                linkLog, List.copyOf(trace));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    private static void write(DataOutputStream out, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(b.length);
        out.write(b);
    }
    private static int count(DataInputStream in, int minimumSize) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > in.available() / minimumSize)
            throw new IOException("Invalid native result length");
        return length;
    }
    private static String read(DataInputStream in) throws IOException {
        int length = count(in, 1);
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }
    public static int offset(String text, int line, int byteColumn) {
        int start = 0;
        for (int l = 1; l < line; l++) {
            int next = text.indexOf('\n', start);
            if (next < 0)
                return text.length();
            start = next + 1;
        }
        int pos = start, bytes = 1;
        while (pos < text.length() && text.charAt(pos) != '\n' && bytes < byteColumn) {
            int cp = text.codePointAt(pos);
            int width = cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            if (bytes + width > byteColumn)
                break;
            bytes += width;
            pos += Character.charCount(cp);
        }
        return pos;
    }
}
