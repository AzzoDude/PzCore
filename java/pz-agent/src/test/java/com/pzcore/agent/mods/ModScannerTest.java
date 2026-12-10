package com.pzcore.agent.mods;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModScannerTest {
    @TempDir
    Path temp;

    @Test
    void walksNestedModLayout() throws IOException {
        var java = Files.createDirectories(temp.resolve("mods/MyMod/42/media/java"));
        var jar = Files.write(java.resolve("client.jar"), new byte[] {1});
        Files.write(temp.resolve("mods/readme.txt"), new byte[] {2});

        assertEquals(List.of(jar.toRealPath()), ModScanner.jars(temp.resolve("mods")));
    }

    @Test
    void mergesRootsAndDeduplicates() throws IOException {
        var first = Files.createDirectories(temp.resolve("first/ModA"));
        var second = Files.createDirectories(temp.resolve("second/ModB"));
        var a = Files.write(first.resolve("a.jar"), new byte[] {1});
        var b = Files.write(second.resolve("b.jar"), new byte[] {2});

        assertEquals(List.of(a.toRealPath(), b.toRealPath()), ModScanner.jars(List.of(temp, first)));
    }

    @Test
    void acceptsSingleJar() throws IOException {
        var jar = Files.write(temp.resolve("mod.jar"), new byte[] {1});

        assertEquals(List.of(jar.toRealPath()), ModScanner.jars(jar));
    }
}
