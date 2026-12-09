package com.pzcore.fixture;

import zombie.fixture.BenchTarget;

public final class BenchHook {
    public static void enter(BenchTarget target) {
        target.value++;
    }

    public static void exit(BenchTarget target) {
        target.value++;
    }
}
