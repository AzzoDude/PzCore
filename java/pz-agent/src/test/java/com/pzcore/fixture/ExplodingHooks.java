package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Failing-hook fixture: the original method must still run (fail-open). */
public class ExplodingHooks extends FaithfulTarget {
    @Override
    public void render() {
        calls += 500;
        throw new IllegalStateException("hook boom");
    }
}
