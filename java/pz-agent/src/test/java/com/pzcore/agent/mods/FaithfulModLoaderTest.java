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

class FaithfulModLoaderTest {
    private static final String TARGET = "zombie/fixture/FaithfulTarget";

    @TempDir
    Path temp;

    private int jars;

    @Test
    void loadsFaithfulOverrideHooks() throws IOException {
        var jar = writeJar("com/pzcore/fixture/FaithfulHooks.class");

        var mods = ModLoader.load(jar, () -> GameApiIndex.EMPTY);

        var hooks = mods.registry().hooksFor(TARGET);
        assertEquals(5, hooks.size());
        assertTrue(hooks.stream().allMatch(hook -> hook.style() == MethodHook.Style.OVERRIDE));
        assertTrue(hooks.stream().allMatch(hook -> hook.phase() == MethodHook.Phase.AROUND));
        assertTrue(hooks.stream().noneMatch(hook -> hook.hookMethod().equals("helper")));
        assertTrue(hooks.stream().anyMatch(hook -> hook.targetStatic()));
        assertEquals(List.of(jar), mods.jars());
    }

    @Test
    void skipsPrivateTargetMethod() throws IOException {
        var jar = writeJar("zombie/fixture/PrivateOverrideHooks.class");

        var mods = ModLoader.load(jar, () -> GameApiIndex.EMPTY);

        assertTrue(mods.registry().isEmpty());
        assertTrue(mods.skipped().stream().anyMatch(skip -> skip.reason().contains("private")));
    }

    @Test
    void skipsFieldWithInitializer() throws IOException {
        var jar = writeJar("com/pzcore/fixture/InitializedFieldHooks.class");

        var mods = ModLoader.load(jar, () -> GameApiIndex.EMPTY);

        assertTrue(mods.registry().isEmpty());
        assertTrue(mods.skipped().stream().anyMatch(skip -> skip.reason().contains("initializer")));
    }

    @Test
    void stillLoadsLegacyHooksAlongside() throws IOException {
        var jar = writeJar("com/pzcore/fixture/FaithfulHooks.class", "com/pzcore/fixture/AutoHooks.class");

        var mods = ModLoader.load(jar, () -> GameApiIndex.EMPTY);

        assertFalse(mods.registry().isEmpty());
        assertTrue(
                mods.registry().hooksFor(TARGET).stream().anyMatch(hook -> hook.style() == MethodHook.Style.OVERRIDE));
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
        try (InputStream in = FaithfulModLoaderTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }
}
