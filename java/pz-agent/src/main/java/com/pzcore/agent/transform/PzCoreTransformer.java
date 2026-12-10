package com.pzcore.agent.transform;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Guards hook injection: only classes with registered hooks are parsed, JDK/agent classes are
 * never touched, and after {@link #MAX_FAILURES} transformation failures the transformer
 * disables itself (invoking {@code onDisabled}) instead of repeatedly breaking class loading.
 */
public final class PzCoreTransformer implements ClassFileTransformer {
    public static final int MAX_FAILURES = 5;

    private static final List<String> DENIED_PREFIXES =
            List.of("java/", "javax/", "jdk/", "sun/", "com/sun/", "com/pzcore/agent/");

    private final HookRegistry registry;
    private final HookInjector injector;
    private final TransformStats stats;
    private final AgentLogger logger;
    private final Consumer<PzCoreTransformer> onDisabled;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicBoolean disabled = new AtomicBoolean();

    public PzCoreTransformer(
            HookRegistry registry,
            HookInjector injector,
            TransformStats stats,
            AgentLogger logger,
            Consumer<PzCoreTransformer> onDisabled) {
        this.registry = Objects.requireNonNull(registry);
        this.injector = Objects.requireNonNull(injector);
        this.stats = Objects.requireNonNull(stats);
        this.logger = Objects.requireNonNull(logger);
        this.onDisabled = Objects.requireNonNull(onDisabled);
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
            var transformed = injector.inject(className, classfileBuffer, hooks);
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

    public TransformStats.Snapshot stats() {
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
            logger.log("transformation failed for " + className + ": "
                    + throwable.getClass().getName());
        }
        if (count >= MAX_FAILURES && disabled.compareAndSet(false, true)) {
            logger.log("transformer disabled after " + count + " failures");
            try {
                onDisabled.accept(this);
            } catch (Throwable _) {
                // The transformer stays disabled even if notification fails.
            }
        }
    }
}
