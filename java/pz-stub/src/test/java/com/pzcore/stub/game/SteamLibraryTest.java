package com.pzcore.stub.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SteamLibraryTest {
    @Test
    void parsesEscapedLibraryPaths() {
        var vdf = """
                "libraryfolders"
                {
                  "0"
                  {
                    "path" "C:\\\\Program Files (x86)\\\\Steam"
                  }
                  "1"
                  {
                    "path" "D:\\\\SteamLibrary"
                  }
                }
                """;

        assertEquals(
                List.of(Path.of("C:\\Program Files (x86)\\Steam"), Path.of("D:\\SteamLibrary")),
                SteamLibrary.parseLibraries(vdf));
    }

    @Test
    void parsesInstallDir() {
        var acf = """
                "AppState"
                {
                  "name" "Project Zomboid"
                  "installdir" "ProjectZomboid"
                }
                """;

        assertEquals(Optional.of("ProjectZomboid"), SteamLibrary.parseInstallDir(acf));
    }

    @Test
    void unescapesQuotedValues() {
        assertEquals("C:\\Program Files\\Steam", Escapes.vdf("C:\\\\Program Files\\\\Steam"));
    }

    @Test
    void rejectsUnsafeInstallDirs() {
        for (var value : List.of("..", ".", "..\\\\evil", "a/b", "C:\\\\evil", "", "  ")) {
            assertFalse(SteamLibrary.isSafeInstallDir(value), value);
        }
        assertTrue(SteamLibrary.isSafeInstallDir("ProjectZomboid"));
        assertTrue(SteamLibrary.isSafeInstallDir("PZ Custom"));
    }

    @Test
    void fallsBackToDefaultForUnsafeInstallDir(@TempDir Path temp) throws IOException {
        var steamapps = Files.createDirectories(temp.resolve("steamapps"));
        Files.writeString(steamapps.resolve("appmanifest_108600.acf"), "\"installdir\" \"..\\\\evil\"");

        assertEquals(steamapps.resolve("common").resolve("ProjectZomboid"), SteamLibrary.gameDir(temp));
    }
}
