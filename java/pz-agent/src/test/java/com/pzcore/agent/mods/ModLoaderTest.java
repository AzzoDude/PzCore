package com.pzcore.agent.mods;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.agent.api.GameApiIndex;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModLoaderTest {
    private static final String TARGET = "zombie/fixture/AgentTarget";
    private static final String HOOKS = "com/pzcore/fixture/AutoHooks";

    @TempDir
    Path temp;

    private int jars;

    @Test
    void loadsAutoDiscoveredHooks() throws IOException {
        var jar = writeJar(HOOKS + ".class");

        var mods = ModLoader.load(jar, ModLoaderTest::staticIndex);

        assertEquals(List.of(jar), mods.jars());
        assertFalse(mods.registry().isEmpty());
        assertEquals(7, mods.registry().hooksFor(TARGET).size());
    }

    @Test
    void derivesInstanceTargetAndParameters() throws IOException {
        var render = findHook(hooks(), "onEnterRender", "()");

        assertEquals(HOOKS, render.hookClass());
        assertEquals("(Lzombie/fixture/AgentTarget;)V", render.hookDescriptor());
        assertEquals(List.of("render"), render.targetMethods());
        assertEquals("()V", render.targetDescriptor());
        assertFalse(render.targetStatic());
        assertEquals(MethodHook.Phase.ENTER, render.phase());
    }

    @Test
    void derivesParametersForOverloadedHook() throws IOException {
        var render = findHook(hooks(), "onEnterRender", "(I)");

        assertEquals("(Lzombie/fixture/AgentTarget;I)V", render.hookDescriptor());
        assertEquals("(I)V", render.targetDescriptor());
    }

    @Test
    void ignoresShortEnterAndExitPrefixes() throws IOException {
        var hooks = hooks();

        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("enterRender")));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("exitRender")));
        assertEquals(7, hooks.size());
    }

    @Test
    void barePhaseMapsToLifecycleMethod() throws IOException {
        var hook = find(hooks(), "exit", "()", MethodHook.Phase.EXIT);

        assertEquals("onExit", hook.hookMethod());
        assertEquals("()V", hook.targetDescriptor());
    }

    @Test
    void fallsBackToLiteralMethodName() throws IOException {
        var hook = find(hooks(), "GPUInfo", "()", MethodHook.Phase.EXIT);

        assertEquals("onExitGPUInfo", hook.hookMethod());
        assertEquals(List.of("GPUInfo"), hook.targetMethods());
    }

    @Test
    void resolvesStaticTargetFromIndex() throws IOException {
        var hook = find(hooks(), "statik", "(I)", MethodHook.Phase.ENTER);

        assertTrue(hook.targetStatic());
        assertEquals("onEnterStatik", hook.hookMethod());
        assertEquals("(I)V", hook.targetDescriptor());
    }

    @Test
    void skipsAmbiguousStaticTarget() throws IOException {
        var jar = writeJar(HOOKS + ".class");
        var ambiguous = GameApiIndex.of(List.of(
                new GameApiIndex.TargetMethod("zombie/fixture/A", "statik", "(I)", "(I)V", true),
                new GameApiIndex.TargetMethod("zombie/fixture/B", "statik", "(I)", "(I)V", true)));

        var hooks = ModLoader.load(jar, () -> ambiguous).registry().hooksFor(TARGET);

        assertEquals(6, hooks.size());
        assertTrue(hooks.stream().noneMatch(MethodHook::targetStatic));
    }

    @Test
    void skipsStaticHookWithoutIndex() throws IOException {
        var jar = writeJar(HOOKS + ".class");

        var hooks = ModLoader.load(jar, () -> GameApiIndex.EMPTY).registry().hooksFor(TARGET);

        assertEquals(6, hooks.size());
        assertTrue(hooks.stream().noneMatch(MethodHook::targetStatic));
    }

    @Test
    void rejectsNonPublicHookClass() throws IOException {
        var jar = writeJar("com/pzcore/fixture/HiddenHooks.class");

        var mods = ModLoader.load(jar, ModLoaderTest::staticIndex);

        assertTrue(mods.registry().isEmpty());
        assertTrue(mods.jars().isEmpty());
    }

    @Test
    void ignoresJarWithoutHooks() throws IOException {
        var jar = writeJar("com/pzcore/fixture/TestTarget.class");

        var mods = ModLoader.load(jar, ModLoaderTest::staticIndex);

        assertTrue(mods.registry().isEmpty());
        assertTrue(mods.jars().isEmpty());
    }

    @Test
    void ignoresNonHookAndInvalidMethods() throws IOException {
        var hooks = hooks();

        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("helper")));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("onExitObject")));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("onExitReturnsInt")));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("onExitInstance")));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("onExitPackagePrivate")));
    }

    @Test
    void resolvesCancelReturnAndThrownHooks() throws IOException {
        var jar = writeJar("com/pzcore/fixture/ReturnHooks.class");

        var hooks = ModLoader.load(jar, ModLoaderTest::staticIndex).registry().hooksFor(TARGET);

        assertEquals(3, hooks.size());
        assertTrue(hooks.stream().anyMatch(hook -> hook.hookDescriptor().equals("(Lzombie/fixture/AgentTarget;)Z")));
        assertTrue(hooks.stream().anyMatch(hook -> hook.hookDescriptor().equals("(Lzombie/fixture/AgentTarget;I)I")));
        assertTrue(hooks.stream()
                .anyMatch(
                        hook -> hook.hookDescriptor().equals("(Lzombie/fixture/AgentTarget;Ljava/lang/Throwable;)V")));
    }

    @Test
    void sortsHooksByOrder() throws IOException {
        var dir = Files.createDirectories(temp.resolve("ordered"));
        writeJar(dir.resolve("a.jar"), "com/pzcore/fixture/AutoHooks.class");
        writeJar(dir.resolve("b.jar"), "com/pzcore/fixture/OrderedHooks.class");

        var hooks = ModLoader.load(dir, ModLoaderTest::staticIndex).registry().hooksFor(TARGET);

        assertEquals("com/pzcore/fixture/AutoHooks", hooks.getFirst().hookClass());
        assertEquals("com/pzcore/fixture/OrderedHooks", hooks.getLast().hookClass());
        assertEquals(50, hooks.getLast().order());
    }

    @Test
    void deduplicatesSameHookFromTwoJars() throws IOException {
        var dir = Files.createDirectories(temp.resolve("dupes"));
        writeJar(dir.resolve("a.jar"), "com/pzcore/fixture/AutoHooks.class");
        writeJar(dir.resolve("b.jar"), "com/pzcore/fixture/AutoHooks.class");

        var hooks = ModLoader.load(dir, ModLoaderTest::staticIndex).registry().hooksFor(TARGET);

        assertEquals(7, hooks.size());
    }

    @Test
    void loadsManyJarsFromDirectory() throws IOException {
        var mods = Files.createDirectories(temp.resolve("many"));
        for (var i = 0; i < 5; i++) {
            writeJar(mods.resolve("mod-" + i + ".jar"), HOOKS + ".class");
        }

        var loaded = ModLoader.load(mods, ModLoaderTest::staticIndex);

        assertEquals(7, loaded.registry().hooksFor(TARGET).size());
        assertEquals(5, loaded.jars().size());
    }

    @Test
    void loadsMultipleJarsFromDirectory() throws IOException {
        var mods = Files.createDirectories(temp.resolve("mods"));
        writeJar(mods.resolve("a.jar"), HOOKS + ".class");
        writeJar(mods.resolve("b.jar"), HOOKS + ".class");

        var loaded = ModLoader.load(mods, ModLoaderTest::staticIndex);

        assertEquals(7, loaded.registry().hooksFor(TARGET).size());
        assertEquals(2, loaded.jars().size());
    }

    private List<MethodHook> hooks() throws IOException {
        return ModLoader.load(writeJar(HOOKS + ".class"), ModLoaderTest::staticIndex)
                .registry()
                .hooksFor(TARGET);
    }

    private static MethodHook find(List<MethodHook> hooks, String targetMethod, String params, MethodHook.Phase phase) {
        return hooks.stream()
                .filter(hook -> hook.targetMethods().contains(targetMethod))
                .filter(hook -> hook.targetParams().equals(params))
                .filter(hook -> hook.phase() == phase)
                .findFirst()
                .orElseThrow();
    }

    private static MethodHook findHook(List<MethodHook> hooks, String hookMethod, String params) {
        return hooks.stream()
                .filter(hook -> hook.hookMethod().equals(hookMethod))
                .filter(hook -> hook.targetParams().equals(params))
                .findFirst()
                .orElseThrow();
    }

    private static GameApiIndex staticIndex() {
        return GameApiIndex.of(List.of(new GameApiIndex.TargetMethod(TARGET, "statik", "(I)", "(I)V", true)));
    }

    private Path writeJar(String... classes) throws IOException {
        return writeJar(temp.resolve("mod-" + jars++ + ".jar"), classes);
    }

    private static Path writeJar(Path target, String... classes) throws IOException {
        try (var out = new JarOutputStream(Files.newOutputStream(target))) {
            for (var name : classes) {
                out.putNextEntry(new JarEntry(name));
                out.write(readClass(name));
                out.closeEntry();
            }
        }
        return target;
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = ModLoaderTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }
}
