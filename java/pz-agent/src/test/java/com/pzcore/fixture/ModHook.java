package com.pzcore.fixture;

import zombie.fixture.AgentTarget;

public final class ModHook {
    public static void enter(AgentTarget target) {
        target.calls += 10;
    }

    public static void enterTwice(AgentTarget target) {
        target.calls += 20;
    }

    public static void exit(AgentTarget target) {
        target.calls += 100;
    }

    public static void explode(AgentTarget target) {
        throw new IllegalStateException("boom");
    }

    public static void withArgs(AgentTarget target, int value) {
        target.calls += value;
    }

    public static void statik(int value) {
        AgentTarget.staticCalls += value;
    }

    public void instance(AgentTarget target) {}
}
