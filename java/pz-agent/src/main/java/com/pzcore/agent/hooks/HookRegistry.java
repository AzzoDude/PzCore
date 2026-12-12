package com.pzcore.agent.hooks;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable index of hooks by target class, sorted by {@code ORDER} and de-duplicated. */
public final class HookRegistry {
    public static final HookRegistry EMPTY = new HookRegistry(Map.of());

    private static final Comparator<MethodHook> ORDER = Comparator.comparingInt(MethodHook::order)
            .thenComparing(MethodHook::hookClass)
            .thenComparing(MethodHook::hookMethod)
            .thenComparing(MethodHook::hookDescriptor)
            .thenComparing(MethodHook::phase);

    private final Map<String, List<MethodHook>> hooksByClass;

    public HookRegistry(Map<String, List<MethodHook>> hooksByClass) {
        var copy = new HashMap<String, List<MethodHook>>();
        hooksByClass.forEach((className, hooks) -> copy.put(className, normalize(hooks)));
        this.hooksByClass = Map.copyOf(copy);
    }

    public boolean isEmpty() {
        return hooksByClass.isEmpty();
    }

    public int size() {
        return hooksByClass.size();
    }

    public List<MethodHook> hooksFor(String className) {
        return hooksByClass.getOrDefault(className, List.of());
    }

    public Map<String, List<MethodHook>> all() {
        return hooksByClass;
    }

    private static List<MethodHook> normalize(List<MethodHook> hooks) {
        var unique = new LinkedHashMap<String, MethodHook>();
        hooks.stream()
                .sorted(ORDER)
                .forEach(hook -> unique.putIfAbsent(
                        hook.hookClass() + "#" + hook.hookMethod() + hook.hookDescriptor() + hook.phase()
                                + hook.style(),
                        hook));
        return List.copyOf(unique.values());
    }
}
