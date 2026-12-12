package com.pzcore.fixture;

import zombie.fixture.FaithfulTarget;

/** Faithful override fixture: writes the game methods exactly as PZ source would. */
public class FaithfulHooks extends FaithfulTarget {
    private int seen;

    @Override
    public void render() {
        calls += 10;
        super.render();
        calls += 1000;
    }

    @Override
    public void render(int amount) {
        seen++;
        if (amount > 0) {
            calls += 1;
            super.render(amount);
        } else {
            calls += 2;
            super.render(amount);
        }
    }

    @Override
    public int value() {
        return helper(super.value());
    }

    private int helper(int x) {
        return x + seen;
    }

    // Static hiding: @Override is not allowed on static methods.
    public static void statik(int amount) {
        staticCalls += 100;
        FaithfulTarget.statik(amount);
    }

    @Override
    protected int prot() {
        shield += 5;
        return super.prot();
    }
}
