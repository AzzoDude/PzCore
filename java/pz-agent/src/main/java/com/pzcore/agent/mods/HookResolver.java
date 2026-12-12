package com.pzcore.agent.mods;

import com.pzcore.agent.api.GameApiIndex;
import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.method.MethodSignature;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.reflect.AccessFlag;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Binds a discovered {@link HookDiscovery.Candidate} to a concrete target method.
 *
 * <p>Instance hooks name their target class in the first parameter; static hooks are matched
 * against the {@link GameApiIndex} and must resolve to exactly one {@code zombie/} method.
 * Override hooks name the same method as the hook; the target is the class in the hook's
 * superclass chain that declares it. Methods with no such declaration are helpers, not hooks,
 * and are skipped silently. Unresolvable candidates become {@link Resolution.Skipped} with a
 * human-readable reason.
 */
final class HookResolver {
    private static final String THROWABLE_DESCRIPTOR = "Ljava/lang/Throwable;";

    private final ClassModelSource models;
    private final Supplier<GameApiIndex> indexSupplier;
    private final Map<String, Optional<ClassModel>> modelCache = new HashMap<>();
    private GameApiIndex index;

    HookResolver(ClassModelSource models, Supplier<GameApiIndex> indexSupplier) {
        this.models = models;
        this.indexSupplier = indexSupplier;
    }

    sealed interface Resolution {
        record Resolved(String targetClass, MethodHook hook) implements Resolution {}

        record Skipped(String reason) implements Resolution {}

        /** Not a hook at all (an override-style helper method): no diagnostic, no registration. */
        record Ignored() implements Resolution {}
    }

    Resolution resolve(HookDiscovery.Candidate candidate) {
        var signature = MethodSignature.parse(candidate.hookDescriptor());
        if (candidate.style() == com.pzcore.agent.hooks.MethodHook.Style.OVERRIDE) {
            return resolveOverride(candidate, signature);
        }
        var targetMethods = targetMethods(candidate.phase(), candidate.remainder());
        var firstParameter = signature.firstParameterType();
        if (firstParameter.isPresent()
                && firstParameter.get().startsWith("Lzombie/")
                && firstParameter.get().endsWith(";")) {
            return resolveInstance(candidate, signature, targetMethods, firstParameter.get());
        }
        return resolveStatic(candidate, signature, targetMethods);
    }

    /**
     * Binds an override candidate to the declaring supertype method. A candidate with no
     * declared counterpart is a helper method (transplanted later when referenced), so it is
     * skipped without a diagnostic; a declared counterpart that cannot be hooked is reported.
     */
    private Resolution resolveOverride(HookDiscovery.Candidate candidate, MethodSignature signature) {
        var directSuperclass = candidate.superclass();
        var match = declaringMethod(directSuperclass, candidate.hookMethod(), signature.params());
        if (match == null) {
            return new Resolution.Ignored();
        }
        var method = match.method();
        var flags = method.flags();
        var label = match.className() + "#" + candidate.hookMethod() + signature.params();
        if (flags.has(AccessFlag.PRIVATE)) {
            return new Resolution.Skipped(
                    label + " is private and cannot be overridden - use a legacy onEnter/onExit hook");
        }
        if (flags.has(AccessFlag.FINAL)) {
            return new Resolution.Skipped(
                    label + " is final and cannot be overridden - use a legacy onEnter/onExit hook");
        }
        if (flags.has(AccessFlag.ABSTRACT)) {
            return new Resolution.Skipped(label + " is abstract in the game class - use a legacy onEnter/onExit hook");
        }
        if (candidate.hookStatic() != flags.has(AccessFlag.STATIC)) {
            return new Resolution.Skipped(label + " static mismatch with the hook declaration");
        }
        var targetDescriptor = method.methodType().stringValue();
        if (!signature
                        .returnType()
                        .equals(MethodSignature.parse(targetDescriptor).returnType())
                && (signature.returnType().length() == 1
                        || MethodSignature.parse(targetDescriptor).returnType().length() == 1)) {
            return new Resolution.Skipped(label + " return type does not match the hook declaration");
        }
        return new Resolution.Resolved(
                match.className(),
                candidate.hook(
                        List.of(candidate.hookMethod()),
                        signature.params(),
                        targetDescriptor,
                        flags.has(AccessFlag.STATIC)));
    }

    private record DeclaringMethod(String className, MethodModel method) {}

    /** The first declaration of {@code name(params)} walking up from {@code start}, or null. */
    private DeclaringMethod declaringMethod(String start, String name, String params) {
        var current = start;
        var seen = new HashSet<String>();
        while (current != null && seen.add(current)) {
            var model = loadModel(current);
            if (model.isEmpty()) {
                return null;
            }
            for (var method : model.get().methods()) {
                if (method.methodName().stringValue().equals(name)
                        && MethodSignature.paramsOf(method.methodType().stringValue())
                                .equals(params)) {
                    return new DeclaringMethod(current, method);
                }
            }
            current = model.get()
                    .superclass()
                    .map(entry -> entry.asInternalName())
                    .orElse(null);
        }
        return null;
    }

