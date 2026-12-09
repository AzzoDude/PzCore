package com.pzcore.stub;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class TestJar {
    private TestJar() {}

    public static Path write(Path target, String... classNames) throws IOException {
        try (OutputStream out = Files.newOutputStream(target);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var name : classNames) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(readClass(name));
                zip.closeEntry();
            }
        }
        return target;
    }

    public static byte[] readClass(String name) throws IOException {
        try (var in = TestJar.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return in.readAllBytes();
        }
    }
}
