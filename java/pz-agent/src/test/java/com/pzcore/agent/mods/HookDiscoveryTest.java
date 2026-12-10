package com.pzcore.agent.mods;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HookDiscoveryTest {
    @TempDir
    Path temp;

    private int jars;

    @Test
    void discoversConventionHooks() throws IOException {
        var jar = writeJar("com/pzcore/fixture/AutoHooks.class");

        var skipped = new ArrayList<LoadedMods.Skipped>();
        var candidates = HookDiscovery.discover(jar, skipped);

        assertFalse(candidates.isEmpty());
    }

    @Test
    void skipsJarWithTooManyEntries() throws IOException {
        var jar = writeEntries(5);

        var skipped = new ArrayList<LoadedMods.Skipped>();
        var candidates = HookDiscovery.discover(jar, skipped, 3, Long.MAX_VALUE);

        assertTrue(candidates.isEmpty());
        assertTrue(skipped.stream().anyMatch(skip -> skip.reason().contains("entries")));
    }

    @Test
    void skipsJarInflatingPastLimit() throws IOException {
        var jar = writeEntry(new byte[1024], "com/pzcore/fixture/Padding.class");

        var skipped = new ArrayList<LoadedMods.Skipped>();
        var candidates = HookDiscovery.discover(jar, skipped, 100, 512);

        assertTrue(candidates.isEmpty());
        assertTrue(skipped.stream().anyMatch(skip -> skip.reason().contains("inflates")));
    }

    @Test
    void reportsCorruptClassWithoutThrowing() throws IOException {
        var jar = writeEntry("onEnter".getBytes(StandardCharsets.UTF_8), "com/pzcore/fixture/Broken.class");

        var skipped = new ArrayList<LoadedMods.Skipped>();
        var candidates = HookDiscovery.discover(jar, skipped);

        assertTrue(candidates.isEmpty());
        assertFalse(skipped.isEmpty());
    }

    @Test
    void stopsWhenTotalBudgetIsExhausted() throws IOException {
        var first = writeEntry(new byte[800], "com/pzcore/fixture/First.class");
        var second = writeEntry(new byte[800], "com/pzcore/fixture/Second.class");
        var budget = new AtomicLong(1000);

        var skippedFirst = new ArrayList<LoadedMods.Skipped>();
        var skippedSecond = new ArrayList<LoadedMods.Skipped>();

        HookDiscovery.discover(first, skippedFirst, 100, Long.MAX_VALUE, budget);
        HookDiscovery.discover(second, skippedSecond, 100, Long.MAX_VALUE, budget);

        assertTrue(skippedFirst.isEmpty());
        assertTrue(skippedSecond.stream().anyMatch(skip -> skip.reason().contains("total inflated")));
    }

    private Path writeJar(String... classes) throws IOException {
        var jar = newJar();
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var name : classes) {
                out.putNextEntry(new JarEntry(name));
                try (InputStream in = getClass().getClassLoader().getResourceAsStream(name)) {
                    out.write(in.readAllBytes());
                }
                out.closeEntry();
            }
        }
        return jar;
    }

    private Path writeEntries(int count) throws IOException {
        var jar = newJar();
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var i = 0; i < count; i++) {
                out.putNextEntry(new JarEntry("entry-" + i + ".txt"));
                out.write(i);
                out.closeEntry();
            }
        }
        return jar;
    }

    private Path writeEntry(byte[] content, String name) throws IOException {
        var jar = newJar();
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(name));
            out.write(content);
            out.closeEntry();
        }
        return jar;
    }

    private Path newJar() {
        return temp.resolve("mod-" + jars++ + ".jar");
    }
}
