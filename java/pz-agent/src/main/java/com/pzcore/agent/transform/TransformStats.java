package com.pzcore.agent.transform;

import java.util.concurrent.atomic.AtomicLong;

public final class TransformStats {
    public static final String ENABLED_PROPERTY = "pzcore.stats";
    private static final boolean ENABLED = Boolean.getBoolean(ENABLED_PROPERTY);

    private final boolean enabled;
    private final AtomicLong callbacks = new AtomicLong();
    private final AtomicLong nameHits = new AtomicLong();
    private final AtomicLong parses = new AtomicLong();
    private final AtomicLong injections = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();

    public TransformStats() {
        this(ENABLED);
    }

    public TransformStats(boolean enabled) {
        this.enabled = enabled;
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    void callback() {
        if (enabled) {
            callbacks.incrementAndGet();
        }
    }

    void nameHit() {
        if (enabled) {
            nameHits.incrementAndGet();
        }
    }

    void parse() {
        if (enabled) {
            parses.incrementAndGet();
        }
    }

    void injection() {
        if (enabled) {
            injections.incrementAndGet();
        }
    }

    void failure() {
        if (enabled) {
            failures.incrementAndGet();
        }
    }

    Snapshot snapshot() {
        return new Snapshot(callbacks.get(), nameHits.get(), parses.get(), injections.get(), failures.get());
    }

    public record Snapshot(long callbacks, long nameHits, long parses, long injections, long failures) {}
}
