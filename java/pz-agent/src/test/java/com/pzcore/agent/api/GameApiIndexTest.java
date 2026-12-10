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
