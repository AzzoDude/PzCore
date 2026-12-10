package com.pzcore.agent.hooks;

import com.pzcore.agent.method.MethodSignature;
import java.util.List;

/**
 * One discovered mod hook: a public static method in a mod jar, bound to a target method.
 *
 * <p>{@code targetDescriptor} is empty while the target signature is not yet known (instance
 * hooks whose class is not loaded at scan time); the injector then matches on name and
 * parameters only.
 */
public record MethodHook(
        String hookClass,
        String hookMethod,
        String hookDescriptor,
        List<String> targetMethods,
        String targetParams,
        String targetDescriptor,
        boolean targetStatic,
        Phase phase,
        int order) {
    public MethodHook {
        targetMethods = List.copyOf(targetMethods);
    }

    public MethodHook(
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            List<String> targetMethods,
            String targetParams,
            String targetDescriptor,
            boolean targetStatic,
            Phase phase) {
        this(
                hookClass,
                hookMethod,
                hookDescriptor,
                targetMethods,
                targetParams,
                targetDescriptor,
                targetStatic,
                phase,
                0);
    }

    public MethodSignature hookSignature() {
        return MethodSignature.parse(hookDescriptor);
    }

    /** Classification of this hook, derived once from its phase and signature. */
    public Kind kind() {
        return kind(hookSignature());
    }

    /** Classification of this hook for an already-parsed {@code signature} of its descriptor. */
    public Kind kind(MethodSignature signature) {
        return switch (phase) {
            case ENTER -> signature.returnType().equals("Z") ? Kind.ENTER_CANCEL : Kind.ENTER;
            case EXIT -> {
                if (!signature.returnsVoid()) {
                    yield Kind.EXIT_RETURN;
                }
                yield signature
                                .lastParameterType()
                                .map("Ljava/lang/Throwable;"::equals)
                                .orElse(false)
                        ? Kind.EXIT_THROWN
                        : Kind.EXIT;
            }
        };
    }

    public enum Phase {
        ENTER,
        EXIT
    }

    public enum Kind {
        ENTER,
        ENTER_CANCEL,
        EXIT,
        EXIT_RETURN,
        EXIT_THROWN
    }
}
