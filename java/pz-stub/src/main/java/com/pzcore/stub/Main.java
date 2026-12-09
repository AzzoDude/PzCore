package com.pzcore.stub;

import com.pzcore.stub.game.PzGameLocator;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

public final class Main {
    void main(String[] args) {
        var installs = PzGameLocator.windows(gameDirOverride(args)).findAll();
        if (installs.isEmpty()) {
            System.err.println("Project Zomboid was not found.");
            System.err.println("Pass --game-dir <path> or set PZ_GAME_DIR.");
            System.exit(1);
            return;
        }
        installs.forEach(System.out::println);
    }

    private static Path gameDirOverride(String[] args) {
        for (var i = 0; i < args.length - 1; i++) {
            if (args[i].equals("--game-dir")) {
                return path(args[i + 1]);
            }
        }
        var env = System.getenv("PZ_GAME_DIR");
        return env == null || env.isBlank() ? null : path(env);
    }

    private static Path path(String value) {
        try {
            return Path.of(value);
        } catch (InvalidPathException _) {
            System.err.println("Invalid game directory: " + value);
            System.exit(2);
            return null;
        }
    }
}
