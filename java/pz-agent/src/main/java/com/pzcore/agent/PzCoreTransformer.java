package com.pzcore.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class PzCoreTransformer implements ClassFileTransformer {
    static final int MAX_FAILURES = 5;

    private static final List<String> DENIED_PREFIXES =
            List.of("java/", "javax/", "jdk/", "sun/", "com/sun/", "com/pzcore/agent/");

    private final HookRegistry registry;
    private final Instrumentation instrumentation;
    private final TransformStats stats;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicBoolean disabled = new AtomicBoolean();

    PzCoreTransformer(HookRegistry registry, Instrumentation instrumentation) {
        this(registry, instrumentation, new TransformStats());
    }

    PzCoreTransformer(HookRegistry registry, Instrumentation instrumentation, TransformStats stats) {
        this.registry = registry;
        this.instrumentation = instrumentation;
        this.stats = stats;
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        stats.callback();
        if (className == null || loader == null || classfileBuffer == null) {
            return null;
        }

        if (registry.isEmpty()) {
            return null;
        }
        var hooks = registry.hooksFor(className);
        if (hooks.isEmpty()) {
            return null;
        }

        if (disabled.get() || isDenied(className)) {
            return null;
        }
        stats.nameHit();

        try {
            var transformed = HookInjector.inject(className, classfileBuffer, hooks);
            stats.parse();
            if (transformed != null) {
                stats.injection();
            }
            return transformed;
        } catch (Throwable t) {
            recordFailure(className, t);
            return null;
        }
    }

    boolean isDisabled() {
        return disabled.get();
    }

    int failureCount() {
        return failures.get();
    }

    TransformStats.Snapshot stats() {
        return stats.snapshot();
    }

    private static boolean isDenied(String className) {
        for (var prefix : DENIED_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private void recordFailure(String className, Throwable throwable) {
        stats.failure();
        var count = failures.incrementAndGet();
        if (count <= MAX_FAILURES) {
            PzCoreAgent.log("transformation failed for " + className + ": "
                    + throwable.getClass().getName());
        }
        if (count >= MAX_FAILURES && disabled.compareAndSet(false, true)) {
            PzCoreAgent.log("transformer disabled after " + count + " failures");
            if (instrumentation != null) {
                try {
                    instrumentation.removeTransformer(this);
                } catch (Throwable _) {
                }
            }
        }
    }
}
