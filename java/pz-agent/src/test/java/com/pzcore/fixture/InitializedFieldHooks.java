package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Rejected at discovery: the field initializer would never run after transplanting. */
public class InitializedFieldHooks extends FaithfulTarget {
    private int counter = 5;

    @Override
    public void render() {
        counter++;
        calls += counter;
        super.render();
    }
}
