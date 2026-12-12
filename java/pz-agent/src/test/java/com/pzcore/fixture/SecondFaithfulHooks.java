package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Second chain layer for FaithfulTarget.render(): runs inside FaithfulHooks via super. */
public class SecondFaithfulHooks extends FaithfulTarget {
    @Override
    public void render() {
        calls += 100;
        super.render();
        calls += 10000;
    }
}
