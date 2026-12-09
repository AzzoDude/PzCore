package com.pzcore.stub.api;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.attribute.CodeAttribute;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class StubWriter {
    static final int FORMAT = 1;
    static final String SCOPE = "signature-closure";
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int BUFFER_SIZE = 8192;
    private static final String MANIFEST_ENTRY = "META-INF/MANIFEST.MF";

    private final Path gameJar;
    private String gameSha256;

    public StubWriter(Path gameJar) {
        this.gameJar = gameJar;
    }

    public boolean isCurrent(Path output) throws IOException {
        if (!Files.isRegularFile(output)) {
            return false;
        }
        try (var jar = new JarFile(output.toFile())) {
            var manifest = jar.getManifest();
            if (manifest == null) {
                return false;
            }
            var attributes = manifest.getMainAttributes();
            return Integer.toString(FORMAT).equals(attributes.getValue("PzCore-Stub-Format"))
                    && SCOPE.equals(attributes.getValue("PzCore-Stub-Scope"))
                    && sha256().equals(attributes.getValue("PzCore-Game-SHA256"));
        }
    }

    public Summary write(Set<String> classNames, Path output) throws IOException {
        var sha256 = sha256();
        var stubs = new TreeMap<String, byte[]>();
        var classMajor = 0;

        try (var zip = new ZipFile(gameJar.toFile())) {
            var names = new ArrayList<String>();
            var scan = zip.entries();
            while (scan.hasMoreElements()) {
                names.add(scan.nextElement().getName());
            }
            var entries = ApiClosure.effectiveEntries(names);
            for (var name : classNames) {
                var entryName = entries.get(name);
                if (entryName == null) {
                    continue;
                }
                var entry = zip.getEntry(entryName);
                if (entry == null) {
                    continue;
                }
                byte[] original;
                try (var in = zip.getInputStream(entry)) {
                    original = in.readAllBytes();
                }
                var model = CLASS_FILE.parse(original);
                classMajor = Math.max(classMajor, model.majorVersion());
                stubs.put(
                        name,
                        CLASS_FILE.transformClass(
                                model,
                                ClassTransform.transformingMethods(
                                        MethodTransform.dropping(element -> element instanceof CodeAttribute))));
            }
        }

        var manifest = new StubManifest()
                .put("Manifest-Version", "1.0")
                .put("Created-By", createdBy())
                .put("Implementation-Title", "Project Zomboid API Stubs")
                .put("Implementation-Vendor", "PzCore")
                .put("Specification-Title", "Project Zomboid")
                .put("Automatic-Module-Name", "pzcore.stubs")
                .put("PzCore-Stub-Format", Integer.toString(FORMAT))
                .put("PzCore-Stub-Scope", SCOPE)
                .put("PzCore-Stub-Classes", Integer.toString(stubs.size()))
                .put("PzCore-Class-Major", Integer.toString(classMajor))
                .put("PzCore-Game-SHA256", sha256)
                .toBytes();

        try (var out = Files.newOutputStream(output);
                var jar = new ZipOutputStream(out)) {
            writeEntry(jar, MANIFEST_ENTRY, manifest);
            for (var stub : stubs.entrySet()) {
                writeEntry(jar, stub.getKey() + ".class", stub.getValue());
            }
        }

        return new Summary(stubs.size(), Files.size(output), classMajor, sha256);
    }

    private static void writeEntry(ZipOutputStream jar, String name, byte[] bytes) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTime(0);
        jar.putNextEntry(entry);
        jar.write(bytes);
        jar.closeEntry();
    }

    private static String createdBy() {
        var version = StubWriter.class.getPackage().getImplementationVersion();
        return version == null ? "pzstub" : "pzstub " + version;
    }

    private String sha256() throws IOException {
        if (gameSha256 == null) {
            gameSha256 = sha256(gameJar);
        }
        return gameSha256;
    }

    private static String sha256(Path file) throws IOException {
        var digest = digest();
        try (var in = Files.newInputStream(file)) {
            var buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record Summary(int classes, long jarBytes, int classMajor, String sha256) {}
}
