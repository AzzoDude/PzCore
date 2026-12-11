package com.pzcore.agent.transform;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.hotswap.HotReload;
import com.pzcore.agent.hotswap.SampleHooks;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HookInjectorTest {
    private static final String TARGET_NAME = "zombie.fixture.AgentTarget";
    private static final String TARGET = "zombie/fixture/AgentTarget";
    private static final String HOOK = "com/pzcore/fixture/ModHook";
    private static final String INSTANCE_HOOK = "(Lzombie/fixture/AgentTarget;)V";
    private static final HookInjector INJECTOR = new HookInjector(message -> {});

    @Test
    void injectsEnterAtMethodEntry() throws Exception {
        var type = load(inject(enter("render", "()", "()V")));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(11, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsMultipleHooks() throws Exception {
        var type = load(inject(List.of(
                enter("render", "()", "()V"),
                hook("enterTwice", INSTANCE_HOOK, "render", "()", "()V", false, MethodHook.Phase.ENTER))));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(31, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsEnterAndExitTogether() throws Exception {
        var type = load(inject(List.of(enter("render", "()", "()V"), exit("render", "()", "()V"))));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(111, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsInstanceHookWithParameters() throws Exception {
        var type = load(inject(hook(
                "withArgs",
                "(Lzombie/fixture/AgentTarget;I)V",
                "render",
                "(I)",
                "(I)V",
                false,
                MethodHook.Phase.ENTER)));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render", int.class).invoke(instance, 10);

        assertEquals(20, type.getField("calls").getInt(instance));
    }

    @Test
    void injectsStaticTargetHook() throws Exception {
        var type = load(inject(hook("statik", "(I)V", "statik", "(I)", "(I)V", true, MethodHook.Phase.ENTER)));
        type.getField("staticCalls").setInt(null, 0);

        type.getMethod("statik", int.class).invoke(null, 5);

        assertEquals(10, type.getField("staticCalls").getInt(null));
    }

    @Test
    void injectsExitBeforeEveryReturn() throws Exception {
        var type = load(inject(exit("renderWithReturns", "()", "()V")));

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
    void injectsExitForNonVoidReturn() throws Exception {
        var type = load(inject(exit("value", "()", "()I")));
        var instance = type.getConstructor().newInstance();

        var returned = type.getMethod("value").invoke(instance);

        assertEquals(0, returned);
        assertEquals(100, type.getField("calls").getInt(instance));
    }

    @Test
    void exitRunsWhenMethodThrows() throws Exception {
        var type = load(inject(exit("explode", "()", "()V")));
        var instance = type.getConstructor().newInstance();

        assertThrows(
                InvocationTargetException.class, () -> type.getMethod("explode").invoke(instance));
        assertEquals(100, type.getField("calls").getInt(instance));
    }

    @Test
    void hookFailureDoesNotEscape() throws Exception {
        var type = load(inject(hook("explode", INSTANCE_HOOK, "render", "()", "()V", false, MethodHook.Phase.ENTER)));
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("render").invoke(instance));
        assertEquals(1, type.getField("calls").getInt(instance));
    }

    @Test
    void exitHookFailureDoesNotReachOriginalHandler() throws Exception {
        var type = load(
                inject(hook("explode", INSTANCE_HOOK, "renderWithHandler", "()", "()V", false, MethodHook.Phase.EXIT)));
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("renderWithHandler").invoke(instance));
        assertEquals(1, type.getField("calls").getInt(instance));
    }

    @Test
    void brokenHookDoesNotSuppressOtherHooks() throws Exception {
        var type = load(inject(List.of(
                hook("explode", INSTANCE_HOOK, "render", "()", "()V", false, MethodHook.Phase.ENTER),
                enter("render", "()", "()V"))));
        var instance = type.getConstructor().newInstance();

        assertDoesNotThrow(() -> type.getMethod("render").invoke(instance));
        assertEquals(11, type.getField("calls").getInt(instance));
    }

    @Test
    void ignoresIneligibleMethods() throws IOException {
        var hooks = List.of(
                hook("enter", INSTANCE_HOOK, "<init>", "()", "()V", false, MethodHook.Phase.ENTER),
                hook("enter", INSTANCE_HOOK, "statik", "()", "()V", false, MethodHook.Phase.ENTER),
                hook("enter", INSTANCE_HOOK, "render", "(I)", "()V", false, MethodHook.Phase.ENTER));

        assertNull(INJECTOR.inject(TARGET, readClass(TARGET + ".class"), hooks));
    }

    @Test
    void exitHookFailureOnThrowingMethodDoesNotEscape() throws Exception {
        var type = load(inject(hook("explode", INSTANCE_HOOK, "explode", "()", "()V", false, MethodHook.Phase.EXIT)));
        var instance = type.getConstructor().newInstance();

        assertThrows(
                InvocationTargetException.class, () -> type.getMethod("explode").invoke(instance));
        assertEquals(0, type.getField("calls").getInt(instance));
    }

    @Test
    void cancelSkipsOriginal() throws Exception {
        var type = load(inject(hook(
                "cancel", "(Lzombie/fixture/AgentTarget;)Z", "render", "()", "()V", false, MethodHook.Phase.ENTER)));

        var proceed = type.getConstructor().newInstance();
        type.getMethod("render").invoke(proceed);

        var cancelled = type.getConstructor().newInstance();
        type.getField("branch").setInt(cancelled, 1);
        type.getMethod("render").invoke(cancelled);

        assertEquals(1, type.getField("calls").getInt(proceed));
        assertEquals(0, type.getField("calls").getInt(cancelled));
    }

    @Test
    void cancelReturnsDefaultForNonVoidTarget() throws Exception {
        var type = load(inject(hook(
                "cancel", "(Lzombie/fixture/AgentTarget;)Z", "value", "()", "()I", false, MethodHook.Phase.ENTER)));

        var instance = type.getConstructor().newInstance();
        type.getField("calls").setInt(instance, 5);
        type.getField("branch").setInt(instance, 1);

        assertEquals(0, type.getMethod("value").invoke(instance));
    }

    @Test
    void returnHookCanReplaceValue() throws Exception {
        var type = load(inject(hook(
                "returnValue",
                "(Lzombie/fixture/AgentTarget;I)I",
                "value",
                "()",
                "()I",
                false,
                MethodHook.Phase.EXIT)));
        var instance = type.getConstructor().newInstance();
        type.getField("calls").setInt(instance, 5);

        assertEquals(10, type.getMethod("value").invoke(instance));
    }

    @Test
    void thrownHookReceivesException() throws Exception {
        var type = load(inject(hook(
                "thrown",
                "(Lzombie/fixture/AgentTarget;Ljava/lang/Throwable;)V",
                "explode",
                "()",
                "()V",
                false,
                MethodHook.Phase.EXIT)));
        var instance = type.getConstructor().newInstance();

        assertThrows(
                InvocationTargetException.class, () -> type.getMethod("explode").invoke(instance));

        assertEquals("IllegalStateException", type.getField("thrown").get(instance));
    }

    @Test
    void thrownHookSkipsNormalReturn() throws Exception {
        var type = load(inject(hook(
                "thrown",
                "(Lzombie/fixture/AgentTarget;Ljava/lang/Throwable;)V",
                "render",
                "()",
                "()V",
                false,
                MethodHook.Phase.EXIT)));
        var instance = type.getConstructor().newInstance();

        type.getMethod("render").invoke(instance);

        assertEquals(null, type.getField("thrown").get(instance));
    }

    @Test
    void hotReloadDispatcherCanBeRetargeted() throws Exception {
        HotReload.enable(message -> {});
        var hook = new MethodHook(
                SampleHooks.class.getName().replace('.', '/'),
                "onStatik",
                "(I)V",
                List.of("statik"),
                "(I)",
                "(I)V",
                true,
                MethodHook.Phase.ENTER);
        HotReload.register(hook, getClass().getClassLoader());
        var bytes = inject(hook);
        java.nio.file.Files.write(java.nio.file.Path.of("build", "hot-target.class"), bytes);
        var type = load(bytes);

        var owner = HotReload.ownerFor(hook);
        var dispatcher = Class.forName(owner.packageName() + "." + owner.displayName());
        dispatcher.getMethod("call", int.class).invoke(null, 4);
        assertEquals(4, SampleHooks.last);

        type.getMethod("statik", int.class).invoke(null, 5);
        assertEquals(5, SampleHooks.last);

        HotReload.retarget(
                hook, MethodHandles.publicLookup().unreflect(SampleHooks.class.getMethod("onStatikAgain", int.class)));

        type.getMethod("statik", int.class).invoke(null, 5);
        assertEquals(10, SampleHooks.last);
    }

    private static MethodHook enter(String targetMethod, String params, String descriptor) {
        return hook("enter", INSTANCE_HOOK, targetMethod, params, descriptor, false, MethodHook.Phase.ENTER);
    }

    private static MethodHook exit(String targetMethod, String params, String descriptor) {
        return hook("exit", INSTANCE_HOOK, targetMethod, params, descriptor, false, MethodHook.Phase.EXIT);
    }

    private static MethodHook hook(
            String hookMethod,
            String hookDescriptor,
            String targetMethod,
            String targetParams,
            String targetDescriptor,
            boolean targetStatic,
            MethodHook.Phase phase) {
        return new MethodHook(
                HOOK,
                hookMethod,
                hookDescriptor,
                List.of(targetMethod),
                targetParams,
                targetDescriptor,
                targetStatic,
                phase);
    }

    private static byte[] inject(MethodHook hook) throws IOException {
        return inject(List.of(hook));
    }

    private static byte[] inject(List<MethodHook> hooks) throws IOException {
        var transformed = INJECTOR.inject(TARGET, readClass(TARGET + ".class"), hooks);
        assertNotNull(transformed);
        return transformed;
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
