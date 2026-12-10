package com.pzcore.agent.mods;

import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.method.MethodSignature;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

/**
 * Scans one mod jar and extracts hook candidates: public static methods named
 * {@code onEnter*}/{@code onExit*} (bare {@code onEnter}/{@code onExit} target the lifecycle
 * methods of the same name). Anything rejected here is reported as a
 * {@link LoadedMods.Skipped} diagnostic, not logged.
 */
final class HookDiscovery {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 1 << 20;
    private static final String CLASS_SUFFIX = ".class";
    private static final byte[] ON_ENTER = "onEnter".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ON_EXIT = "onExit".getBytes(StandardCharsets.UTF_8);

    private HookDiscovery() {}

    /** A hook-shaped method found in a mod jar, not yet bound to a target. */
    record Candidate(
            Path jar,
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            MethodHook.Phase phase,
            String remainder,
            int order) {
        /** This candidate bound to a resolved target. */
        MethodHook hook(
                List<String> targetMethods, String targetParams, String targetDescriptor, boolean targetStatic) {
            return new MethodHook(
                    hookClass,
                    hookMethod,
                    hookDescriptor,
                    targetMethods,
                    targetParams,
                    targetDescriptor,
                    targetStatic,
                    phase,
                    order);
        }
    }

    private record HookName(MethodHook.Phase phase, String remainder) {}

    /** Candidates found in one jar plus the diagnostics produced while scanning it. */
    record Result(List<Candidate> candidates, List<LoadedMods.Skipped> skipped) {}

    static Result discover(Path jar) {
        var skipped = new ArrayList<LoadedMods.Skipped>();
        var candidates = discover(jar, skipped);
        return new Result(List.copyOf(candidates), List.copyOf(skipped));
    }

    static List<Candidate> discover(Path jar, List<LoadedMods.Skipped> skipped) {
        var candidates = new ArrayList<Candidate>();
        try (var file = new ZipFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                var name = entry.getName();
                if (!name.endsWith(CLASS_SUFFIX) || name.equals("module-info.class") || name.startsWith("META-INF/")) {
                    continue;
                }
                var hookClass = name.substring(0, name.length() - CLASS_SUFFIX.length());
                if (entry.getSize() > MAX_CLASS_BYTES) {
                    skip(skipped, jar, hookClass, "", "", "class too large");
                    continue;
                }
                byte[] bytes;
                try (var in = file.getInputStream(entry)) {
                    bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
                }
                if (bytes.length > MAX_CLASS_BYTES) {
                    skip(skipped, jar, hookClass, "", "", "class too large");
                    continue;
                }
                if (!mightDeclareHook(bytes)) {
                    continue;
                }
                discoverClass(jar, hookClass, bytes, candidates, skipped);
            }
        } catch (java.io.IOException | RuntimeException e) {
            skip(skipped, jar, "", "", "", e.getClass().getName());
        }
        return candidates;
    }

    private static void discoverClass(
            Path jar, String hookClass, byte[] bytes, List<Candidate> candidates, List<LoadedMods.Skipped> skipped) {
        ClassModel model;
        try {
            model = CLASS_FILE.parse(bytes);
        } catch (Throwable t) {
            skip(skipped, jar, hookClass, "", "", t.getClass().getName());
            return;
        }
        var publicClass = model.flags().has(AccessFlag.PUBLIC);
        var order = order(model);
        for (var method : model.methods()) {
            var methodName = method.methodName().stringValue();
            var hookName = parseHookName(methodName);
            if (hookName == null) {
                continue;
            }
            var descriptor = method.methodType().stringValue();
            if (!publicClass) {
                skip(skipped, jar, hookClass, methodName, descriptor, "hook class must be public");
                continue;
            }
            if (!isHookMethod(method, descriptor, hookName.phase())) {
                skip(
                        skipped,
                        jar,
                        hookClass,
                        methodName,
                        descriptor,
                        methodName + " must be public static with a supported signature");
                continue;
            }
            candidates.add(new Candidate(
                    jar, hookClass, methodName, descriptor, hookName.phase(), hookName.remainder(), order));
        }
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

    private static void skip(
            List<LoadedMods.Skipped> skipped,
            Path jar,
            String hookClass,
            String hookMethod,
            String descriptor,
            String reason) {
        skipped.add(new LoadedMods.Skipped(jar, hookClass, hookMethod, descriptor, reason));
    }

    /** Single pass for both needles, which share the {@code onE} prefix. */
    private static boolean mightDeclareHook(byte[] bytes) {
        for (var i = 0; i + 2 < bytes.length; i++) {
            if (bytes[i] != 'o' || bytes[i + 1] != 'n' || bytes[i + 2] != 'E') {
                continue;
            }
            if (matchesAt(bytes, i, ON_ENTER) || matchesAt(bytes, i, ON_EXIT)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAt(byte[] bytes, int offset, byte[] needle) {
        if (offset + needle.length > bytes.length) {
            return false;
        }
        for (var j = 0; j < needle.length; j++) {
            if (bytes[offset + j] != needle[j]) {
                return false;
            }
        }
        return true;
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

    private static boolean isHookMethod(
            java.lang.classfile.MethodModel method, String descriptor, MethodHook.Phase phase) {
        var flags = method.flags();
        var signature = MethodSignature.parse(descriptor);
        var cancels = phase == MethodHook.Phase.ENTER && signature.returnType().equals("Z");
        return flags.has(AccessFlag.PUBLIC)
                && flags.has(AccessFlag.STATIC)
                && (signature.returnsVoid() || cancels || phase == MethodHook.Phase.EXIT);
    }
}
