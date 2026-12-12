package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Replacement fixture: never calls super, so the original body must not run. */
public class ReplacingHooks extends FaithfulTarget {
    @Override
    public void render() {
        calls += 42;
    }
}
