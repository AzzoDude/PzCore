package com.pzcore.agent;

import java.util.Set;

final class HookTargets {
    static final Set<String> ALLOWED = Set.of("zombie/gameStates/MainScreenState#renderBackground()V");

    private HookTargets() {}

    static String key(String className, String methodName, String descriptor) {
        return className + "#" + methodName + descriptor;
    }
}
