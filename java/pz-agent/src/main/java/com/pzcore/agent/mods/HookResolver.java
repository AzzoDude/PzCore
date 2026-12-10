package com.pzcore.agent.mods;

import com.pzcore.agent.api.GameApiIndex;
import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.method.MethodSignature;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.reflect.AccessFlag;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Binds a discovered {@link HookDiscovery.Candidate} to a concrete target method.
 *
 * <p>Instance hooks name their target class in the first parameter; static hooks are matched
 * against the {@link GameApiIndex} and must resolve to exactly one {@code zombie/} method.
 * Unresolvable candidates become {@link Resolution.Skipped} with a human-readable reason.
 */
final class HookResolver {
    private static final String THROWABLE_DESCRIPTOR = "Ljava/lang/Throwable;";

    private final ClassModelSource models;
    private final Supplier<GameApiIndex> indexSupplier;
    private GameApiIndex index;

    HookResolver(ClassModelSource models, Supplier<GameApiIndex> indexSupplier) {
        this.models = models;
        this.indexSupplier = indexSupplier;
    }

    sealed interface Resolution {
        record Resolved(String targetClass, MethodHook hook) implements Resolution {}

        record Skipped(String reason) implements Resolution {}
    }

    Resolution resolve(HookDiscovery.Candidate candidate) {
        var signature = MethodSignature.parse(candidate.hookDescriptor());
        var targetMethods = targetMethods(candidate.phase(), candidate.remainder());
        var firstParameter = signature.firstParameterType();
        if (firstParameter.isPresent()
                && firstParameter.get().startsWith("Lzombie/")
                && firstParameter.get().endsWith(";")) {
            return resolveInstance(candidate, signature, targetMethods, firstParameter.get());
        }
        return resolveStatic(candidate, signature, targetMethods);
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
        var model = models.load(targetClass);
        if (model.isEmpty()) {
            // Target class not loaded yet: bind by name/params and let the injector match later.
            return new Resolution.Resolved(
                    targetClass,
                    new MethodHook(
                            candidate.hookClass(),
                            candidate.hookMethod(),
                            candidate.hookDescriptor(),
                            targetMethods,
                            targetParams,
                            "",
                            false,
                            candidate.phase(),
                            candidate.order()));
        }
        var match = findMethod(model.get(), targetMethods, targetParams, false);
        if (match == null && candidate.phase() == MethodHook.Phase.EXIT) {
            var stripped = paramsWithoutLast(targetParams);
            if (!stripped.equals(targetParams)) {
                var strippedMatch = findMethod(model.get(), targetMethods, stripped, false);
                if (strippedMatch != null
                        && hasValidExtraParameter(
                                candidate.hookDescriptor(),
                                strippedMatch.methodType().stringValue())) {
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
                new MethodHook(
                        candidate.hookClass(),
                        candidate.hookMethod(),
                        candidate.hookDescriptor(),
                        List.of(match.methodName().stringValue()),
                        targetParams,
                        match.methodType().stringValue(),
                        false,
                        candidate.phase(),
                        candidate.order()));
    }

    private Resolution resolveStatic(
            HookDiscovery.Candidate candidate, MethodSignature signature, List<String> targetMethods) {
        var params = signature.params();
        var matches = staticMatches(targetMethods, params);
        if (matches.isEmpty() && candidate.phase() == MethodHook.Phase.EXIT) {
            var stripped = paramsWithoutLast(params);
            if (!stripped.equals(params)) {
                var candidates = staticMatches(targetMethods, stripped);
                if (candidates.size() == 1
                        && hasValidExtraParameter(
                                candidate.hookDescriptor(),
                                candidates.getFirst().descriptor())) {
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
                new MethodHook(
                        candidate.hookClass(),
                        candidate.hookMethod(),
                        candidate.hookDescriptor(),
                        List.of(target.methodName()),
                        target.params(),
                        target.descriptor(),
                        true,
                        candidate.phase(),
                        candidate.order()));
    }

    private static boolean isZombieTarget(String className) {
        return className != null && className.startsWith("zombie/");
    }

    private String declaringClass(String targetClass, List<String> methodNames, String params, boolean isStatic) {
        var current = targetClass;
        var seen = new HashSet<String>();
        while (current != null && seen.add(current)) {
            var model = models.load(current);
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

    private GameApiIndex index() {
        if (index == null) {
            index = Objects.requireNonNullElseGet(indexSupplier.get(), () -> GameApiIndex.EMPTY);
        }
        return index;
    }

    private static boolean hasValidExtraParameter(String hookDescriptor, String targetDescriptor) {
        var hook = MethodSignature.parse(hookDescriptor);
        var extra = hook.lastParameterType().orElse("");
        var targetReturn = MethodSignature.parse(targetDescriptor).returnType();
        if (hook.returnsVoid()) {
            return extra.equals(THROWABLE_DESCRIPTOR);
        }
        return extra.equals(targetReturn) && hook.returnType().equals(targetReturn);
    }

    private static String paramsWithoutLast(String params) {
        return MethodSignature.parse(params + "V").paramsWithoutLast();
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
            if (!MethodSignature.parse(method.methodType().stringValue())
                    .params()
                    .equals(params)) {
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
