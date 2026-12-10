package com.pzcore.stub.api;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.stub.TestJar;
import com.pzcore.stub.game.PzGameLocator;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StubWriterTest {
    private static final String ROOT = "com/pzcore/stub/fixture/ApiRoot";
    private static final String MIDDLE = "com/pzcore/stub/fixture/ApiMiddle";

    @TempDir
    Path temp;

    @Test
    void writesCodeFreeStubsWithManifest() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class", MIDDLE + ".class");
        var output = temp.resolve("zombie.jar");

        var summary = new StubWriter(source).write(Set.of(ROOT, MIDDLE), output);

        assertEquals(2, summary.classes());
        assertEquals(69, summary.classMajor());
        assertTrue(Files.size(output) > 0);

        try (var zip = new ZipFile(output.toFile())) {
            assertEquals("META-INF/MANIFEST.MF", zip.entries().nextElement().getName());

            var manifest = new Manifest(zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")));
            var attributes = manifest.getMainAttributes();
            assertEquals("1", attributes.getValue("PzCore-Stub-Format"));
            assertEquals("signature-closure", attributes.getValue("PzCore-Stub-Scope"));
            assertEquals("2", attributes.getValue("PzCore-Stub-Classes"));
            assertEquals("69", attributes.getValue("PzCore-Class-Major"));
            assertEquals(summary.sha256(), attributes.getValue("PzCore-Game-SHA256"));
            assertEquals("pzcore.stubs", attributes.getValue("Automatic-Module-Name"));

            var model = ClassFile.of()
                    .parse(zip.getInputStream(zip.getEntry(ROOT + ".class")).readAllBytes());
            assertEquals(4, model.fields().size());
            assertTrue(model.methods().stream()
                    .anyMatch(m -> m.methodName().stringValue().equals("fail")));
            for (var method : model.methods()) {
                assertTrue(method.code().isEmpty(), method.methodName().stringValue());
            }
        }
    }

    @Test
    void outputIsReproducible() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class", MIDDLE + ".class");
        var first = temp.resolve("first.jar");
        var second = temp.resolve("second.jar");

        var writer = new StubWriter(source);
        writer.write(Set.of(ROOT, MIDDLE), first);
        writer.write(Set.of(ROOT, MIDDLE), second);

        assertArrayEquals(Files.readAllBytes(first), Files.readAllBytes(second));
    }

    @Test
    void skipsClassesMissingFromSource() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class");

        var summary = new StubWriter(source).write(Set.of(ROOT, "does/not/Exist"), temp.resolve("zombie.jar"));

        assertEquals(1, summary.classes());
    }

    @Test
    void reportsCurrentOutput() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class", MIDDLE + ".class");
        var output = temp.resolve("zombie.jar");
        var writer = new StubWriter(source);

        assertFalse(writer.isCurrent(output));

        writer.write(Set.of(ROOT, MIDDLE), output);

        assertTrue(writer.isCurrent(output));
    }

    @Test
    void reportsStaleAfterGameChanges() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class");
        var output = temp.resolve("zombie.jar");
        new StubWriter(source).write(Set.of(ROOT), output);

        var changed = TestJar.write(temp.resolve("changed.jar"), ROOT + ".class", MIDDLE + ".class");

        assertFalse(new StubWriter(changed).isCurrent(output));
    }

    @Test
    void writesFullScopeManifest() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), ROOT + ".class");
        var output = temp.resolve("full.jar");
        var writer = new StubWriter(source);

        writer.write(Set.of(ROOT), StubWriter.SCOPE_FULL, output);

        assertTrue(writer.isCurrent(output, StubWriter.SCOPE_FULL));
        assertFalse(writer.isCurrent(output, StubWriter.SCOPE));
    }

    @Test
    void writesGameVersionAndRevision() throws IOException {
        var source = writeJar(
                temp.resolve("game.jar"),
                Map.of(
                        ROOT + ".class", TestJar.readClass(ROOT + ".class"),
                        GameInfo.CORE_CLASS + ".class", CoreFixture.coreClass()));
        var output = temp.resolve("zombie.jar");

        new StubWriter(source).write(Set.of(ROOT), output);

        try (var zip = new ZipFile(output.toFile())) {
            var manifest = new Manifest(zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")));
            assertEquals("42.23.0-RC2", manifest.getMainAttributes().getValue("Implementation-Version"));
            assertEquals("a394c913e1", manifest.getMainAttributes().getValue("PzCore-Game-Revision"));
        }
    }

    private static Path writeJar(Path target, Map<String, byte[]> entries) throws IOException {
        try (var out = Files.newOutputStream(target);
                var zip = new ZipOutputStream(out)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return target;
    }

    @Test
    void realInstallStubWhenEnabled() throws IOException {
        Assumptions.assumeTrue(Boolean.getBoolean("pzcore.realInstall"));

        var installs = PzGameLocator.windows(null).findAll();
        assertFalse(installs.isEmpty());
        var gameJar = installs.getFirst().resolve("projectzomboid.jar");
        var closure = new ApiClosure(gameJar).classes();
        var output = temp.resolve("zombie.jar");

        var summary = new StubWriter(gameJar).write(closure, output);

        assertEquals(closure.size(), summary.classes());
        assertEquals(69, summary.classMajor());
        assertTrue(Files.size(output) > 5 * 1024 * 1024);
        assertTrue(Files.size(output) < 20 * 1024 * 1024);
        try (var zip = new ZipFile(output.toFile())) {
            var model = ClassFile.of()
                    .parse(zip.getInputStream(zip.getEntry("zombie/gameStates/MainScreenState.class"))
                            .readAllBytes());
            for (var method : model.methods()) {
                assertTrue(method.code().isEmpty(), method.methodName().stringValue());
            }
        }
    }
}
