package com.glslsupport.bridge;
import static org.junit.jupiter.api.Assertions.*;

import com.glslsupport.lang.ShaderConfig;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
class CacheTest {
    @Test
    void headerAccessIsPartOfTheCacheKeyEvenWithoutSearchRootsOrHeaders() {
        var unit = new NativeCompiler.Unit("s.vert", "void main(){}", BridgeTest.C);
        var off = new NativeCompiler.Request(0, NativeCompiler.Operation.CHECK, List.of(unit),
            Map.of("unread.glslh", "#error unread"), List.of("unread"));
        var on = new NativeCompiler.Request(0, NativeCompiler.Operation.CHECK, List.of(unit), Map.of(), List.of(), true);
        assertFalse(off.includesEnabled());
        assertTrue(off.headers().isEmpty());
        assertTrue(off.includeRoots().isEmpty());
        var calls = new AtomicInteger();
        var cache = new AnalysisCache(1 << 20, r -> {
            calls.incrementAndGet();
            return new NativeCompiler.Result(r.includesEnabled(), "", "", "", new int[0]);
        });
        for (var request : List.of(off, on, off, on))
            assertEquals(request.includesEnabled(), cache.analyze(request).success());
        assertEquals(2, calls.get());
    }

    @Test
    void editsOnlyInvalidateDependentSnapshots() {
        var calls = new AtomicInteger();
        var c = new AnalysisCache(1 << 20, r -> {
            calls.incrementAndGet();
            return new NativeCompiler.Result(true, "", "", "", new int[0]);
        });
        var u = new NativeCompiler.Unit(
            "a.vert", "void main(){}", new ShaderConfig.Effective(ShaderConfig.Stage.VERTEX, 0, 0, "", Map.of()));
        var independent =
            new NativeCompiler.Request(0, NativeCompiler.Operation.CHECK, List.of(u), Map.of(), List.of());
        var before = new NativeCompiler.Request(
            0, NativeCompiler.Operation.CHECK, List.of(u), Map.of("inc", "1"), List.of(), true);
        var after = new NativeCompiler.Request(
            0, NativeCompiler.Operation.CHECK, List.of(u), Map.of("inc", "2"), List.of(), true);
        c.analyze(independent);
        c.analyze(before);
        c.analyze(after);
        c.analyze(independent);
        c.analyze(after);
        assertEquals(3, calls.get());
    }
}
