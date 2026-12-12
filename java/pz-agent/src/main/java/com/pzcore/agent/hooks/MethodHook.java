package com.pzcore.agent.hooks;

import com.pzcore.agent.method.MethodSignature;
import java.util.List;

/**
 * One discovered mod hook, bound to a target method.
 *
 * <p>A {@link Style#LEGACY} hook is a public static {@code onEnter*}/{@code onExit*} method.
 * An {@link Style#OVERRIDE} hook is a method that overrides a {@code zombie/} supertype method
 * 1:1 (same name and descriptor) in a class extending that supertype; its body is transplanted
 * into the target class and {@code super.<method>(...)} calls the original (or the next hook in
 * the chain).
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
        int order,
        Style style) {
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
                0,
                Style.LEGACY);
    }

    public MethodHook(
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            List<String> targetMethods,
            String targetParams,
            String targetDescriptor,
            boolean targetStatic,
            Phase phase,
            int order) {
        this(
                hookClass,
                hookMethod,
                hookDescriptor,
                targetMethods,
                targetParams,
                targetDescriptor,
                targetStatic,
                phase,
                order,
                Style.LEGACY);
    }

    /** Whether this is a faithful override-style hook (see {@link Style#OVERRIDE}). */
    public boolean isOverride() {
        return style == Style.OVERRIDE;
    }

    public MethodSignature hookSignature() {
        return MethodSignature.parse(hookDescriptor);
    }

    /** Classification of this hook for an already-parsed {@code signature} of its descriptor. */
    public Kind kind(MethodSignature signature) {
        return switch (phase) {
            case ENTER -> signature.returnType().equals("Z") ? Kind.ENTER_CANCEL : Kind.ENTER;
            case AROUND -> Kind.AROUND;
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
        EXIT,
        AROUND
    }

    public enum Kind {
        ENTER,
        ENTER_CANCEL,
        EXIT,
        EXIT_RETURN,
        EXIT_THROWN,
        AROUND
    }

    /** How the hook method was declared in the mod jar. */
    public enum Style {
        /** Convention-based {@code onEnter*}/{@code onExit*} static method. */
        LEGACY,
        /** Method overriding a {@code zombie/} supertype method 1:1; body is transplanted. */
        OVERRIDE
    }
}
