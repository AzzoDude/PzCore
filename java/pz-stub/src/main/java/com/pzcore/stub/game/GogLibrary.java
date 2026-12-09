package com.pzcore.stub.game;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

final class GogLibrary {
    static final String GAME_ID = "1453298883";

    private static final List<String> REGISTRY_KEYS = List.of(
            "HKLM\\SOFTWARE\\WOW6432Node\\GOG.com\\Games\\" + GAME_ID,
            "HKLM\\SOFTWARE\\GOG.com\\Games\\" + GAME_ID,
            "HKCU\\SOFTWARE\\GOG.com\\Games\\" + GAME_ID);
    private static final List<String> FOLDER_NAMES = List.of("Project Zomboid", "ProjectZomboid");
    private static final Pattern LIBRARY_PATH = Pattern.compile("\"libraryPath\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private GogLibrary() {}

    static List<Path> gameDirs(RegistryReader registry, Path programData) {
        var dirs = new LinkedHashSet<Path>();
        REGISTRY_KEYS.forEach(
                key -> registry.read(key, "path").flatMap(PathValues::parse).ifPresent(dirs::add));
        galaxyLibrary(programData).ifPresent(library -> FOLDER_NAMES.forEach(name -> dirs.add(library.resolve(name))));
        return List.copyOf(dirs);
    }

    static Optional<Path> galaxyLibrary(Path programData) {
        return programData == null
                ? Optional.empty()
                : parseGalaxyConfig(PathValues.readString(programData.resolve("GOG.com/Galaxy/config.json")));
    }

    static Optional<Path> parseGalaxyConfig(String json) {
        var matcher = LIBRARY_PATH.matcher(json);
        return matcher.find() ? PathValues.parse(Escapes.json(matcher.group(1))) : Optional.empty();
    }
}
