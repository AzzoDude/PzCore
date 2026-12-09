package com.pzcore.fixture;

import zombie.fixture.AgentTarget;

public final class AutoHooks {
    public static void onEnterRender(AgentTarget target) {
        target.calls += 10;
    }

    public static void enterRender(AgentTarget target) {
        target.calls += 11;
    }

    public static void onExitRender(AgentTarget target) {
        target.calls += 100;
    }

    public static void exitRender(AgentTarget target) {
        target.calls += 101;
    }

    public static void onEnterRender(AgentTarget target, int amount) {
        target.calls += amount;
    }

    public static void onExitValue(AgentTarget target) {
        target.calls += 1000;
    }

    public static void onExit(AgentTarget target) {
        target.calls += 500;
    }

    public static void onExitGPUInfo(AgentTarget target) {
        target.calls += 700;
    }

    public static void onEnterStatik(int amount) {
        AgentTarget.staticCalls += amount;
    }

    public static void onExitObject(Object target) {}

    public static void helper(AgentTarget target) {}

    public static int onExitReturnsInt(AgentTarget target) {
        return 1;
    }

    public void onExitInstance(AgentTarget target) {}

    static void onExitPackagePrivate(AgentTarget target) {}
}
