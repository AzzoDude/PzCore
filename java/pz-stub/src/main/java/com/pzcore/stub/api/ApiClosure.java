package com.pzcore.stub.api;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Computes the stub API surface: every {@code zombie/} class in the game jar plus the
 * non-JDK classes reachable from their signatures (superclasses, interfaces, field/method
 * types, exceptions and generics signatures), transitively. Breadth-first over the
 * {@link GameJar} entries.
 */
public final class ApiClosure {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final Pattern TYPE = Pattern.compile("L([^;<>]+)");

    private final Path path;
    private final GameJar shared;

    public ApiClosure(Path gameJar) {
        this.path = Objects.requireNonNull(gameJar);
        this.shared = null;
    }

    public ApiClosure(GameJar gameJar) {
        this.path = null;
        this.shared = Objects.requireNonNull(gameJar);
    }

    public Set<String> classes() throws IOException {
        var jar = shared != null ? shared : GameJar.open(path);
        try {
            return compute(jar);
        } finally {
            if (shared == null) {
                jar.close();
            }
        }
    }

    private static Set<String> compute(GameJar jar) throws IOException {
        var entries = jar.entries();
        var selected = new TreeSet<String>();
        var queue = new ArrayDeque<String>();
        for (var name : entries.keySet()) {
            if (name.startsWith("zombie/")) {
                selected.add(name);
                queue.add(name);
            }
        }

        for (var name = queue.poll(); name != null; name = queue.poll()) {
            var bytes = jar.read(name);
            if (bytes.isEmpty()) {
                continue;
            }
            for (var reference : references(CLASS_FILE.parse(bytes.get()))) {
                if (JdkPackages.isJdk(reference)) {
                    continue;
                }
                var resolved = resolve(reference, entries);
                if (resolved != null && selected.add(resolved)) {
                    queue.add(resolved);
                }
            }
        }
        return Set.copyOf(selected);
    }

    private static Set<String> references(ClassModel model) {
        var references = new HashSet<String>();
        model.superclass().ifPresent(entry -> references.add(entry.asInternalName()));
        for (var entry : model.interfaces()) {
            references.add(entry.asInternalName());
        }
        for (var field : model.fields()) {
            addTypes(references, field.fieldType().stringValue());
            field.findAttribute(Attributes.signature())
                    .ifPresent(attribute ->
                            addTypes(references, attribute.signature().stringValue()));
        }
        for (var method : model.methods()) {
            addTypes(references, method.methodType().stringValue());
            method.findAttribute(Attributes.exceptions())
                    .ifPresent(attribute ->
                            attribute.exceptions().forEach(entry -> references.add(entry.asInternalName())));
            method.findAttribute(Attributes.signature())
                    .ifPresent(attribute ->
                            addTypes(references, attribute.signature().stringValue()));
        }
        model.findAttribute(Attributes.signature())
                .ifPresent(
                        attribute -> addTypes(references, attribute.signature().stringValue()));
        return references;
    }

    private static void addTypes(Set<String> references, String descriptor) {
        var matcher = TYPE.matcher(descriptor);
        while (matcher.find()) {
            references.add(matcher.group(1));
        }
    }

    private static String resolve(String reference, Map<String, String> entries) {
        if (entries.containsKey(reference)) {
            return reference;
        }
        var normalized = reference.replace('.', '$');
        return entries.containsKey(normalized) ? normalized : null;
    }
}
