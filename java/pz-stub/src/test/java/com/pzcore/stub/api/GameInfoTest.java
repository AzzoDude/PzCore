package com.pzcore.stub.api;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class GameInfoTest {
    @Test
    void readsVersionAndRevisionFromCoreInitializer() {
        assertEquals(new GameInfo("42.23.0-RC2", "a394c913e1"), GameInfo.parse(CoreFixture.coreClass()));
    }

    @Test
    void unknownWhenCoreCannotBeParsed() {
        assertEquals(GameInfo.UNKNOWN, GameInfo.parse(new byte[] {1, 2, 3}));
    }
}
