package com.pzcore.agent;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

final class ModLoader {
    static final int FORMAT = 1;
    static final String FORMAT_KEY = "PzCore-Mod-Format";
    static final String TARGET_KEY = "PzCore-Patch-Target";
    static final String METHOD_KEY = "PzCore-Patch-Method";
    static final String DESCRIPTOR_KEY = "PzCore-Patch-Descriptor";
    static final String ENTER_KEY = "PzCore-Patch-Enter";
    static final String EXIT_KEY = "PzCore-Patch-Exit";

    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 1 << 20;

    private ModLoader() {}

    static LoadedMods load(Path path) {
        return load(path, HookTargets.ALLOWED);
    }

    static LoadedMods load(Path path, Set<String> allowedTargets) {
        if (path == null) {
            return LoadedMods.EMPTY;
        }
        var hooks = new HashMap<String, List<MethodHook>>();
        var jars = new ArrayList<Path>();
        try {
            if (Files.isDirectory(path)) {
                try (var stream = Files.list(path)) {
                    stream.filter(file -> file.getFileName().toString().endsWith(".jar"))
                            .sorted()
                            .forEach(jar -> {
                                if (loadJar(jar, hooks, allowedTargets)) {
                                    jars.add(jar);
                                }
                            });
                }
            } else if (Files.isRegularFile(path) && loadJar(path, hooks, allowedTargets)) {
                jars.add(path);
            }
        } catch (IOException e) {
            PzCoreAgent.log("mod scan failed: " + e.getClass().getName());
        }
        var registry = hooks.isEmpty() ? HookRegistry.EMPTY : new HookRegistry(hooks);
        return new LoadedMods(registry, List.copyOf(jars));
    }

    private static boolean loadJar(Path jar, Map<String, List<MethodHook>> hooks, Set<String> allowedTargets) {
        var loaded = new int[1];
        try (var file = new JarFile(jar.toFile())) {
            var manifest = file.getManifest();
            if (manifest == null || !isFormat(manifest.getMainAttributes().getValue(FORMAT_KEY))) {
                return false;
            }
            manifest.getEntries()
                    .forEach((name, section) -> loadSection(file, jar, name, section, hooks, allowedTargets, loaded));
        } catch (IOException e) {
            PzCoreAgent.log(
                    "mod " + jar.getFileName() + " failed: " + e.getClass().getName());
        }
        return loaded[0] > 0;
    }

    private static void loadSection(
            JarFile file,
            Path jar,
            String name,
            Attributes section,
            Map<String, List<MethodHook>> hooks,
            Set<String> allowedTargets,
            int[] loaded) {
        try {
            var target = section.getValue(TARGET_KEY);
            var method = section.getValue(METHOD_KEY);
            var descriptor = section.getValue(DESCRIPTOR_KEY);
            var enter = optional(section.getValue(ENTER_KEY));
            var exit = optional(section.getValue(EXIT_KEY));

            if (target == null || !target.startsWith("zombie/")) {
                skip(jar, name, "target must be a zombie/ class");
                return;
            }
            if (method == null || method.isBlank()) {
                skip(jar, name, "missing method");
                return;
            }
            if (descriptor == null || !descriptor.startsWith("(") || !descriptor.endsWith(")V")) {
                skip(jar, name, "descriptor must return void");
                return;
            }
            if (enter.isEmpty() && exit.isEmpty()) {
                skip(jar, name, "missing enter or exit");
                return;
            }
            if (!allowedTargets.contains(HookTargets.key(target, method, descriptor))) {
                skip(jar, name, "target not allowed");
                return;
            }
            if (!name.endsWith(".class")) {
                skip(jar, name, "not a class entry");
                return;
            }

            var entry = file.getJarEntry(name);
            if (entry == null) {
                skip(jar, name, "class not in jar");
                return;
            }

            byte[] bytes;
            try (var in = file.getInputStream(entry)) {
                bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
            }
            if (bytes.length > MAX_CLASS_BYTES) {
                skip(jar, name, "class too large");
                return;
            }

            var model = CLASS_FILE.parse(bytes);
            var hookDescriptor = hookDescriptor(target, descriptor);
            if (enter.isPresent() && !hasHook(model, enter.get(), hookDescriptor)) {
                skip(jar, name, "enter method does not match " + hookDescriptor);
                return;
            }
            if (exit.isPresent() && !hasHook(model, exit.get(), hookDescriptor)) {
                skip(jar, name, "exit method does not match " + hookDescriptor);
                return;
            }

            var hook = new MethodHook(
                    name.substring(0, name.length() - ".class".length()), method, descriptor, enter, exit);
            hooks.computeIfAbsent(target, key -> new ArrayList<>()).add(hook);
            loaded[0]++;
        } catch (Throwable t) {
            skip(jar, name, t.getClass().getName());
        }
    }

    static String hookDescriptor(String target, String descriptor) {
        var parameters = descriptor.substring(1, descriptor.indexOf(')'));
        return "(L" + target + ";" + parameters + ")V";
    }

    private static boolean hasHook(ClassModel model, String name, String descriptor) {
        for (var method : model.methods()) {
            if (method.methodName().stringValue().equals(name)
                    && method.methodType().stringValue().equals(descriptor)
                    && method.flags().has(AccessFlag.STATIC)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFormat(String value) {
        return value != null && value.trim().equals(Integer.toString(FORMAT));
    }

    private static Optional<String> optional(String value) {
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.trim());
    }

    private static void skip(Path jar, String name, String reason) {
        PzCoreAgent.log("mod " + jar.getFileName() + " " + name + " skipped: " + reason);
    }

    record LoadedMods(HookRegistry registry, List<Path> jars) {
        static final LoadedMods EMPTY = new LoadedMods(HookRegistry.EMPTY, List.of());
    }
}
