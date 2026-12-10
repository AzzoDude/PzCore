package com.pzcore.stub.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

/**
 * Finds Project Zomboid installs by asking each {@link GameLibrarySource} for candidate
 * directories and keeping those that really contain the game. An explicit override wins and
 * short-circuits discovery.
 */
public final class PzGameLocator {
    private static final String GAME_JAR = "projectzomboid.jar";
    private static final String GAME_MARKER = "zombie/gameStates/MainScreenState.class";

    private final Path override;
    private final List<GameLibrarySource> sources;

    public PzGameLocator(RegistryReader registry, Path override) {
        this(registry, override, SteamLibrary.defaultRoots(), defaultProgramData());
    }

    PzGameLocator(RegistryReader registry, Path override, List<Path> fallbackRoots, Path programData) {
        this(
                override,
                List.of(new SteamLibrarySource(registry, fallbackRoots), new GogLibrarySource(registry, programData)));
    }

    PzGameLocator(Path override, List<GameLibrarySource> sources) {
        this.override = override;
        this.sources = List.copyOf(sources);
    }

    public static PzGameLocator windows(Path override) {
        return new PzGameLocator(WindowsRegistry.system(), override);
    }

    public List<Path> findAll() {
        var found = new LinkedHashMap<String, Path>();
        if (override != null) {
            add(found, override);
            return List.copyOf(found.values());
        }
        sources.forEach(source -> source.gameDirs().forEach(dir -> add(found, dir)));
        return List.copyOf(found.values());
    }

    static boolean isGame(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) {
            return false;
        }
        var jar = dir.resolve(GAME_JAR);
        if (!Files.isRegularFile(jar)) {
            return false;
        }
        try (var zip = new ZipFile(jar.toFile())) {
            return zip.getEntry(GAME_MARKER) != null;
        } catch (IOException _) {
            return false;
        }
    }

    private static void add(Map<String, Path> found, Path candidate) {
        if (!isGame(candidate)) {
            return;
        }
        var real = PathValues.canonical(candidate);
        found.putIfAbsent(real.toString(), real);
    }

    private static Path defaultProgramData() {
        return PathValues.parse(System.getenv("ProgramData")).orElse(null);
    }
}
