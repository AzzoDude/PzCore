package com.pzcore.agent.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        var hook = hook();
        var registry = new HookRegistry(Map.of(TARGET, List.of(hook)));

        assertFalse(registry.isEmpty());
        assertEquals(1, registry.size());
        assertEquals(List.of(hook), registry.hooksFor(TARGET));
        assertEquals(List.of(), registry.hooksFor("zombie/core/Core"));
    }

    @Test
    void copiesHooksFromCaller() {
        var hooks = new ArrayList<MethodHook>();
        hooks.add(hook());
        var registry = new HookRegistry(Map.of(TARGET, hooks));

        hooks.clear();

        assertEquals(1, registry.hooksFor(TARGET).size());
    }

    @Test
    void sortsAndDeduplicatesHooks() {
        var late = new MethodHook(
                "b/Hook", "exit", "()V", List.of("render"), "()", "()V", false, MethodHook.Phase.EXIT, 10);
        var early = new MethodHook(
                "a/Hook", "exit", "()V", List.of("render"), "()", "()V", false, MethodHook.Phase.EXIT, 0);
        var registry = new HookRegistry(Map.of(TARGET, List.of(late, early, late)));

        assertEquals(List.of(early, late), registry.hooksFor(TARGET));
    }

    private static MethodHook hook() {
        return new MethodHook(
                "com/example/MainMenuHello",
                "onExitRenderBackground",
                "(Lzombie/gameStates/MainScreenState;)V",
                List.of("renderBackground"),
                "()",
                "()V",
                false,
                MethodHook.Phase.EXIT);
    }
}
