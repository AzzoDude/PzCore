package com.pzcore.stub.game;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Steam installs: roots from the registry (plus fallbacks), then every configured library. */
final class SteamLibrarySource implements GameLibrarySource {
    private static final List<RegistryKey> STEAM_KEYS = List.of(
            new RegistryKey("HKCU\\Software\\Valve\\Steam", "SteamPath"),
            new RegistryKey("HKLM\\SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath"),
            new RegistryKey("HKLM\\SOFTWARE\\Valve\\Steam", "InstallPath"));

    private final RegistryReader registry;
    private final List<Path> fallbackRoots;

    SteamLibrarySource(RegistryReader registry, List<Path> fallbackRoots) {
        this.registry = registry;
        this.fallbackRoots = List.copyOf(fallbackRoots);
    }

    @Override
    public List<Path> gameDirs() {
        return steamRoots().stream()
                .flatMap(root -> SteamLibrary.libraries(root).stream())
                .map(SteamLibrary::gameDir)
                .toList();
    }

    private List<Path> steamRoots() {
        var roots = new LinkedHashMap<String, Path>();
        STEAM_KEYS.forEach(key -> registry.read(key.key(), key.name()).ifPresent(value -> addRoot(roots, value)));
        fallbackRoots.forEach(fallback -> addRoot(roots, fallback.toString()));
        return List.copyOf(roots.values());
    }

    private static void addRoot(Map<String, Path> roots, String value) {
        PathValues.parse(value).filter(Files::isDirectory).ifPresent(path -> {
            var real = PathValues.canonical(path);
            roots.putIfAbsent(real.toString(), real);
        });
    }

    private record RegistryKey(String key, String name) {}
}
