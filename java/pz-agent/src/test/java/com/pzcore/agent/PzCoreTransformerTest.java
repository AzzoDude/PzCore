package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.fixture.TestTarget;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PzCoreTransformerTest {
    private static final String TARGET = "com/pzcore/fixture/TestTarget";
    private static final ClassLoader LOADER = PzCoreTransformerTest.class.getClassLoader();

    @Test
    void skipsNullInputs() {
        var transformer = new PzCoreTransformer(Set.of(TARGET), null);

        assertNull(transformer.transform(null, null, null, null, null, null));
        assertNull(transformer.transform(null, LOADER, TARGET, null, null, null));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void skipsJdkAndAgentClasses() {
        var transformer = new PzCoreTransformer(Set.of("java/lang/System", "com/pzcore/agent/PzCoreAgent"), null);
        var invalid = new byte[] {1, 2, 3};

        assertNull(transformer.transform(null, LOADER, "java/lang/System", null, null, invalid));
        assertNull(transformer.transform(null, LOADER, "com/pzcore/agent/PzCoreAgent", null, null, invalid));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void skipsUnknownClasses() {
        var transformer = new PzCoreTransformer(Set.of(TARGET), null);

        assertNull(transformer.transform(null, LOADER, "com/example/Unknown", null, null, new byte[] {1, 2, 3}));
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void parsesAllowlistedClassWithoutChangingIt() throws IOException {
        var transformer = new PzCoreTransformer(Set.of(TARGET), null);

        assertNull(transformer.transform(null, LOADER, TARGET, null, null, readClass()));
        assertFalse(transformer.isDisabled());
        assertEquals(0, transformer.failureCount());
    }

    @Test
    void disablesAfterRepeatedFailures() {
        var transformer = new PzCoreTransformer(Set.of(TARGET), null);
        var invalid = new byte[] {0, 1, 2};

        for (var i = 0; i < PzCoreTransformer.MAX_FAILURES; i++) {
            assertNull(transformer.transform(null, LOADER, TARGET, null, null, invalid));
        }

        assertTrue(transformer.isDisabled());
        assertEquals(PzCoreTransformer.MAX_FAILURES, transformer.failureCount());
        assertNull(transformer.transform(null, LOADER, TARGET, null, null, invalid));
        assertEquals(PzCoreTransformer.MAX_FAILURES, transformer.failureCount());
    }

    private static byte[] readClass() throws IOException {
        try (InputStream stream = TestTarget.class.getResourceAsStream("TestTarget.class")) {
            assertNotNull(stream);
            return stream.readAllBytes();
        }
    }
}
