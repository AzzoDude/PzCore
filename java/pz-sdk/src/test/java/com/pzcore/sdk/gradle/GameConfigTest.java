package com.pzcore.sdk.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GameConfigTest {
    @TempDir
    Path temp;

    @Test
    void readsMainClassClasspathAndVmArgs() throws IOException {
        var launcher = temp.resolve("ProjectZomboid64.json");
        Files.writeString(launcher, """
                {
                  "mainClass": "zombie/gameStates/MainScreenState",
                  "classpath": [".", "projectzomboid.jar"],
                  "vmArgs": ["-Xmx2g", "-Dzomboid.steam=1"]
                }
                """);

        var config = GameConfig.read(launcher);

        assertEquals("zombie.gameStates.MainScreenState", config.mainClass());
        assertEquals(List.of(".", "projectzomboid.jar"), config.classpath());
        assertEquals(List.of("-Xmx2g", "-Dzomboid.steam=1"), config.vmArgs());
    }

    @Test
    void readsEmptyArrays() throws IOException {
        var launcher = temp.resolve("ProjectZomboid64.json");
        Files.writeString(launcher, "{\"classpath\": [], \"vmArgs\": []}");

        var config = GameConfig.read(launcher);

        assertEquals(List.of(".", "projectzomboid.jar"), config.classpath());
        assertEquals(GameConfig.defaults().vmArgs(), config.vmArgs());
    }
}
