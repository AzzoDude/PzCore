package com.pzcore.agent.transform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import zombie.fixture.FaithfulTarget;

class RetransformTest {
    private static final String TARGET_NAME = "zombie.fixture.FaithfulTarget";
    private static final String TARGET = "zombie/fixture/FaithfulTarget";
    private static final ClassLoader LOADER = RetransformTest.class.getClassLoader();

    @Test
    void retransplantUsesCachedOriginalBytes() throws Exception {
        var transformer = transformer(overrideRegistry(), null);
        var original = readClass(TARGET + ".class");

        var first = transformer.transform(null, LOADER, TARGET, null, null, original);
        assertNotNull(first);
        assertEquals(1011, renderCalls(load(first)));

        // A retransform pass supplies the already-transformed bytes; they must be ignored
        // in favour of the cached original, or hooks would apply twice.
        var second = transformer.transform(null, LOADER, TARGET, FaithfulTarget.class, null, new byte[] {1, 2, 3});
        assertNotNull(second);
        assertEquals(1011, renderCalls(load(second)));
    }

    @Test
    void retransformWithoutCachedOriginalKeepsCurrentDefinition() throws Exception {
        var transformer = transformer(overrideRegistry(), null);

        var result =
                transformer.transform(null, LOADER, TARGET, FaithfulTarget.class, null, readClass(TARGET + ".class"));

        assertNull(result);
    }

    @Test
    void legacyOnlyClassesAreNotCachedForRetransform() throws Exception {
        var legacy = new MethodHook(
                "com/pzcore/fixture/ModHook",
                "enter",
                "(Lzombie/fixture/FaithfulTarget;)V",
                List.of("render"),
                "()",
                "()V",
                false,
                MethodHook.Phase.ENTER);
        var transformer = transformer(new HookRegistry(Map.of(TARGET, List.of(legacy))), null);

        assertNotNull(transformer.transform(null, LOADER, TARGET, null, null, readClass(TARGET + ".class")));
        assertNull(
                transformer.transform(null, LOADER, TARGET, FaithfulTarget.class, null, readClass(TARGET + ".class")));
    }

    @Test
    void recordsRedefinedHookClassBytes() throws Exception {
        var redefined = new ArrayList<String>();
        var transformer = transformer(overrideRegistry(), (name, bytes) -> redefined.add(name));
        var hookBytes = readClass("com/pzcore/fixture/FaithfulHooks.class");

        // Initial loads are not redefinitions.
        transformer.transform(null, LOADER, TARGET, null, null, readClass(TARGET + ".class"));
        assertTrue(redefined.isEmpty());

        var result = transformer.transform(
                null, LOADER, "com/pzcore/fixture/FaithfulHooks", FaithfulTarget.class, null, hookBytes);

        assertNull(result);
        assertEquals(List.of("com/pzcore/fixture/FaithfulHooks"), redefined);
    }

    private static int renderCalls(Class<?> type) throws Exception {
        var instance = type.getConstructor().newInstance();
        type.getMethod("render").invoke(instance);
        return type.getField("calls").getInt(instance);
    }

    private static HookRegistry overrideRegistry() {
        var hook = new MethodHook(
                "com/pzcore/fixture/FaithfulHooks",
                "render",
                "()V",
                List.of("render"),
                "()",
                "()V",
                false,
                MethodHook.Phase.AROUND,
                0,
                MethodHook.Style.OVERRIDE);
        return new HookRegistry(Map.of(TARGET, List.of(hook)));
    }

    private static PzCoreTransformer transformer(
            HookRegistry registry, java.util.function.BiConsumer<String, byte[]> onRedefined) {
        return new PzCoreTransformer(
                registry,
                new HookInjector(message -> {}),
                new TransformStats(false),
                message -> {},
                self -> {},
                onRedefined);
    }

    private static Class<?> load(byte[] bytes) throws ClassNotFoundException {
        var loader = new FixtureLoader(Map.of(TARGET_NAME, bytes));
        return loader.loadClass(TARGET_NAME);
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = RetransformTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    private static final class FixtureLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        FixtureLoader(Map<String, byte[]> classes) {
            super(RetransformTest.class.getClassLoader());
            this.classes = Map.copyOf(classes);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            var bytes = classes.get(name);
            if (bytes == null) {
                return super.loadClass(name, resolve);
            }
            var loaded = findLoadedClass(name);
            if (loaded == null) {
                loaded = defineClass(name, bytes, 0, bytes.length);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }
}
