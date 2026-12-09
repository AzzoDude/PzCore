package com.pzcore.agent;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.JarFile;

final class ModLoader {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 1 << 20;

    private ModLoader() {}

    static LoadedMods load(Path path) {
        return load(path, GameApiIndex::load);
    }

    static LoadedMods load(Path path, Supplier<GameApiIndex> indexSupplier) {
        if (path == null) {
            return LoadedMods.EMPTY;
        }
        var hooks = new HashMap<String, List<MethodHook>>();
        var jars = new ArrayList<Path>();
        var index = new LazyIndex(indexSupplier);
        try {
            if (Files.isDirectory(path)) {
                try (var stream = Files.list(path)) {
                    stream.filter(file -> file.getFileName().toString().endsWith(".jar"))
                            .sorted()
                            .forEach(jar -> {
                                if (loadJar(jar, hooks, index)) {
                                    jars.add(jar);
                                }
                            });
                }
            } else if (Files.isRegularFile(path) && loadJar(path, hooks, index)) {
                jars.add(path);
            }
        } catch (IOException e) {
            PzCoreAgent.log("mod scan failed: " + e.getClass().getName());
        }
        var registry = hooks.isEmpty() ? HookRegistry.EMPTY : new HookRegistry(hooks);
        return new LoadedMods(registry, List.copyOf(jars));
    }

