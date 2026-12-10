package com.pzcore.agent.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GameApiIndexTest {
    @TempDir
    Path temp;

    @Test
    void indexesZombieMethods() throws IOException {
        var jar = writeJar(temp.resolve("game.jar"), "zombie/fixture/AgentTarget.class");

        var index = GameApiIndex.fromJar(jar);

        var render = index.find(List.of("render"), "()");
        assertEquals(1, render.size());
        var target = render.get(0);
        assertEquals("zombie/fixture/AgentTarget", target.className());
        assertEquals("render", target.methodName());
        assertEquals("()V", target.descriptor());
        assertFalse(target.isStatic());

        var statik = index.find(List.of("statik"), "(I)");
        assertEquals(1, statik.size());
        assertTrue(statik.get(0).isStatic());
    }

    @Test
    void ignoresClassesOutsideTheZombiePackage() throws IOException {
        var jar = writeJar(temp.resolve("lib.jar"), "com/pzcore/fixture/TestTarget.class");

        assertTrue(GameApiIndex.fromJar(jar).isEmpty());
    }

    @Test
    void indexesManyClassesInEntryOrder() throws IOException {
        // 800 copies of an ~11KB class crosses the parallel-indexing thresholds
        // (512+ entries, 8MiB+) while staying deterministic in merge order.
        var payload = readClass("com/pzcore/agent/transform/HookInjector.class");
        var jar = temp.resolve("many.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var i = 0; i < 800; i++) {
                out.putNextEntry(new JarEntry("zombie/fixture/C" + i + ".class"));
                out.write(payload);
                out.closeEntry();
            }
        }

        var injects = GameApiIndex.fromJar(jar).find(List.of("inject"), "(Ljava/lang/String;[BLjava/util/List;)");

        assertEquals(800, injects.size());
        assertEquals("zombie/fixture/C0", injects.getFirst().className());
        assertEquals("zombie/fixture/C799", injects.getLast().className());
    }

    @Test
    void combinesMethodNameAlternatives() {
        var index = GameApiIndex.of(
                List.of(new GameApiIndex.TargetMethod("zombie/fixture/AgentTarget", "statik", "(I)", "(I)V", true)));

        assertEquals(1, index.find(List.of("statik", "Statik"), "(I)").size());
        assertEquals(0, index.find(List.of("missing"), "(I)").size());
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
        try (InputStream in = GameApiIndexTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }
}
