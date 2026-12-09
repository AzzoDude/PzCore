package com.pzcore.stub.game;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
}
