package com.pzcore.agent;

import java.lang.classfile.ClassFile;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class PzCoreTransformer implements ClassFileTransformer {
    static final int MAX_FAILURES = 5;

    private static final List<String> DENIED_PREFIXES =
            List.of("java/", "javax/", "jdk/", "sun/", "com/sun/", "com/pzcore/agent/");
    private static final ClassFile CLASS_FILE = ClassFile.of();

    private final Set<String> allowedClasses;
    private final Instrumentation instrumentation;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicBoolean disabled = new AtomicBoolean();

    PzCoreTransformer(Set<String> allowedClasses, Instrumentation instrumentation) {
        this.allowedClasses = Set.copyOf(allowedClasses);
        this.instrumentation = instrumentation;
    }

    @Override
    public byte[] transform(
            Module module,
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer) {
        if (disabled.get() || className == null || loader == null || classfileBuffer == null) {
            return null;
        }

        if (isDenied(className) || !allowedClasses.contains(className)) {
            return null;
        }

        try {
            CLASS_FILE.parse(classfileBuffer);
            return null;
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

    private static boolean isDenied(String className) {
        for (var prefix : DENIED_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private void recordFailure(String className, Throwable throwable) {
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
