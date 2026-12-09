package com.pzcore.fixture;

import zombie.fixture.BenchTarget;

public final class AutoBenchHook {
    public static void onEnterRender(BenchTarget target) {
        target.value++;
    }

    public static void onExitRender(BenchTarget target) {
        target.value++;
    }
}
