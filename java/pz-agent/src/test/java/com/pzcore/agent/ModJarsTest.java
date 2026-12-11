package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModJarsTest {
    @TempDir
    Path temp;

    private final List<JarFile> appended = new ArrayList<>();

    @AfterEach
    void closeJars() throws IOException {
        for (var jar : appended) {
            jar.close();
        }
        appended.clear();
    }

    @Test
    void appendsEveryModJar() throws IOException {
        var jars = List.of(writeJar("a.jar"), writeJar("b.jar"));

        PzCoreAgent.appendModJars(fake(appended), jars);

        assertEquals(2, appended.size());
    }

    @Test
    void stopsAtTheLimit() throws IOException {
        var jars = List.of(writeJar("a.jar"), writeJar("b.jar"), writeJar("c.jar"));

        PzCoreAgent.appendModJars(fake(appended), jars, 2, false);

        assertEquals(2, appended.size());
        assertTrue(appended.get(0).getName().endsWith("a.jar"));
    }

    @Test
    void skipsUnreadableJars() throws IOException {
        var broken = Files.writeString(temp.resolve("broken.jar"), "not a jar");
        var good = writeJar("good.jar");

        PzCoreAgent.appendModJars(fake(appended), List.of(broken, good));

        assertEquals(1, appended.size());
        assertTrue(appended.getFirst().getName().endsWith("good.jar"));
    }

    @Test
    void appendsUnsignedJarsByDefault() throws IOException {
        PzCoreAgent.appendModJars(fake(appended), List.of(writeJar("unsigned.jar")), 512, false);

        assertEquals(1, appended.size());
    }

    @Test
    void skipsUnsignedJarsWhenRequired() throws IOException {
        PzCoreAgent.appendModJars(fake(appended), List.of(writeJar("unsigned.jar")), 512, true);

        assertTrue(appended.isEmpty());
    }

    private Path writeJar(String name) throws IOException {
        var jar = temp.resolve(name);
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("Fixture.class"));
            out.write(new byte[] {1, 2, 3});
            out.closeEntry();
        }
        return jar;
    }

    private static Instrumentation fake(List<JarFile> appended) {
        return (Instrumentation) Proxy.newProxyInstance(
                Instrumentation.class.getClassLoader(),
                new Class<?>[] {Instrumentation.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("appendToSystemClassLoaderSearch")) {
                        appended.add((JarFile) args[0]);
                    }
                    return null;
                });
    }
}
