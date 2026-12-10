package com.pzcore.agent.api;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Finds the game jar on the process classpath, preferring {@code projectzomboid.jar}. */
final class GameJarLocator {
    private static final String GAME_JAR_PROPERTY = "pzcore.gameJar";
    private static final String GAME_JAR_NAME = "projectzomboid.jar";
    private static final Pattern PATH_SEPARATOR = Pattern.compile(Pattern.quote(File.pathSeparator));

    private GameJarLocator() {}

    static Path findGameJar() {
        var override = System.getProperty(GAME_JAR_PROPERTY);
        if (override != null && !override.isBlank()) {
            var path = Path.of(override);
            return Files.isRegularFile(path) ? path : null;
        }

        var classPath = System.getProperty("java.class.path");
        if (classPath == null) {
            return null;
        }
        Path fallback = null;
        for (var entry : PATH_SEPARATOR.splitAsStream(classPath).toList()) {
            if (entry.isBlank()) {
                continue;
            }
            var path = Path.of(entry);
            if (!Files.isRegularFile(path) || !containsZombieClasses(path)) {
                continue;
            }
            if (path.getFileName().toString().equals(GAME_JAR_NAME)) {
                return path;
            }
            if (fallback == null) {
                fallback = path;
            }
        }
        return fallback;
    }

    private static boolean containsZombieClasses(Path jar) {
        try (var file = new JarFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                if (entries.nextElement().getName().startsWith("zombie/")) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException _) {
            return false;
        }
        return false;
    }
}
