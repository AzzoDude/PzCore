package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ValidateTest {
    @TempDir
    Path temp;

    @Test
    void acceptsResolvedHooks() throws IOException {
        var report = Validate.validate(writeJar("com/pzcore/fixture/ReturnHooks.class"));

        assertEquals(3, report.resolved().size());
        assertTrue(report.unresolved().isEmpty());
    }

    @Test
    void reportsUnresolvedHooks() throws IOException {
        var report = Validate.validate(writeJar("com/pzcore/fixture/BrokenHooks.class"));

        assertEquals(1, report.unresolved().size());
        assertTrue(report.unresolved().getFirst().contains("onEnterMissing"));
    }

    private Path writeJar(String... classes) throws IOException {
        var jar = temp.resolve("mod.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var name : classes) {
                out.putNextEntry(new JarEntry(name));
                try (InputStream in = ValidateTest.class.getClassLoader().getResourceAsStream(name)) {
                    out.write(in.readAllBytes());
                }
                out.closeEntry();
            }
        }
        return jar;
    }
}