    private Resolution resolveInstance(
            HookDiscovery.Candidate candidate,
            MethodSignature signature,
            List<String> targetMethods,
            String firstParameter) {
        var targetClass = firstParameter.substring(1, firstParameter.length() - 1);
        if (!isZombieTarget(targetClass)) {
            return new Resolution.Skipped("target must be a zombie/ class");
        }
        var targetParams = signature.paramsAfterFirst();
        var model = loadModel(targetClass);
        if (model.isEmpty()) {
            // Target class not loaded yet: bind by name/params and let the injector match later.
            return new Resolution.Resolved(targetClass, candidate.hook(targetMethods, targetParams, "", false));
        }
        var match = findMethod(model.get(), targetMethods, targetParams, false);
        if (match == null && candidate.phase() == MethodHook.Phase.EXIT) {
            var stripped = signature.withoutLastParameter().paramsAfterFirst();
            if (!stripped.equals(targetParams)) {
                var strippedMatch = findMethod(model.get(), targetMethods, stripped, false);
                if (strippedMatch != null
                        && hasValidExtraParameter(
                                signature, strippedMatch.methodType().stringValue())) {
                    match = strippedMatch;
                }
            }
        }
        if (match == null) {
            var declaring = declaringClass(targetClass, targetMethods, targetParams, false);
            var hint = declaring == null ? "" : " (declared on " + declaring + ", use it as the receiver)";
            return new Resolution.Skipped(
                    "no instance method " + targetMethods + targetParams + " on " + targetClass + hint);
        }
        return new Resolution.Resolved(
                targetClass,
                candidate.hook(
                        List.of(match.methodName().stringValue()),
                        targetParams,
                        match.methodType().stringValue(),
                        false));
    }

    private Resolution resolveStatic(
            HookDiscovery.Candidate candidate, MethodSignature signature, List<String> targetMethods) {
        var params = signature.params();
        var matches = staticMatches(targetMethods, params);
        if (matches.isEmpty() && candidate.phase() == MethodHook.Phase.EXIT) {
            var stripped = signature.withoutLastParameter().params();
            if (!stripped.equals(params)) {
                var candidates = staticMatches(targetMethods, stripped);
                if (candidates.size() == 1
                        && hasValidExtraParameter(
                                signature, candidates.getFirst().descriptor())) {
                    matches = candidates;
                }
            }
        }
        if (matches.size() != 1) {
            return new Resolution.Skipped(
                    "expected one static target for " + targetMethods + params + " but found " + matches.size());
        }
        var target = matches.getFirst();
        if (!isZombieTarget(target.className())) {
            return new Resolution.Skipped("target must be a zombie/ class");
        }
        return new Resolution.Resolved(
                target.className(),
                candidate.hook(List.of(target.methodName()), target.params(), target.descriptor(), true));
    }

    private static boolean isZombieTarget(String className) {
        return className != null && className.startsWith("zombie/");
    }

    private String declaringClass(String targetClass, List<String> methodNames, String params, boolean isStatic) {
        var current = targetClass;
        var seen = new HashSet<String>();
        while (current != null && seen.add(current)) {
            var model = loadModel(current);
            if (model.isEmpty()) {
                return null;
            }
            if (findMethod(model.get(), methodNames, params, isStatic) != null) {
                return current;
            }
            current = model.get()
                    .superclass()
                    .map(entry -> entry.asInternalName())
                    .orElse(null);
        }
        return null;
    }

    private List<GameApiIndex.TargetMethod> staticMatches(List<String> targetMethods, String params) {
        return index().find(targetMethods, params).stream()
                .filter(GameApiIndex.TargetMethod::isStatic)
                .toList();
    }

    /** Class models by internal name, loaded (or found missing) once per resolve run. */
    private Optional<ClassModel> loadModel(String internalName) {
        return modelCache.computeIfAbsent(internalName, models::load);
    }

    private GameApiIndex index() {
        if (index == null) {
            index = Objects.requireNonNullElseGet(indexSupplier.get(), () -> GameApiIndex.EMPTY);
        }
        return index;
    }

    private static boolean hasValidExtraParameter(MethodSignature hook, String targetDescriptor) {
        var extra = hook.lastParameterType().orElse("");
        var targetReturn = MethodSignature.parse(targetDescriptor).returnType();
        if (hook.returnsVoid()) {
            return extra.equals(THROWABLE_DESCRIPTOR);
        }
        return extra.equals(targetReturn) && hook.returnType().equals(targetReturn);
    }

    private static List<String> targetMethods(MethodHook.Phase phase, String remainder) {
        if (remainder.isEmpty()) {
            return List.of(phase == MethodHook.Phase.ENTER ? "enter" : "exit");
        }
        var decapitalized = Character.toLowerCase(remainder.charAt(0)) + remainder.substring(1);
        return decapitalized.equals(remainder) ? List.of(remainder) : List.of(decapitalized, remainder);
    }

    private static MethodModel findMethod(ClassModel model, List<String> methodNames, String params, boolean isStatic) {
        for (var method : model.methods()) {
            if (!methodNames.contains(method.methodName().stringValue())) {
                continue;
            }
            if (!MethodSignature.paramsOf(method.methodType().stringValue()).equals(params)) {
                continue;
            }
            if (method.flags().has(AccessFlag.STATIC) != isStatic) {
                continue;
            }
            return method;
        }
        return null;
    }
}
