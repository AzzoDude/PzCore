package com.pzcore.agent;

final class HookTargets {
    private HookTargets() {}

    static boolean isAllowed(String className) {
        return className != null && className.startsWith("zombie/");
    }
}