    private static boolean loadJar(Path jar, Map<String, List<MethodHook>> hooks, LazyIndex index) {
        var loaded = new int[1];
        try (var file = new JarFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var name = entry.getName();
                if (!name.endsWith(".class") || name.equals("module-info.class") || name.startsWith("META-INF/")) {
                    continue;
                }
                if (entry.getSize() > MAX_CLASS_BYTES) {
                    continue;
                }
                byte[] bytes;
                try (var in = file.getInputStream(entry)) {
                    bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
                }
                if (bytes.length > MAX_CLASS_BYTES || !mightDeclareHook(bytes)) {
                    continue;
                }
                loadClass(jar, name, bytes, hooks, index, loaded);
            }
        } catch (IOException | RuntimeException e) {
            PzCoreAgent.log(
                    "mod " + jar.getFileName() + " failed: " + e.getClass().getName());
        }
        return loaded[0] > 0;
    }

    private static void loadClass(
            Path jar,
            String entryName,
            byte[] bytes,
            Map<String, List<MethodHook>> hooks,
            LazyIndex index,
            int[] loaded) {
        ClassModel model;
        try {
            model = CLASS_FILE.parse(bytes);
        } catch (Throwable t) {
            skip(jar, entryName, t.getClass().getName());
            return;
        }
        var hookClass = entryName.substring(0, entryName.length() - ".class".length());
        var publicClass = model.flags().has(AccessFlag.PUBLIC);
        var order = order(model);
        for (var method : model.methods()) {
            var name = method.methodName().stringValue();
            var hookName = parseHookName(name);
            if (hookName == null) {
                continue;
            }
            if (!publicClass) {
                skip(jar, entryName, "hook class must be public");
                continue;
            }
            if (!isHookMethod(method, hookName.phase())) {
                skip(jar, entryName, name + " must be public static with a supported signature");
                continue;
            }
            var resolved = resolve(hookClass, method, hookName, index, order);
            if (resolved == null) {
                continue;
            }
            hooks.computeIfAbsent(resolved.targetClass(), key -> new ArrayList<>())
                    .add(resolved.hook());
            loaded[0]++;
        }
    }

    private static ResolvedHook resolve(
            String hookClass, MethodModel method, HookName hookName, LazyIndex index, int order) {
        var hookMethod = method.methodName().stringValue();
        var hookDescriptor = method.methodType().stringValue();
        var targetMethods = targetMethods(hookName);
        var firstParameter = Descriptors.firstParameterType(hookDescriptor);
        if (firstParameter != null && firstParameter.startsWith("Lzombie/") && firstParameter.endsWith(";")) {
            return resolveInstance(
                    hookClass, hookMethod, hookDescriptor, targetMethods, hookName.phase(), firstParameter, order);
        }
        return resolveStatic(hookClass, hookMethod, hookDescriptor, targetMethods, hookName.phase(), index, order);
    }

    private static ResolvedHook resolveInstance(
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            List<String> targetMethods,
            MethodHook.Phase phase,
            String firstParameter,
            int order) {
        var targetClass = firstParameter.substring(1, firstParameter.length() - 1);
        if (!HookTargets.isAllowed(targetClass)) {
            PzCoreAgent.log("mod " + hookClass + " " + hookMethod + " skipped: target must be a zombie/ class");
            return null;
        }
        var targetParams = Descriptors.paramsAfterFirst(hookDescriptor);
        var model = loadClassModel(targetClass);
        if (model == null) {
            return new ResolvedHook(
                    targetClass,
                    new MethodHook(
                            hookClass,
                            hookMethod,
                            hookDescriptor,
                            targetMethods,
                            targetParams,
                            "",
                            false,
                            phase,
                            order));
        }
        var match = findMethod(model, targetMethods, targetParams, false);
        if (match == null && phase == MethodHook.Phase.EXIT) {
            var stripped = HookDescriptors.paramsWithoutLast(targetParams);
            if (!stripped.equals(targetParams)) {
                var candidate = findMethod(model, targetMethods, stripped, false);
                if (candidate != null
                        && hasValidExtraParameter(
                                hookDescriptor, candidate.methodType().stringValue())) {
                    match = candidate;
                }
            }
        }
        if (match == null) {
            var declaring = declaringClass(targetClass, targetMethods, targetParams, false);
            var hint = declaring == null ? "" : " (declared on " + declaring + ", use it as the receiver)";
            PzCoreAgent.log("mod " + hookClass + " " + hookMethod + " skipped: no instance method " + targetMethods
                    + targetParams + " on " + targetClass + hint);
            return null;
        }
        return new ResolvedHook(
                targetClass,
                new MethodHook(
                        hookClass,
                        hookMethod,
                        hookDescriptor,
                        List.of(match.methodName().stringValue()),
                        targetParams,
                        match.methodType().stringValue(),
                        false,
                        phase,
                        order));
    }

    private static ResolvedHook resolveStatic(
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            List<String> targetMethods,
            MethodHook.Phase phase,
            LazyIndex index,
            int order) {
        var params = Descriptors.paramsOf(hookDescriptor);
        var matches = staticMatches(targetMethods, params, index);
        if (matches.isEmpty() && phase == MethodHook.Phase.EXIT) {
            var stripped = HookDescriptors.paramsWithoutLast(params);
            if (!stripped.equals(params)) {
                var candidates = staticMatches(targetMethods, stripped, index);
                if (candidates.size() == 1
                        && hasValidExtraParameter(
                                hookDescriptor, candidates.get(0).descriptor())) {
                    matches = candidates;
                }
            }
        }
        if (matches.size() != 1) {
            PzCoreAgent.log("mod " + hookClass + " " + hookMethod + " skipped: expected one static target for "
                    + targetMethods + params + " but found " + matches.size());
            return null;
        }
        var target = matches.get(0);
        if (!HookTargets.isAllowed(target.className())) {
            PzCoreAgent.log("mod " + hookClass + " " + hookMethod + " skipped: target must be a zombie/ class");
            return null;
        }
        return new ResolvedHook(
                target.className(),
                new MethodHook(
                        hookClass,
                        hookMethod,
                        hookDescriptor,
                        List.of(target.methodName()),
                        target.params(),
                        target.descriptor(),
                        true,
                        phase,
                        order));
    }

    private static int order(ClassModel model) {
        for (var field : model.fields()) {
            if (!field.fieldName().stringValue().equals("ORDER")) {
                continue;
            }
            if (!field.fieldType().stringValue().equals("I")) {
                continue;
            }
            var attribute = field.findAttribute(Attributes.constantValue());
            if (attribute.isPresent() && attribute.get().constant().constantValue() instanceof Integer value) {
                return value;
            }
        }
        return 0;
    }

    private static String declaringClass(
            String targetClass, List<String> methodNames, String params, boolean isStatic) {
        var current = targetClass;
        var seen = new HashSet<String>();
        while (current != null && seen.add(current)) {
            var model = loadClassModel(current);
            if (model == null) {
                return null;
            }
            if (findMethod(model, methodNames, params, isStatic) != null) {
                return current;
            }
            current = model.superclass().map(entry -> entry.asInternalName()).orElse(null);
        }
        return null;
    }

    private static List<GameApiIndex.TargetMethod> staticMatches(
            List<String> targetMethods, String params, LazyIndex index) {
        return index.get().find(targetMethods, params).stream()
                .filter(GameApiIndex.TargetMethod::isStatic)
                .toList();
    }

    private static boolean hasValidExtraParameter(String hookDescriptor, String targetDescriptor) {
        var extra = HookDescriptors.lastParameter(Descriptors.paramsOf(hookDescriptor));
        var targetReturn = HookDescriptors.returnType(targetDescriptor);
        if (Descriptors.returnsVoid(hookDescriptor)) {
            return extra.equals("Ljava/lang/Throwable;");
        }
        return extra.equals(targetReturn)
                && HookDescriptors.returnType(hookDescriptor).equals(targetReturn);
    }

    private static List<String> targetMethods(HookName hookName) {
        var remainder = hookName.remainder();
        if (remainder.isEmpty()) {
            return List.of(hookName.phase() == MethodHook.Phase.ENTER ? "enter" : "exit");
        }
        var decapitalized = Character.toLowerCase(remainder.charAt(0)) + remainder.substring(1);
        return decapitalized.equals(remainder) ? List.of(remainder) : List.of(decapitalized, remainder);
    }

    private static MethodModel findMethod(ClassModel model, List<String> methodNames, String params, boolean isStatic) {
        for (var method : model.methods()) {
            if (!methodNames.contains(method.methodName().stringValue())) {
                continue;
            }
            if (!Descriptors.paramsOf(method.methodType().stringValue()).equals(params)) {
                continue;
            }
            if (method.flags().has(AccessFlag.STATIC) != isStatic) {
                continue;
            }
            return method;
        }
        return null;
    }

    private static ClassModel loadClassModel(String internalName) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
            if (in == null) {
                return null;
            }
            var bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
            if (bytes.length > MAX_CLASS_BYTES) {
                return null;
            }
            return CLASS_FILE.parse(bytes);
        } catch (Throwable _) {
            return null;
        }
    }

    private static boolean mightDeclareHook(byte[] bytes) {
        return contains(bytes, "onEnter") || contains(bytes, "onExit");
    }

    private static boolean contains(byte[] bytes, String text) {
        var needle = text.getBytes(StandardCharsets.UTF_8);
        for (var i = 0; i <= bytes.length - needle.length; i++) {
            var match = true;
            for (var j = 0; j < needle.length; j++) {
                if (bytes[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
    }

    private static HookName parseHookName(String name) {
        if (name.startsWith("onEnter")) {
            return new HookName(MethodHook.Phase.ENTER, name.substring("onEnter".length()));
        }
        if (name.startsWith("onExit")) {
            return new HookName(MethodHook.Phase.EXIT, name.substring("onExit".length()));
        }
        return null;
    }

    private static boolean isHookMethod(MethodModel method, MethodHook.Phase phase) {
        var flags = method.flags();
        var descriptor = method.methodType().stringValue();
        var cancels = phase == MethodHook.Phase.ENTER && descriptor.endsWith(")Z");
        return flags.has(AccessFlag.PUBLIC)
                && flags.has(AccessFlag.STATIC)
                && (Descriptors.returnsVoid(descriptor) || cancels || phase == MethodHook.Phase.EXIT);
    }

    private static void skip(Path jar, String name, String reason) {
        PzCoreAgent.log("mod " + jar.getFileName() + " " + name + " skipped: " + reason);
    }

    private record HookName(MethodHook.Phase phase, String remainder) {}

    private record ResolvedHook(String targetClass, MethodHook hook) {}

    private static final class LazyIndex {
        private final Supplier<GameApiIndex> supplier;
        private GameApiIndex value;

        LazyIndex(Supplier<GameApiIndex> supplier) {
            this.supplier = supplier;
        }

        GameApiIndex get() {
            if (value == null) {
                value = supplier.get();
            }
            return value;
        }
    }

    record LoadedMods(HookRegistry registry, List<Path> jars) {
        static final LoadedMods EMPTY = new LoadedMods(HookRegistry.EMPTY, List.of());
    }
}
