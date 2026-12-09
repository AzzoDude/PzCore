package com.pzcore.agent;

import java.io.File;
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
import java.util.jar.JarFile;

final class GameApiIndex {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 4 << 20;
    private static final String GAME_JAR_PROPERTY = "pzcore.gameJar";
    private static final String GAME_JAR_NAME = "projectzomboid.jar";

    static final GameApiIndex EMPTY = new GameApiIndex(Map.of());

    private final Map<String, List<TargetMethod>> bySignature;

    private GameApiIndex(Map<String, List<TargetMethod>> bySignature) {
        var copy = new HashMap<String, List<TargetMethod>>();
        bySignature.forEach((key, methods) -> copy.put(key, List.copyOf(methods)));
        this.bySignature = Map.copyOf(copy);
    }

    record TargetMethod(String className, String methodName, String params, String descriptor, boolean isStatic) {}

    static GameApiIndex load() {
        try {
            var jar = findGameJar();
            return jar == null ? EMPTY : fromJar(jar);
        } catch (Throwable t) {
            PzCoreAgent.log("game index unavailable: " + t.getClass().getName());
            return EMPTY;
        }
    }

    static GameApiIndex fromJar(Path jar) throws IOException {
        var bySignature = new HashMap<String, List<TargetMethod>>();
        try (var file = new JarFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var name = entry.getName();
                if (!name.startsWith("zombie/") || !name.endsWith(".class") || name.startsWith("META-INF/")) {
                    continue;
                }
                if (entry.getSize() > MAX_CLASS_BYTES) {
                    continue;
                }
                byte[] bytes;
                try (var in = file.getInputStream(entry)) {
                    bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
                }
                if (bytes.length > MAX_CLASS_BYTES) {
                    continue;
                }
                ClassModel model;
                try {
                    model = CLASS_FILE.parse(bytes);
                } catch (Throwable _) {
                    continue;
                }
                var className = name.substring(0, name.length() - ".class".length());
                for (var method : model.methods()) {
                    var methodName = method.methodName().stringValue();
                    if (methodName.startsWith("<")) {
                        continue;
                    }
                    var descriptor = method.methodType().stringValue();
                    var params = Descriptors.paramsOf(descriptor);
                    var target = new TargetMethod(
                            className,
                            methodName,
                            params,
                            descriptor,
                            method.flags().has(AccessFlag.STATIC));
                    bySignature
                            .computeIfAbsent(methodName + params, key -> new ArrayList<>())
                            .add(target);
                }
            }
        }
        return new GameApiIndex(bySignature);
    }

    static GameApiIndex of(List<TargetMethod> methods) {
        var bySignature = new HashMap<String, List<TargetMethod>>();
        for (var method : methods) {
            bySignature
                    .computeIfAbsent(method.methodName() + method.params(), key -> new ArrayList<>())
                    .add(method);
        }
        return new GameApiIndex(bySignature);
    }

    List<TargetMethod> find(List<String> methodNames, String params) {
        var result = new ArrayList<TargetMethod>();
        for (var name : methodNames) {
            result.addAll(bySignature.getOrDefault(name + params, List.of()));
        }
        return result;
    }

    boolean isEmpty() {
        return bySignature.isEmpty();
    }

    private static Path findGameJar() {
        var override = System.getProperty(GAME_JAR_PROPERTY);
        if (override != null && !override.isBlank()) {
            var path = Path.of(override);
            return Files.isRegularFile(path) ? path : null;
        }

        var classPath = System.getProperty("java.class.path");
        if (classPath == null) {
            return null;
        }
        Path fallback = null;
        for (var entry : classPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            var path = Path.of(entry);
            if (!Files.isRegularFile(path) || !containsZombieClasses(path)) {
                continue;
            }
            if (path.getFileName().toString().equals(GAME_JAR_NAME)) {
                return path;
            }
            if (fallback == null) {
                fallback = path;
            }
        }
        return fallback;
    }

    private static boolean containsZombieClasses(Path jar) {
        try (var file = new JarFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                if (entries.nextElement().getName().startsWith("zombie/")) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException _) {
        }
        return false;
    }
}
