package com.pzcore.agent.transform;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FaithfulHookInjectorTest {
    private static final String TARGET_NAME = "zombie.fixture.FaithfulTarget";
    private static final String TARGET = "zombie/fixture/FaithfulTarget";
    private static final String HOOKS = "com/pzcore/fixture/FaithfulHooks";
    private static final HookInjector INJECTOR = new HookInjector(message -> {});

    @Test
    void runsBeforeAndAfterOriginal() throws Exception {
        var type = load(overrideHook(HOOKS, "render", "()V", "()", "()V", false, 0));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(1011, type.getField("calls").getInt(instance));
    }

    @Test
    void replaceWithoutSuperSkipsOriginal() throws Exception {
        var type = load(overrideHook("com/pzcore/fixture/ReplacingHooks", "render", "()V", "()", "()V", false, 0));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(42, type.getField("calls").getInt(instance));
    }

    @Test
    void branchyBodyWithOwnFieldAndHelper() throws Exception {
        var type = load(List.of(
                overrideHook(HOOKS, "render", "(I)V", "(I)", "(I)V", false, 0),
                overrideHook(HOOKS, "value", "()I", "()", "()I", false, 0)));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render", int.class).invoke(instance, 5);
        assertEquals(6, type.getField("calls").getInt(instance));
        assertEquals(7, type.getMethod("value").invoke(instance));

        type.getMethod("render", int.class).invoke(instance, -2);
        assertEquals(108, type.getField("calls").getInt(instance));
        assertEquals(110, type.getMethod("value").invoke(instance));
    }

    @Test
    void staticOverrideCallsOriginalByClassName() throws Exception {
        var type = load(overrideHook(HOOKS, "statik", "(I)V", "(I)", "(I)V", true, 0));
        type.getField("staticCalls").setInt(null, 0);

        type.getMethod("statik", int.class).invoke(null, 5);

        assertEquals(105, type.getField("staticCalls").getInt(null));
    }

    @Test
    void protectedOverrideUsesInheritedMembers() throws Exception {
        var type = load(overrideHook(HOOKS, "prot", "()I", "()", "()I", false, 0));
        var instance = type.getConstructor().newInstance();

        var prot = type.getDeclaredMethod("prot");
        prot.setAccessible(true);
        var returned = prot.invoke(instance);

        assertEquals(5, returned);
        var shield = type.getDeclaredField("shield");
        shield.setAccessible(true);
        assertEquals(5, shield.getInt(instance));
    }

    @Test
    void chainsHooksInOrderViaSuper() throws Exception {
        var type = load(List.of(
                overrideHook(HOOKS, "render", "()V", "()", "()V", false, 0),
                overrideHook("com/pzcore/fixture/SecondFaithfulHooks", "render", "()V", "()", "()V", false, 10)));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        // FaithfulHooks(+10) -> SecondFaithfulHooks(+100) -> original(+1)
        // -> SecondFaithfulHooks after(+10000) -> FaithfulHooks after(+1000)
        assertEquals(11111, type.getField("calls").getInt(instance));
    }

    @Test
    void staticStateAndHelperAreTransplanted() throws Exception {
        var type = load(overrideHook("com/pzcore/fixture/StaticHooks", "render", "()V", "()", "()V", false, 0));

        var first = type.getConstructor().newInstance();
        type.getMethod("render").invoke(first);
        // bump() starts from the initializer value 40 -> 41, plus the original's +1.
        assertEquals(42, type.getField("calls").getInt(first));

        var second = type.getConstructor().newInstance();
        type.getMethod("render").invoke(second);
        // Static state is shared across instances (and lives in the game class now).
        assertEquals(43, type.getField("calls").getInt(second));
    }

    @Test
    void explodingHookFailsOpenToOriginal() throws Exception {
        var type = load(overrideHook("com/pzcore/fixture/ExplodingHooks", "render", "()V", "()", "()V", false, 0));
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("render").invoke(instance));

        // 500 applied by the hook before throwing, then the original runs (+1).
        assertEquals(501, type.getField("calls").getInt(instance));
    }

    private static MethodHook overrideHook(
            String hookClass,
            String method,
            String descriptor,
            String params,
            String targetDescriptor,
            boolean targetStatic,
            int order) {
        return new MethodHook(
                hookClass,
                method,
                descriptor,
                List.of(method),
                params,
                targetDescriptor,
                targetStatic,
                MethodHook.Phase.AROUND,
                order,
                MethodHook.Style.OVERRIDE);
    }

    private static Class<?> load(MethodHook hook) throws Exception {
        return load(List.of(hook));
    }

    private static Class<?> load(List<MethodHook> hooks) throws Exception {
        var transformed = INJECTOR.inject(TARGET, readClass(TARGET + ".class"), hooks);
        assertNotNull(transformed);
        var loader = new FixtureLoader(Map.of(TARGET_NAME, transformed));
        return loader.loadClass(TARGET_NAME);
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = FaithfulHookInjectorTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }

    private static final class FixtureLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        FixtureLoader(Map<String, byte[]> classes) {
            super(FaithfulHookInjectorTest.class.getClassLoader());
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
