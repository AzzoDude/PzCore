package com.pzcore.fixture;

import zombie.fixture.AgentTarget;

public final class ModHook {
    public static void enter(AgentTarget target) {}

    public static void exit(AgentTarget target) {}

    public static void withArgs(AgentTarget target, int value) {}

    public void instance(AgentTarget target) {}
}
