package com.pzcore.agent;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.jar.JarFile;

public final class Validate {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 1 << 20;

    private Validate() {}

    public static void main(String[] args) {
        var mods = option(args, "--mods");
        if (mods == null) {
            System.err.println("Usage: Validate --mods <path>");
            throw new IllegalArgumentException("--mods is required");
        }
        try {
            var report = validate(Path.of(mods));
            report.resolved().forEach(line -> System.out.println("resolved   " + line));
            report.unresolved().forEach(line -> System.out.println("unresolved " + line));
            System.out.println("hooks: " + report.resolved().size() + " resolved, "
                    + report.unresolved().size() + " unresolved");
            if (!report.isClean()) {
                throw new IllegalStateException(
                        "unresolved hooks: " + report.unresolved().size());
            }
        } catch (IOException e) {
            throw new IllegalStateException("validation failed", e);
        }
    }

    static Report validate(Path path) throws IOException {
        var mods = ModLoader.load(path);
        var resolvedKeys = new HashSet<String>();
        var resolved = new ArrayList<String>();
        for (var target : mods.registry().all().entrySet()) {
            for (var hook : target.getValue()) {
                resolvedKeys.add(hook.hookClass() + "#" + hook.hookMethod());
                resolved.add(hook.hookClass() + "#" + hook.hookMethod() + " -> " + target.getKey() + "#"
                        + String.join("|", hook.targetMethods()) + hook.targetParams() + " " + hook.phase());
            }
        }

        var unresolved = new ArrayList<String>();
        for (var jar : jars(path)) {
            try (var file = new JarFile(jar.toFile())) {
                var entries = file.entries();
                while (entries.hasMoreElements()) {
                    var entry = entries.nextElement();
                    var name = entry.getName();
                    if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.equals("module-info.class")) {
                        continue;
                    }
                    var hookClass = name.substring(0, name.length() - ".class".length());
                    try (var in = file.getInputStream(entry)) {
                        var bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
                        if (bytes.length > MAX_CLASS_BYTES) {
                            unresolved.add(hookClass + " (class too large)");
                            continue;
                        }
                        for (var method : CLASS_FILE.parse(bytes).methods()) {
                            var methodName = method.methodName().stringValue();
                            if (!methodName.startsWith("onEnter") && !methodName.startsWith("onExit")) {
                                continue;
                            }
                            if (!resolvedKeys.contains(hookClass + "#" + methodName)) {
                                unresolved.add(hookClass + "#" + methodName + " "
                                        + method.methodType().stringValue());
                            }
                        }
                    } catch (Throwable t) {
                        unresolved.add(hookClass + " (" + t.getClass().getSimpleName() + ")");
                    }
                }
            }
        }
        return new Report(List.copyOf(resolved), List.copyOf(unresolved));
    }

    private static List<Path> jars(Path path) throws IOException {
        if (Files.isDirectory(path)) {
            try (var stream = Files.list(path)) {
                return stream.filter(file -> file.getFileName().toString().endsWith(".jar"))
                        .sorted()
                        .toList();
            }
        }
        return Files.isRegularFile(path) ? List.of(path) : List.of();
    }

    private static String option(String[] args, String name) {
        for (var i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    record Report(List<String> resolved, List<String> unresolved) {
        boolean isClean() {
            return unresolved.isEmpty();
        }
    }
}
