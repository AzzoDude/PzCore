package com.pzcore.stub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    @TempDir
    Path temp;

    @Test
    void generatesStubFromExplicitGameDir() throws IOException {
        var game = Files.createDirectories(temp.resolve("game"));
        TestJar.write(
                game.resolve("projectzomboid.jar"),
                "zombie/gameStates/MainScreenState.class",
                "zombie/fixture/GameClass.class",
                "com/pzcore/stub/fixture/ApiRoot.class",
                "com/pzcore/stub/fixture/ApiMiddle.class",
                "com/pzcore/stub/fixture/ApiExternal.class",
                "com/pzcore/stub/fixture/ApiException.class");
        var output = temp.resolve("libs").resolve("zombie.jar");

        var exit = Main.run(new String[] {"stub", "--output", output.toString(), "--game-dir", game.toString()});

        assertEquals(0, exit);
        assertTrue(Files.isRegularFile(output));
        try (var zip = new ZipFile(output.toFile())) {
            assertNotNull(zip.getEntry("META-INF/MANIFEST.MF"));
            assertNotNull(zip.getEntry("zombie/fixture/GameClass.class"));
            assertNotNull(zip.getEntry("com/pzcore/stub/fixture/ApiRoot.class"));
        }
    }

    @Test
    void failsWithoutOutput() {
        assertEquals(2, Main.run(new String[] {"stub"}));
    }

    @Test
    void failsWhenGameIsMissing() {
        var exit = Main.run(new String[] {
            "stub",
            "--output",
            temp.resolve("zombie.jar").toString(),
            "--game-dir",
            temp.resolve("missing").toString()
        });

        assertEquals(1, exit);
    }
}
