package com.pzcore.stub.api;

import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

public final class ApiClosure {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final Pattern TYPE = Pattern.compile("L([^;<>]+)");
    private static final int TARGET_VERSION = 25;
    private static final Set<String> JDK_PACKAGES = jdkPackages();

    private final Path gameJar;

    public ApiClosure(Path gameJar) {
        this.gameJar = gameJar;
    }

    public Set<String> classes() throws IOException {
        try (var zip = new ZipFile(gameJar.toFile())) {
            var names = new ArrayList<String>();
            var scan = zip.entries();
            while (scan.hasMoreElements()) {
                names.add(scan.nextElement().getName());
            }
            var entries = effectiveEntries(names);

            var selected = new TreeSet<String>();
            var queue = new ArrayDeque<String>();
            for (var name : entries.keySet()) {
                if (name.startsWith("zombie/")) {
                    selected.add(name);
                    queue.add(name);
                }
            }

            while (!queue.isEmpty()) {
                var name = queue.remove();
                var entry = zip.getEntry(entries.get(name));
                if (entry == null) {
                    continue;
                }
                byte[] bytes;
                try (var in = zip.getInputStream(entry)) {
                    bytes = in.readAllBytes();
                }
                for (var reference : references(CLASS_FILE.parse(bytes))) {
                    if (isJdk(reference)) {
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
    }

    static Map<String, String> effectiveEntries(Iterable<String> names) {
        var versions = new HashMap<String, Integer>();
        var entries = new TreeMap<String, String>();
        for (var name : names) {
            if (!name.endsWith(".class") || name.endsWith("/module-info.class") || name.equals("module-info.class")) {
                continue;
            }
            if (name.startsWith("META-INF/versions/")) {
                var rest = name.substring("META-INF/versions/".length());
                var slash = rest.indexOf('/');
                if (slash < 0) {
                    continue;
                }
                int version;
                try {
                    version = Integer.parseInt(rest.substring(0, slash));
                } catch (NumberFormatException _) {
                    continue;
                }
                if (version > TARGET_VERSION) {
                    continue;
                }
                var className = rest.substring(slash + 1, rest.length() - ".class".length());
                var previous = versions.get(className);
                if (previous == null || version > previous) {
                    versions.put(className, version);
                    entries.put(className, name);
                }
            } else if (!name.startsWith("META-INF/")) {
                var className = name.substring(0, name.length() - ".class".length());
                if (!versions.containsKey(className)) {
                    entries.put(className, name);
                }
            }
        }
        return entries;
    }

    static boolean isJdk(String internalName) {
        var slash = internalName.lastIndexOf('/');
        var packageName = slash < 0 ? "" : internalName.substring(0, slash).replace('/', '.');
        return JDK_PACKAGES.contains(packageName);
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

    private static Set<String> jdkPackages() {
        var packages = new HashSet<String>();
        for (var module : ModuleLayer.boot().modules()) {
            packages.addAll(module.getPackages());
        }
        return Set.copyOf(packages);
    }
}
