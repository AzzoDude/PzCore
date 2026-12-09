package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class HookInjectorTest {
    private static final String TARGET_NAME = "zombie.fixture.AgentTarget";
    private static final String TARGET = "zombie/fixture/AgentTarget";
    private static final String HOOK = "com/pzcore/fixture/ModHook";

    @Test
    void injectsEnterAtMethodEntry() throws Exception {
        var transformed = inject(hook("render", "()V", "enter"));

        var type = load(transformed);
        var instance = type.getConstructor().newInstance();
        type.getMethod("render").invoke(instance);

        assertEquals(11, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsMultipleHooks() throws Exception {
        var transformed = HookInjector.inject(
                TARGET,
                readClass(TARGET + ".class"),
                List.of(hook("render", "()V", "enter"), hook("render", "()V", "enterTwice")));

        var type = load(transformed);
        var instance = type.getConstructor().newInstance();
        type.getMethod("render").invoke(instance);

        assertEquals(31, type.getField("calls").getInt(instance));
    }

    @Test
    void ignoresIneligibleMethods() throws IOException {
        var hooks = List.of(
                hook("<init>", "()V", "enter"), hook("statik", "()V", "enter"), hook("render", "(I)V", "enter"));

        assertNull(HookInjector.inject(TARGET, readClass(TARGET + ".class"), hooks));
    }

    @Test
    void hookFailureDoesNotEscape() throws Exception {
        var transformed = inject(hook("render", "()V", "explode"));

        var type = load(transformed);
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("render").invoke(instance));
        assertEquals(1, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsExitBeforeEveryReturn() throws Exception {
        var transformed = HookInjector.inject(
                TARGET,
                readClass(TARGET + ".class"),
                List.of(new MethodHook(HOOK, "renderWithReturns", "()V", Optional.empty(), Optional.of("exit"))));
        assertNotNull(transformed);

        var type = load(transformed);
        var first = type.getConstructor().newInstance();
        type.getField("branch").setInt(first, 0);
        type.getMethod("renderWithReturns").invoke(first);

        var second = type.getConstructor().newInstance();
        type.getField("branch").setInt(second, 1);
        type.getMethod("renderWithReturns").invoke(second);

        assertEquals(101, type.getField("calls").getInt(first));
        assertEquals(102, type.getField("calls").getInt(second));
    }

    @Test
    void exitHookFailureDoesNotReachOriginalHandler() throws Exception {
        var transformed = HookInjector.inject(
                TARGET,
                readClass(TARGET + ".class"),
                List.of(new MethodHook(HOOK, "renderWithHandler", "()V", Optional.empty(), Optional.of("explode"))));
        assertNotNull(transformed);

        var type = load(transformed);
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("renderWithHandler").invoke(instance));
        assertEquals(1, type.getField("calls").getInt(instance));
    }

    @Test
    void brokenHookDoesNotSuppressOtherHooks() throws Exception {
        var transformed = HookInjector.inject(
                TARGET,
                readClass(TARGET + ".class"),
                List.of(hook("render", "()V", "explode"), hook("render", "()V", "enter")));

        var type = load(transformed);
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("render").invoke(instance));
        assertEquals(11, type.getField("calls").getInt(instance));
    }

    private static byte[] inject(MethodHook hook) throws IOException {
        var transformed = HookInjector.inject(TARGET, readClass(TARGET + ".class"), List.of(hook));
        assertNotNull(transformed);
        return transformed;
    }

    private static MethodHook hook(String method, String descriptor, String enter) {
        return new MethodHook(HOOK, method, descriptor, Optional.of(enter), Optional.empty());
    }

    private static Class<?> load(byte[] targetBytes) throws IOException, ClassNotFoundException {
        var loader = new FixtureLoader(Map.of(
                TARGET_NAME, targetBytes, "com.pzcore.fixture.ModHook", readClass("com/pzcore/fixture/ModHook.class")));
        return loader.loadClass(TARGET_NAME);
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = HookInjectorTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    private static final class FixtureLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        FixtureLoader(Map<String, byte[]> classes) {
            super(FixtureLoader.class.getClassLoader());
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
