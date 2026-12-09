package com.pzcore.stub.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

public final class PzGameLocator {
    private static final String GAME_JAR = "projectzomboid.jar";
    private static final String GAME_MARKER = "zombie/gameStates/MainScreenState.class";
    private static final List<RegistryKey> STEAM_KEYS = List.of(
            new RegistryKey("HKCU\\Software\\Valve\\Steam", "SteamPath"),
            new RegistryKey("HKLM\\SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath"),
            new RegistryKey("HKLM\\SOFTWARE\\Valve\\Steam", "InstallPath"));

    private final RegistryReader registry;
    private final Path override;
    private final List<Path> fallbackRoots;
    private final Path programData;

    public PzGameLocator(RegistryReader registry, Path override) {
        this(registry, override, SteamLibrary.defaultRoots(), defaultProgramData());
    }

    PzGameLocator(RegistryReader registry, Path override, List<Path> fallbackRoots, Path programData) {
        this.registry = registry;
        this.override = override;
        this.fallbackRoots = List.copyOf(fallbackRoots);
        this.programData = programData;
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
        steamRoots()
                .forEach(root ->
                        SteamLibrary.libraries(root).forEach(library -> add(found, SteamLibrary.gameDir(library))));
        GogLibrary.gameDirs(registry, programData).forEach(dir -> add(found, dir));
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
        var real = normalize(candidate);
        found.putIfAbsent(real.toString(), real);
    }

    private List<Path> steamRoots() {
        var roots = new LinkedHashMap<String, Path>();
        STEAM_KEYS.forEach(key -> registry.read(key.key(), key.name()).ifPresent(value -> addRoot(roots, value)));
        fallbackRoots.forEach(fallback -> addRoot(roots, fallback.toString()));
        return List.copyOf(roots.values());
    }

    private static void addRoot(Map<String, Path> roots, String value) {
        PathValues.parse(value).filter(Files::isDirectory).ifPresent(path -> {
            var real = normalize(path);
            roots.putIfAbsent(real.toString(), real);
        });
    }

    private static Path normalize(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException _) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static Path defaultProgramData() {
        return PathValues.parse(System.getenv("ProgramData")).orElse(null);
    }

    private record RegistryKey(String key, String name) {}
}
