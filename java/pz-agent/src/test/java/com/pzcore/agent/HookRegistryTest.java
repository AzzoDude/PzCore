package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class HookRegistryTest {
    private static final String TARGET = "zombie/gameStates/MainScreenState";

    @Test
    void emptyHasNoHooks() {
        assertTrue(HookRegistry.EMPTY.isEmpty());
        assertEquals(List.of(), HookRegistry.EMPTY.hooksFor(TARGET));
    }

    @Test
    void looksUpHooksByClass() {
        var hook = new MethodHook(TARGET, "renderBackground", "()V", Optional.of("enter"), Optional.of("exit"));
        var registry = new HookRegistry(Map.of(TARGET, List.of(hook)));

        assertFalse(registry.isEmpty());
        assertEquals(1, registry.size());
        assertEquals(List.of(hook), registry.hooksFor(TARGET));
        assertEquals(List.of(), registry.hooksFor("zombie/core/Core"));
    }

    @Test
    void copiesHooksFromCaller() {
        var hooks = new ArrayList<MethodHook>();
        hooks.add(new MethodHook(TARGET, "renderBackground", "()V", Optional.empty(), Optional.empty()));
        var registry = new HookRegistry(Map.of(TARGET, hooks));

        hooks.clear();

        assertEquals(1, registry.hooksFor(TARGET).size());
    }
}
