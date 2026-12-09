package com.pzcore.stub.game;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PzGameLocatorTest {
    @TempDir
    Path temp;

    @Test
    void findsGameInSteamLibrary() throws IOException {
        var steam = Files.createDirectories(temp.resolve("Steam"));
        var library = Files.createDirectories(temp.resolve("Library"));
        writeLibraries(steam, library);
        var game = writeGame(library, "ProjectZomboid");

        assertEquals(List.of(game), locator(steam).findAll());
    }

    @Test
    void followsInstalldirFromAppManifest() throws IOException {
        var steam = Files.createDirectories(temp.resolve("Steam"));
        var library = Files.createDirectories(temp.resolve("Library"));
        writeLibraries(steam, library);
        writeManifest(library, "PZCustomDir");
        var game = writeGame(library, "PZCustomDir");

        assertEquals(List.of(game), locator(steam).findAll());
    }

    @Test
    void ignoresLibrariesWithoutGameJar() throws IOException {
        var steam = Files.createDirectories(temp.resolve("Steam"));
        var library = Files.createDirectories(temp.resolve("Library"));
        writeLibraries(steam, library);
        Files.createDirectories(library.resolve("steamapps").resolve("common").resolve("ProjectZomboid"));

        assertTrue(locator(steam).findAll().isEmpty());
    }

    @Test
    void ignoresJarWithoutGameMarker() throws IOException {
        var dir = Files.createDirectories(temp.resolve("ProjectZomboid"));
        writeGameDir(dir, "zombie/other/Class.class");

        assertFalse(PzGameLocator.isGame(dir));
    }

    @Test
    void prefersExplicitOverride() throws IOException {
        var steam = Files.createDirectories(temp.resolve("Steam"));
        writeGame(steam, "ProjectZomboid");
        var game = writeGame(temp.resolve("Custom"), "ProjectZomboid");
        var locator = new PzGameLocator(
                (key, name) -> Optional.of(steam.toString()), game, List.of(), temp.resolve("ProgramData"));

        assertEquals(List.of(game), locator.findAll());
    }

    @Test
    void findsGameInGogRegistry() throws IOException {
        var game = writeGameDir(temp.resolve("GogInstall"));
        RegistryReader registry =
                (key, name) -> key.contains(GogLibrary.GAME_ID) ? Optional.of(game.toString()) : Optional.empty();

        assertEquals(
                List.of(game), new PzGameLocator(registry, null, List.of(), temp.resolve("ProgramData")).findAll());
    }

    @Test
    void findsGameInGogGalaxyLibrary() throws IOException {
        var programData = Files.createDirectories(temp.resolve("ProgramData"));
        var library = Files.createDirectories(temp.resolve("GogLibrary"));
        var galaxy = Files.createDirectories(programData.resolve("GOG.com").resolve("Galaxy"));
        Files.writeString(galaxy.resolve("config.json"), """
                {
                  "libraryPath": "%s"
                }
                """.formatted(escape(library)));
        var game = writeGameDir(library.resolve("Project Zomboid"));
        RegistryReader registry = (key, name) -> Optional.empty();

        assertEquals(List.of(game), new PzGameLocator(registry, null, List.of(), programData).findAll());
    }

    @Test
    void deduplicatesSameLibrary() throws IOException {
        var steam = Files.createDirectories(temp.resolve("Steam"));
        var game = writeGame(steam, "ProjectZomboid");
        var vdf = """
                "libraryfolders"
                {
                  "0"
                  {
                    "path" "%s"
                  }
                }
                """.formatted(escape(steam));
        Files.writeString(steam.resolve("steamapps").resolve("libraryfolders.vdf"), vdf);

        assertEquals(List.of(game), locator(steam).findAll());
    }

    @Test
    void realInstallIsFoundWhenEnabled() {
        Assumptions.assumeTrue(Boolean.getBoolean("pzcore.realInstall"));

        var installs = PzGameLocator.windows(null).findAll();

        assertFalse(installs.isEmpty());
        assertTrue(PzGameLocator.isGame(installs.getFirst()));
    }

    private PzGameLocator locator(Path steam) {
        return new PzGameLocator(
                (key, name) -> Optional.of(steam.toString()), null, List.of(), temp.resolve("ProgramData"));
    }

    private static void writeLibraries(Path steam, Path library) throws IOException {
        Files.createDirectories(steam.resolve("steamapps"));
        var vdf = """
                "libraryfolders"
                {
                  "0"
                  {
                    "path" "%s"
                  }
                  "1"
                  {
                    "path" "%s"
                  }
                }
                """.formatted(escape(steam), escape(library));
        Files.writeString(steam.resolve("steamapps").resolve("libraryfolders.vdf"), vdf);
    }

    private static void writeManifest(Path library, String installDir) throws IOException {
        var steamapps = Files.createDirectories(library.resolve("steamapps"));
        var acf = """
                "AppState"
                {
                  "installdir" "%s"
                }
                """.formatted(installDir);
        Files.writeString(steamapps.resolve("appmanifest_108600.acf"), acf);
    }

    private static Path writeGame(Path library, String installDir) throws IOException {
        return writeGameDir(library.resolve("steamapps").resolve("common").resolve(installDir));
    }

    private static Path writeGameDir(Path dir) throws IOException {
        return writeGameDir(dir, "zombie/gameStates/MainScreenState.class");
    }

    private static Path writeGameDir(Path dir, String entryName) throws IOException {
        Files.createDirectories(dir);
        try (OutputStream out = Files.newOutputStream(dir.resolve("projectzomboid.jar"));
                ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(new byte[] {1, 2, 3});
            zip.closeEntry();
        }
        return dir.toRealPath();
    }

    private static String escape(Path path) {
        return path.toAbsolutePath().toString().replace("\\", "\\\\");
    }
}
