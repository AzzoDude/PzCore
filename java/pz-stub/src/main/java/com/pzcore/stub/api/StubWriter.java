package com.pzcore.stub.api;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.attribute.CodeAttribute;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes code-free stubs for a set of game classes: members and signatures are kept, method
 * bodies are dropped. The output jar carries a manifest describing the game jar it was
 * generated from, so {@link #isCurrent(Path)} can detect stale stubs. Instances are
 * immutable and reusable; a {@link GameJar}-backed instance borrows the jar (the caller
 * closes it), a path-backed instance opens one per operation.
 */
public final class StubWriter {
    static final int FORMAT = 1;
    public static final String SCOPE = "signature-closure";
    public static final String SCOPE_FULL = "full";

    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final String MANIFEST_ENTRY = "META-INF/MANIFEST.MF";

    private final Path path;
    private final GameJar shared;

    public StubWriter(Path gameJar) {
        this.path = Objects.requireNonNull(gameJar);
        this.shared = null;
    }

    public StubWriter(GameJar gameJar) {
        this.path = null;
        this.shared = Objects.requireNonNull(gameJar);
    }

    public boolean isCurrent(Path output) throws IOException {
        return isCurrent(output, SCOPE);
    }

    public boolean isCurrent(Path output, String scope) throws IOException {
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
                    && scope.equals(attributes.getValue("PzCore-Stub-Scope"))
                    && sha256().equals(attributes.getValue("PzCore-Game-SHA256"));
        }
    }

    public Summary write(Set<String> classNames, Path output) throws IOException {
        return write(classNames, SCOPE, output);
    }

    public Summary write(Set<String> classNames, String scope, Path output) throws IOException {
        var jar = shared != null ? shared : GameJar.open(path);
        try {
            return writeWith(jar, classNames, scope, output);
        } finally {
            if (shared == null) {
                jar.close();
            }
        }
    }

    private Summary writeWith(GameJar gameJar, Set<String> classNames, String scope, Path output) throws IOException {
        var sha256 = gameJar.sha256();
        var stubs = new TreeMap<String, byte[]>();
        var classMajor = 0;

        for (var name : classNames) {
            var original = gameJar.read(name);
            if (original.isEmpty()) {
                continue;
            }
            var model = CLASS_FILE.parse(original.get());
            classMajor = Math.max(classMajor, model.majorVersion());
            stubs.put(
                    name,
                    CLASS_FILE.transformClass(
                            model,
                            ClassTransform.transformingMethods(
                                    MethodTransform.dropping(element -> element instanceof CodeAttribute))));
        }

        var info = GameInfo.read(gameJar);
        var manifestBuilder = new StubManifest()
                .put("Manifest-Version", "1.0")
                .put("Created-By", createdBy())
                .put("Implementation-Title", "Project Zomboid API Stubs")
                .put("Implementation-Vendor", "PzCore")
                .put("Specification-Title", "Project Zomboid")
                .put("Automatic-Module-Name", "pzcore.stubs")
                .put("PzCore-Stub-Format", Integer.toString(FORMAT))
                .put("PzCore-Stub-Scope", scope)
                .put("PzCore-Stub-Classes", Integer.toString(stubs.size()))
                .put("PzCore-Class-Major", Integer.toString(classMajor))
                .put("PzCore-Game-SHA256", sha256);
        if (!info.version().isEmpty()) {
            manifestBuilder.put("Implementation-Version", info.version());
        }
        if (!info.revision().isEmpty()) {
            manifestBuilder.put("PzCore-Game-Revision", info.revision());
        }
        var manifest = manifestBuilder.toBytes();

        try (var out = Files.newOutputStream(output);
                var jar = new ZipOutputStream(out)) {
            writeEntry(jar, MANIFEST_ENTRY, manifest);
            for (var stub : stubs.entrySet()) {
                writeEntry(jar, stub.getKey() + ".class", stub.getValue());
            }
        }

        return new Summary(stubs.size(), Files.size(output), classMajor, sha256);
    }

    private String sha256() throws IOException {
        return shared != null ? shared.sha256() : GameJar.sha256(path);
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

    public record Summary(int classes, long jarBytes, int classMajor, String sha256) {}
}
