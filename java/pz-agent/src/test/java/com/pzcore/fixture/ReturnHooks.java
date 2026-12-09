package com.pzcore.fixture;

import zombie.fixture.AgentTarget;

public final class ReturnHooks {
    public static boolean onEnterRender(AgentTarget target) {
        return false;
    }

    public static int onExitValue(AgentTarget target, int value) {
        return value;
    }

    public static void onExitExplode(AgentTarget target, Throwable thrown) {}
}
