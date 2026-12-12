package com.pzcore.agent.hotswap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class EnhancedRedefinitionTest {
    private static final List<String> ENHANCED = List.of("-XX:+AllowEnhancedClassRedefinition");

    @Test
    void jetBrainsWithFlagIsEnhanced() {
        assertTrue(HotReload.enhancedRedefinition(ENHANCED, "JetBrains s.r.o."));
    }

    @Test
    void stockJdkWithFlagIsNotEnhanced() {
        assertFalse(HotReload.enhancedRedefinition(ENHANCED, "Eclipse Adoptium"));
        assertFalse(HotReload.enhancedRedefinition(ENHANCED, "Oracle Corporation"));
    }

    @Test
    void jetBrainsWithoutFlagIsNotEnhanced() {
        assertFalse(HotReload.enhancedRedefinition(List.of("-Xmx2g"), "JetBrains s.r.o."));
        assertFalse(HotReload.enhancedRedefinition(List.of(), "JetBrains s.r.o."));
    }

    @Test
    void unknownInputsAreNotEnhanced() {
        assertFalse(HotReload.enhancedRedefinition(null, null));
        assertFalse(HotReload.enhancedRedefinition(ENHANCED, null));
        assertFalse(HotReload.enhancedRedefinition(null, "JetBrains s.r.o."));
    }
}
