package com.pzcore.agent.method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MethodSignatureTest {
    @Test
    void parsesParameters() {
        assertEquals("()", MethodSignature.parse("()V").params());
        assertEquals("(I)", MethodSignature.parse("(I)V").params());
        assertEquals(
                "(Lzombie/fixture/AgentTarget;I)",
                MethodSignature.parse("(Lzombie/fixture/AgentTarget;I)V").params());
    }

    @Test
    void listsParameterTypes() {
        assertEquals(
                List.of("Lzombie/fixture/AgentTarget;", "I"),
                MethodSignature.parse("(Lzombie/fixture/AgentTarget;I)V").parameterTypes());
        assertEquals(List.of(), MethodSignature.parse("()V").parameterTypes());
    }

    @Test
    void findsFirstAndLastParameter() {
        var signature = MethodSignature.parse("(Lzombie/fixture/AgentTarget;I)V");

        assertEquals(Optional.of("Lzombie/fixture/AgentTarget;"), signature.firstParameterType());
        assertEquals(Optional.of("I"), signature.lastParameterType());
        assertEquals(Optional.of("I"), MethodSignature.parse("(I)V").firstParameterType());
        assertEquals(Optional.of("[I"), MethodSignature.parse("([I)V").firstParameterType());
        assertEquals(Optional.empty(), MethodSignature.parse("()V").firstParameterType());
        assertEquals(Optional.empty(), MethodSignature.parse("()V").lastParameterType());
    }

    @Test
    void stripsFirstParameter() {
        assertEquals(
                "(I)", MethodSignature.parse("(Lzombie/fixture/AgentTarget;I)V").paramsAfterFirst());
        assertEquals(
                "()", MethodSignature.parse("(Lzombie/fixture/AgentTarget;)V").paramsAfterFirst());
        assertEquals("()", MethodSignature.parse("([I)V").paramsAfterFirst());
    }

    @Test
    void stripsLastParameter() {
        assertEquals(
                "(I)V",
                MethodSignature.parse("(ILjava/lang/String;)V")
                        .withoutLastParameter()
                        .descriptor());
        assertEquals("()", MethodSignature.parse("(I)V").withoutLastParameter().params());
        assertEquals("()V", MethodSignature.parse("()V").withoutLastParameter().descriptor());
    }

    @Test
    void detectsVoidReturnAndReadsReturnType() {
        assertTrue(MethodSignature.parse("()V").returnsVoid());
        assertTrue(MethodSignature.parse("(I)V").returnsVoid());
        assertFalse(MethodSignature.parse("()I").returnsVoid());
        assertFalse(MethodSignature.parse("()Ljava/lang/String;").returnsVoid());
        assertEquals(
                "Ljava/lang/String;",
                MethodSignature.parse("()Ljava/lang/String;").returnType());
    }

    @Test
    void buildsHookSignaturesByPrependingAppendingAndReturning() {
        var target = MethodSignature.parse("(I)I");

        assertEquals("(Lzombie/Foo;I)I", target.prependParameter("Lzombie/Foo;").descriptor());
        assertEquals(
                "(ILjava/lang/Throwable;)I",
                target.appendParameter("Ljava/lang/Throwable;").descriptor());
        assertEquals("(I)V", target.withReturn("V").descriptor());
    }
}
