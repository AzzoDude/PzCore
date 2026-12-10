package com.pzcore.agent.mods;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Lists the mod jars to scan. Directories are walked recursively, because Project Zomboid stores
 * mods nested as {@code <ModID>/<version>/media/java/*.jar}; a file path is taken as-is. Roots are
 * scanned in order and duplicates (same real path) are dropped.
 */
final class ModScanner {
    private ModScanner() {}

    static List<Path> jars(List<Path> roots) throws IOException {
        var jars = new LinkedHashSet<Path>();
        for (var root : roots) {
            if (root == null) {
                continue;
            }
            if (Files.isDirectory(root)) {
                try (var stream = Files.walk(root)) {
                    stream.filter(Files::isRegularFile)
                            .filter(file -> file.getFileName().toString().endsWith(".jar"))
                            .map(ModScanner::canonical)
                            .sorted()
                            .forEach(jars::add);
                }
            } else if (Files.isRegularFile(root)) {
                jars.add(canonical(root));
            }
        }
        return List.copyOf(jars);
    }

    static List<Path> jars(Path root) throws IOException {
        return jars(List.of(root));
    }

    private static Path canonical(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException _) {
            return path.toAbsolutePath().normalize();
        }
    }
}
