package com.pzcore.agent.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.fixture.TestTarget;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

class PzCoreTransformerTest {
    private static final String TARGET = "com/pzcore/fixture/TestTarget";
    private static final ClassLoader LOADER = PzCoreTransformerTest.class.getClassLoader();
    private static final MethodHook HOOK = new MethodHook(
            "com/pzcore/fixture/ModHook",
            "enter",
            "(Lzombie/fixture/AgentTarget;)V",
            List.of("render"),
            "()",
            "()V",
            false,
            MethodHook.Phase.ENTER);

    @Test
    void skipsNullInputs() {
        var transformer = transformer(HookRegistry.EMPTY, false);

        assertNull(transformer.transform(null, null, null, null, null, null));
        assertNull(transformer.transform(null, LOADER, TARGET, null, null, null));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void skipsJdkAndAgentClasses() {
        var transformer = transformer(registry("java/lang/System", "com/pzcore/agent/PzCoreAgent"), false);
        var invalid = new byte[] {1, 2, 3};

        assertNull(transformer.transform(null, LOADER, "java/lang/System", null, null, invalid));
        assertNull(transformer.transform(null, LOADER, "com/pzcore/agent/PzCoreAgent", null, null, invalid));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void skipsUnknownClasses() {
        var transformer = transformer(registry(TARGET), false);

        assertNull(transformer.transform(null, LOADER, "com/example/Unknown", null, null, new byte[] {1, 2, 3}));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void parsesTargetClassWithoutChangingIt() throws IOException {
        var transformer = transformer(registry(TARGET), false);

        assertNull(transformer.transform(null, LOADER, TARGET, null, null, readClass()));
        assertFalse(transformer.isDisabled());
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void disablesAfterRepeatedFailures() {
        var transformer = transformer(registry(TARGET), false);
        var invalid = new byte[] {0, 1, 2};

        for (var i = 0; i < PzCoreTransformer.MAX_FAILURES; i++) {
            assertNull(transformer.transform(null, LOADER, TARGET, null, null, invalid));
        }

        assertTrue(transformer.isDisabled());
        assertEquals(PzCoreTransformer.MAX_FAILURES, transformer.failureCount());
        assertNull(transformer.transform(null, LOADER, TARGET, null, null, invalid));
        assertEquals(PzCoreTransformer.MAX_FAILURES, transformer.failureCount());
    }

    @Test
    void emptyRegistryNeverParses() {
        var transformer = transformer(HookRegistry.EMPTY, true);
        var invalid = new byte[] {1, 2, 3};

        for (var i = 0; i < 2000; i++) {
            assertNull(transformer.transform(null, LOADER, "com/example/Class" + i, null, null, invalid));
        }
        assertNull(transformer.transform(null, LOADER, TARGET, null, null, invalid));

        var snapshot = transformer.stats();
        assertEquals(2001, snapshot.callbacks());
        assertEquals(0, snapshot.nameHits());
        assertEquals(0, snapshot.parses());
        assertEquals(0, snapshot.injections());
        assertEquals(0, snapshot.failures());
    }

    @Test
    void statsCountNameHitsAndParses() throws IOException {
        var transformer = transformer(registry(TARGET), true);

        assertNull(transformer.transform(null, LOADER, TARGET, null, null, readClass()));
        assertNull(transformer.transform(null, LOADER, "com/example/Unknown", null, null, new byte[] {1}));

        var snapshot = transformer.stats();
        assertEquals(2, snapshot.callbacks());
        assertEquals(1, snapshot.nameHits());
        assertEquals(1, snapshot.parses());
        assertEquals(0, snapshot.injections());
    }

    @Test
    void statsAreSilentWhenDisabled() {
        var stats = new TransformStats(false);

        stats.callback();
        stats.nameHit();
        stats.parse();
        stats.injection();
        stats.failure();

        assertEquals(new TransformStats.Snapshot(0, 0, 0, 0, 0), stats.snapshot());
    }

    private static PzCoreTransformer transformer(HookRegistry registry, boolean stats) {
        AgentLogger logger = message -> {};
        return new PzCoreTransformer(registry, new HookInjector(logger), new TransformStats(stats), logger, self -> {});
    }

    private static HookRegistry registry(String... classNames) {
        var hooks = new HashMap<String, List<MethodHook>>();
        for (var className : classNames) {
            hooks.put(className, List.of(HOOK));
        }
        return new HookRegistry(hooks);
    }

    private static byte[] readClass() throws IOException {
        try (InputStream stream = TestTarget.class.getResourceAsStream("TestTarget.class")) {
            assertNotNull(stream);
            return stream.readAllBytes();
        }
    }
}
