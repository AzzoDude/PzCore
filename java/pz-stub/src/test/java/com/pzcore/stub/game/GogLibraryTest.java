package com.pzcore.stub.game;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GogLibraryTest {
    @Test
    void parsesGalaxyLibraryPath() {
        var json = """
                {
                  "libraryPath": "D:\\\\GOG Games",
                  "other": 1
                }""";

        assertEquals(Optional.of(Path.of("D:\\GOG Games")), GogLibrary.parseGalaxyConfig(json));
    }

    @Test
    void unescapesJsonEscapes() {
        assertEquals("a\nb\tc\\d", Escapes.json("a\\nb\\tc\\\\d"));
    }

    @Test
    void ignoresMissingLibraryPath() {
        assertEquals(Optional.empty(), GogLibrary.parseGalaxyConfig("{\"other\":\"x\"}"));
    }

    @Test
    void includesRegistryInstall(@TempDir Path temp) {
        var game = temp.resolve("Project Zomboid");
        RegistryReader registry =
                (key, name) -> key.contains(GogLibrary.GAME_ID) ? Optional.of(game.toString()) : Optional.empty();

        assertEquals(List.of(game), GogLibrary.gameDirs(registry, null));
    }

    @Test
    void addsGalaxyLibraryCandidates(@TempDir Path temp) throws IOException {
        var programData = Files.createDirectories(temp.resolve("ProgramData"));
        var library = Files.createDirectories(temp.resolve("GogLibrary"));
        var galaxy = Files.createDirectories(programData.resolve("GOG.com").resolve("Galaxy"));
        Files.writeString(galaxy.resolve("config.json"), "{\"libraryPath\": \"%s\"}".formatted(escape(library)));
        RegistryReader registry = (key, name) -> Optional.empty();

        assertEquals(
                List.of(library.resolve("Project Zomboid"), library.resolve("ProjectZomboid")),
                GogLibrary.gameDirs(registry, programData));
    }

    private static String escape(Path path) {
        return path.toAbsolutePath().toString().replace("\\", "\\\\");
    }
}
