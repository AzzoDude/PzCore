package com.pzcore.stub.game;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class SteamLibrary {
    private static final String APP_ID = "108600";
    private static final String DEFAULT_INSTALL_DIR = "ProjectZomboid";
    private static final Pattern PATH_VALUE = Pattern.compile("\"path\"\\s+\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern INSTALL_DIR_VALUE = Pattern.compile("\"installdir\"\\s+\"((?:[^\"\\\\]|\\\\.)*)\"");

    private SteamLibrary() {}

    static List<Path> defaultRoots() {
        return Stream.of("ProgramFiles(x86)", "ProgramFiles")
                .map(System::getenv)
                .filter(value -> value != null && !value.isBlank())
                .map(value -> Path.of(value).resolve("Steam"))
                .toList();
    }

    static List<Path> libraries(Path steamRoot) {
        if (!Files.isDirectory(steamRoot)) {
            return List.of();
        }
        var libraries = new LinkedHashSet<Path>();
        libraries.add(steamRoot);
        libraries.addAll(parseLibraries(PathValues.readString(steamRoot.resolve("steamapps/libraryfolders.vdf"))));
        return List.copyOf(libraries);
    }

    static Path gameDir(Path library) {
        var steamapps = library.resolve("steamapps");
        var manifest = steamapps.resolve("appmanifest_" + APP_ID + ".acf");
        var installDir = parseInstallDir(PathValues.readString(manifest))
                .filter(SteamLibrary::isSafeInstallDir)
                .orElse(DEFAULT_INSTALL_DIR);
        return steamapps.resolve("common").resolve(installDir);
    }

    /** A single folder name: no separators, no drive letters, no {@code .} or {@code ..}. */
    static boolean isSafeInstallDir(String value) {
        if (value == null || value.isBlank() || value.equals(".") || value.equals("..")) {
            return false;
        }
        if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0) {
            return false;
        }
        try {
            return !Path.of(value).isAbsolute();
        } catch (RuntimeException _) {
            return false;
        }
    }

    static List<Path> parseLibraries(String vdf) {
        return PATH_VALUE
                .matcher(vdf)
                .results()
                .map(matcher -> Escapes.vdf(matcher.group(1)))
                .flatMap(value -> PathValues.parse(value).stream())
                .toList();
    }

    static Optional<String> parseInstallDir(String acf) {
        var matcher = INSTALL_DIR_VALUE.matcher(acf);
        return matcher.find() ? Optional.of(Escapes.vdf(matcher.group(1))) : Optional.empty();
    }
}
