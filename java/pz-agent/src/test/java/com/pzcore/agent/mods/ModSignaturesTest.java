package com.pzcore.agent.mods;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModSignaturesTest {
    @TempDir
    Path temp;

    @Test
    void reportsUnsignedJar() throws IOException {
        assertEquals(ModSignatures.State.UNSIGNED, ModSignatures.check(writeJar("unsigned.jar")));
    }

    @Test
    void reportsUnreadableJar() throws IOException {
        var broken = Files.writeString(temp.resolve("broken.jar"), "not a jar");

        assertEquals(ModSignatures.State.UNREADABLE, ModSignatures.check(broken));
    }

    @Test
    void reportsSignedAndTamperedJars() throws Exception {
        var jar = writeJar("signed.jar");
        var keystore = temp.resolve("keystore.p12");
        run(
                tool("keytool"),
                "-genkeypair",
                "-keystore",
                keystore.toString(),
                "-storetype",
                "PKCS12",
                "-storepass",
                "changeit",
                "-keypass",
                "changeit",
                "-alias",
                "mod",
                "-keyalg",
                "RSA",
                "-keysize",
                "2048",
                "-dname",
                "CN=Test",
                "-validity",
                "1");
        run(
                tool("jarsigner"),
                "-keystore",
                keystore.toString(),
                "-storepass",
                "changeit",
                "-keypass",
                "changeit",
                jar.toString(),
                "mod");

        assertEquals(ModSignatures.State.SIGNED, ModSignatures.check(jar));
        assertEquals(ModSignatures.State.INVALID, ModSignatures.check(tamper(jar)));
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

    private Path tamper(Path signed) throws IOException {
        var target = temp.resolve("tampered.jar");
        try (var in = new ZipFile(signed.toFile());
                var out = new ZipOutputStream(Files.newOutputStream(target))) {
            var entries = in.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                byte[] bytes;
                try (var stream = in.getInputStream(entry)) {
                    bytes = stream.readAllBytes();
                }
                if (entry.getName().equals("Fixture.class")) {
                    bytes = new byte[] {9, 9, 9};
                }
                var copy = new ZipEntry(entry.getName());
                copy.setTime(0);
                out.putNextEntry(copy);
                out.write(bytes);
                out.closeEntry();
            }
        }
        return target;
    }

    private static Path tool(String name) {
        var executable = System.getProperty("os.name").startsWith("Windows") ? name + ".exe" : name;
        return Path.of(System.getProperty("java.home"), "bin", executable);
    }

    private static void run(Path tool, String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add(tool.toString());
        command.addAll(java.util.List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IllegalStateException(tool + " failed: " + output);
        }
    }
}
