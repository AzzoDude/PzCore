package com.pzcore.fixture;

import zombie.fixture.AgentTarget;

final class HiddenHooks {
    public static void onExitRender(AgentTarget target) {
        target.calls += 1;
    }
}
