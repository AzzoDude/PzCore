package com.pzcore.agent;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class HookRegistry {
    static final HookRegistry EMPTY = new HookRegistry(Map.of());

    private final Map<String, List<MethodHook>> hooksByClass;

    HookRegistry(Map<String, List<MethodHook>> hooksByClass) {
        var copy = new HashMap<String, List<MethodHook>>();
        hooksByClass.forEach((className, hooks) -> copy.put(className, List.copyOf(hooks)));
        this.hooksByClass = Map.copyOf(copy);
    }

    boolean isEmpty() {
        return hooksByClass.isEmpty();
    }

    int size() {
        return hooksByClass.size();
    }

    List<MethodHook> hooksFor(String className) {
        return hooksByClass.getOrDefault(className, List.of());
    }
}
