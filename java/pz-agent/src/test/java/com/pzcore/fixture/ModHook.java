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

    public static boolean cancel(AgentTarget target) {
        return target.branch == 1;
    }

    @SuppressWarnings("DoNotCallSuggester") // fixture: hook that always fails, exercised via injection
    public static void explode(AgentTarget target) {
        throw new IllegalStateException("boom");
    }

    public static void withArgs(AgentTarget target, int value) {
        target.calls += value;
    }

    public static int returnValue(AgentTarget target, int value) {
        return value * 2;
    }

    public static void thrown(AgentTarget target, Throwable thrown) {
        target.thrown = thrown.getClass().getSimpleName();
    }

    public static void statik(int value) {
        AgentTarget.staticCalls += value;
    }

    public void instance(AgentTarget target) {}
}
