package com.pzcore.agent.mods;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Lists the mod jars to scan: every {@code .jar} in a directory, or the single file given. */
final class ModScanner {
    private ModScanner() {}

    static List<Path> jars(Path path) throws IOException {
        if (path == null) {
            return List.of();
        }
        if (Files.isDirectory(path)) {
            try (var stream = Files.list(path)) {
                return stream.filter(file -> file.getFileName().toString().endsWith(".jar"))
                        .sorted()
                        .toList();
            }
        }
        return Files.isRegularFile(path) ? List.of(path) : List.of();
    }
}
