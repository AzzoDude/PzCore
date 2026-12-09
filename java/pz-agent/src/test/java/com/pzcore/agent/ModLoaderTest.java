package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModLoaderTest {
    private static final String TARGET = "zombie/fixture/AgentTarget";
    private static final String HOOK = "com/pzcore/fixture/ModHook";
    private static final Set<String> ALLOWED = Set.of(HookTargets.key(TARGET, "render", "()V"));

    @TempDir
    Path temp;

    private int jars;

    @Test
    void loadsValidPatch() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Enter", "enter",
                        "PzCore-Patch-Exit", "exit"),
                HOOK + ".class");

        var mods = ModLoader.load(jar, ALLOWED);

        assertEquals(List.of(jar), mods.jars());
        assertFalse(mods.registry().isEmpty());
        assertEquals(
                List.of(new MethodHook(HOOK, "render", "()V", Optional.of("enter"), Optional.of("exit"))),
                mods.registry().hooksFor(TARGET));
    }

    @Test
    void ignoresJarWithoutFormat() throws IOException {
        var jar = writeJar(new Attributes(), HOOK + ".class", section("PzCore-Patch-Target", TARGET), HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void skipsNonZombieTarget() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", "com/pzcore/fixture/TestTarget",
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Exit", "exit"),
                HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void skipsNonVoidDescriptor() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "(I)I",
                        "PzCore-Patch-Exit", "exit"),
                HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void skipsHookWithWrongShape() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Enter", "withArgs"),
                HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void skipsInstanceHook() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Enter", "instance"),
                HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void skipsMissingHookClass() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Exit", "exit"));

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void requiresEnterOrExit() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V"),
                HOOK + ".class");

        assertTrue(registry(jar).isEmpty());
    }

    @Test
    void loadsMultipleJarsFromDirectory() throws IOException {
        var mods = Files.createDirectories(temp.resolve("mods"));
        for (var name : List.of("a.jar", "b.jar")) {
            writeJar(
                    mods.resolve(name),
                    mainAttributes(),
                    HOOK + ".class",
                    section(
                            "PzCore-Patch-Target", TARGET,
                            "PzCore-Patch-Method", "render",
                            "PzCore-Patch-Descriptor", "()V",
                            "PzCore-Patch-Exit", "exit"),
                    HOOK + ".class");
        }

        assertEquals(
                2, ModLoader.load(mods, ALLOWED).registry().hooksFor(TARGET).size());
    }

    @Test
    void skipsTargetOutsideAllowlist() throws IOException {
        var jar = writeJar(
                mainAttributes(),
                HOOK + ".class",
                section(
                        "PzCore-Patch-Target", TARGET,
                        "PzCore-Patch-Method", "render",
                        "PzCore-Patch-Descriptor", "()V",
                        "PzCore-Patch-Exit", "exit"),
                HOOK + ".class");

        var mods = ModLoader.load(jar);

        assertTrue(mods.registry().isEmpty());
        assertTrue(mods.jars().isEmpty());
    }

    @Test
    void buildsHookDescriptor() {
        assertEquals("(Lzombie/fixture/AgentTarget;)V", ModLoader.hookDescriptor(TARGET, "()V"));
        assertEquals("(Lzombie/fixture/AgentTarget;II)V", ModLoader.hookDescriptor(TARGET, "(II)V"));
    }

    private static HookRegistry registry(Path jar) {
        return ModLoader.load(jar, ALLOWED).registry();
    }

    private Path writeJar(Attributes main, String sectionName, Attributes section, String... classes)
            throws IOException {
        return writeJar(temp.resolve("mod-" + jars++ + ".jar"), main, sectionName, section, classes);
    }

    private Path writeJar(Path target, Attributes main, String sectionName, Attributes section, String... classes)
            throws IOException {
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putAll(main);
        if (section != null) {
            manifest.getEntries().put(sectionName, section);
        }
        try (var out = new JarOutputStream(Files.newOutputStream(target), manifest)) {
            for (var className : classes) {
                out.putNextEntry(new JarEntry(className));
                out.write(readClass(className));
                out.closeEntry();
            }
        }
        return target;
    }

    private static Attributes mainAttributes() {
        return attributes("PzCore-Mod-Format", "1");
    }

    private static Attributes section(String... pairs) {
        return attributes(pairs);
    }

    private static Attributes attributes(String... pairs) {
        var attributes = new Attributes();
        for (var i = 0; i < pairs.length; i += 2) {
            attributes.putValue(pairs[i], pairs[i + 1]);
        }
        return attributes;
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = ModLoaderTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }
}
