package com.pzcore.agent.api;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.method.MethodSignature;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

/**
 * Index of every method declared by {@code zombie/} classes in the game jar, keyed by
 * method name + parameter descriptor. Used to resolve static hook targets, whose declaring
 * class cannot be derived from the hook signature alone.
 */
public final class GameApiIndex {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 4 << 20;

    public static final GameApiIndex EMPTY = new GameApiIndex(Map.of());

    private final Map<String, List<TargetMethod>> bySignature;

    private GameApiIndex(Map<String, List<TargetMethod>> bySignature) {
        var copy = new HashMap<String, List<TargetMethod>>();
        bySignature.forEach((key, methods) -> copy.put(key, List.copyOf(methods)));
        this.bySignature = Map.copyOf(copy);
    }

    public record TargetMethod(
            String className, String methodName, String params, String descriptor, boolean isStatic) {}

    public static GameApiIndex load(AgentLogger logger) {
        try {
            var jar = GameJarLocator.findGameJar();
            return jar == null ? EMPTY : fromJar(jar);
        } catch (Throwable t) {
            logger.log("game index unavailable: " + t.getClass().getName());
            return EMPTY;
        }
    }

    public static GameApiIndex fromJar(Path jar) throws IOException {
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
                var className = name.substring(0, name.length() - ".class".length());
                for (var target : methodsOf(bytes, className)) {
                    bySignature
                            .computeIfAbsent(target.methodName() + target.params(), key -> new ArrayList<>())
                            .add(target);
                }
            }
        }
        return new GameApiIndex(bySignature);
    }

    /** Indexable methods of one class; empty when the class cannot be parsed. */
    private static List<TargetMethod> methodsOf(byte[] bytes, String className) {
        try {
            var targets = new ArrayList<TargetMethod>();
            for (var method : CLASS_FILE.parse(bytes).methods()) {
                var methodName = method.methodName().stringValue();
                if (methodName.startsWith("<")) {
                    continue;
                }
                var descriptor = method.methodType().stringValue();
                targets.add(new TargetMethod(
                        className,
                        methodName,
                        MethodSignature.parse(descriptor).params(),
                        descriptor,
                        method.flags().has(AccessFlag.STATIC)));
            }
            return targets;
        } catch (Throwable _) {
            return List.of();
        }
    }

    public static GameApiIndex of(List<TargetMethod> methods) {
        var bySignature = new HashMap<String, List<TargetMethod>>();
        for (var method : methods) {
            bySignature
                    .computeIfAbsent(method.methodName() + method.params(), key -> new ArrayList<>())
                    .add(method);
        }
        return new GameApiIndex(bySignature);
    }

    public List<TargetMethod> find(List<String> methodNames, String params) {
        var result = new ArrayList<TargetMethod>();
        for (var name : methodNames) {
            result.addAll(bySignature.getOrDefault(name + params, List.of()));
        }
        return result;
    }

    public boolean isEmpty() {
        return bySignature.isEmpty();
    }
}
