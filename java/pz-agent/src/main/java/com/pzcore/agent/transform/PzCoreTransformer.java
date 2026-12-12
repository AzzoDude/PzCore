package com.pzcore.agent.transform;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Guards hook injection: only classes with registered hooks are parsed, JDK/agent classes are
 * never touched, and after {@link #MAX_FAILURES} transformation failures the transformer
 * disables itself (invoking {@code onDisabled}) instead of repeatedly breaking class loading.
 *
 * <p>For hot reload, the transformer is registered as retransformable. The original bytes of
 * every class transformed with override hooks are cached; a retransform/redefine callback
 * re-runs injection from those cached originals (never from the already-transformed bytes,
 * which would double-apply hooks), so a changed hook body can be re-transplanted live. The
 * JVM only accepts the result when the new schema matches — enhanced JVMs (JetBrains Runtime
 * with {@code -XX:+AllowEnhancedClassRedefinition}) also accept added synthetic
 * fields/methods. Redefined class bytes are additionally reported to
 * {@code onRedefined} so fresh hook-class bytes can be recorded.
 */
public final class PzCoreTransformer implements ClassFileTransformer {
    public static final int MAX_FAILURES = 5;

    private static final int MAX_CACHED_ORIGINALS = 4096;
    private static final List<String> DENIED_PREFIXES =
            List.of("java/", "javax/", "jdk/", "sun/", "com/sun/", "com/pzcore/agent/");

    private final HookRegistry registry;
    private final HookInjector injector;
    private final TransformStats stats;
    private final AgentLogger logger;
    private final Consumer<PzCoreTransformer> onDisabled;
    private final BiConsumer<String, byte[]> onRedefined;
    private final Map<String, byte[]> originals = new ConcurrentHashMap<>();
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicBoolean disabled = new AtomicBoolean();

    public PzCoreTransformer(
            HookRegistry registry,
            HookInjector injector,
            TransformStats stats,
            AgentLogger logger,
            Consumer<PzCoreTransformer> onDisabled) {
        this(registry, injector, stats, logger, onDisabled, null);
    }

    public PzCoreTransformer(
            HookRegistry registry,
            HookInjector injector,
            TransformStats stats,
            AgentLogger logger,
            Consumer<PzCoreTransformer> onDisabled,
            BiConsumer<String, byte[]> onRedefined) {
        this.registry = Objects.requireNonNull(registry);
        this.injector = Objects.requireNonNull(injector);
        this.stats = Objects.requireNonNull(stats);
        this.logger = Objects.requireNonNull(logger);
        this.onDisabled = Objects.requireNonNull(onDisabled);
        this.onRedefined = onRedefined;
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

        var redefining = classBeingRedefined != null;
        if (redefining && onRedefined != null) {
            try {
                onRedefined.accept(className, classfileBuffer);
            } catch (Throwable _) {
                // Recording fresh bytes must never disturb class loading.
            }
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

        var source = classfileBuffer;
        if (redefining) {
            source = originals.get(className);
            if (source == null) {
                // No cached original (class was loaded before override caching or the cache
                // is full): keep the current definition rather than double-applying hooks.
                return null;
            }
        }

        try {
            var transformed = injector.inject(className, source, hooks);
            stats.parse();
            if (transformed != null) {
                stats.injection();
                if (!redefining && hasOverride(hooks) && originals.size() < MAX_CACHED_ORIGINALS) {
                    originals.putIfAbsent(className, classfileBuffer);
                }
            }
            return transformed;
        } catch (Throwable t) {
            recordFailure(className, t);
            return null;
        }
    }

    private static boolean hasOverride(List<MethodHook> hooks) {
        for (var hook : hooks) {
            if (hook.isOverride()) {
                return true;
            }
        }
        return false;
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
