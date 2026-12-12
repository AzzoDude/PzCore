package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Static-state fixture: initializer and static helper must transplant into the game class. */
public class StaticHooks extends FaithfulTarget {
    private static int counter = 40;

    private static int bump() {
        return ++counter;
    }

    @Override
    public void render() {
        calls += bump();
        super.render();
    }
}
