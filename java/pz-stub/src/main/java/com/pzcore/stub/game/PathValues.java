package com.pzcore.stub.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;

/** Best-effort parsing and reading of paths from the registry, environment and config files. */
final class PathValues {
    private PathValues() {}

    /** Parses {@code value} as a path; empty for {@code null}, blank or invalid values. */
    static Optional<Path> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Path.of(value));
        } catch (InvalidPathException _) {
            return Optional.empty();
        }
    }

    /** Reads a text file, or {@code ""} when it cannot be read (missing, locked, ...). */
    static String readString(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException _) {
            return "";
        }
    }
}
