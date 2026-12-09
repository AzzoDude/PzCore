package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DescriptorsTest {
    @Test
    void parsesParameters() {
        assertEquals("()", Descriptors.paramsOf("()V"));
        assertEquals("(I)", Descriptors.paramsOf("(I)V"));
        assertEquals("(Lzombie/fixture/AgentTarget;I)", Descriptors.paramsOf("(Lzombie/fixture/AgentTarget;I)V"));
    }

    @Test
    void findsFirstParameter() {
        assertEquals(
                "Lzombie/fixture/AgentTarget;", Descriptors.firstParameterType("(Lzombie/fixture/AgentTarget;I)V"));
        assertEquals("I", Descriptors.firstParameterType("(I)V"));
        assertEquals("[I", Descriptors.firstParameterType("([I)V"));
        assertNull(Descriptors.firstParameterType("()V"));
    }

    @Test
    void stripsFirstParameter() {
        assertEquals("(I)", Descriptors.paramsAfterFirst("(Lzombie/fixture/AgentTarget;I)V"));
        assertEquals("()", Descriptors.paramsAfterFirst("(Lzombie/fixture/AgentTarget;)V"));
        assertEquals("()", Descriptors.paramsAfterFirst("([I)V"));
    }

    @Test
    void detectsVoidReturn() {
        assertTrue(Descriptors.returnsVoid("()V"));
        assertTrue(Descriptors.returnsVoid("(I)V"));
        assertFalse(Descriptors.returnsVoid("()I"));
        assertFalse(Descriptors.returnsVoid("()Ljava/lang/String;"));
    }
}
