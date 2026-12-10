package com.pzcore.stub;

import com.pzcore.stub.api.ApiClosure;
import com.pzcore.stub.api.GameJar;
import com.pzcore.stub.api.Harvester;
import com.pzcore.stub.api.StubWriter;
import com.pzcore.stub.game.PzGameLocator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

public final class Main {
    private static final String USAGE = """
            Usage:
              pzstub stub --output <jar> [--game-dir <path>] [--full]
              pzstub harvest --output <dir> [--game-dir <path>] [--full]
              pzstub find [--game-dir <path>]""";

    void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        try {
            return execute(args);
        } catch (IOException e) {
            System.err.println("Failed: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            return 2;
        }
    }

    private static int execute(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("find")) {
            return find(args);
        }
        if (args.length > 0 && args[0].equals("harvest")) {
            return harvest(args);
        }
        return stub(args);
    }

    private static int stub(String[] args) throws IOException {
        var output = option(args, "--output").map(Main::path).orElse(null);
        if (output == null) {
            System.err.println(USAGE);
            return 2;
        }

        var install = install(args);
        if (install.path() == null) {
            return install.error();
        }

        var gameJar = install.path().resolve("projectzomboid.jar");
        var full = hasFlag(args, "--full");
        var scope = full ? StubWriter.SCOPE_FULL : StubWriter.SCOPE;
        try (var jar = GameJar.open(gameJar)) {
            var writer = new StubWriter(jar);
            if (writer.isCurrent(output, scope)) {
                System.out.println("up to date: " + output.toAbsolutePath());
                return 0;
            }
            Set<String> classes = full ? jar.entries().keySet() : new ApiClosure(jar).classes();
            var parent = output.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            var summary = writer.write(classes, scope, output);

            System.out.printf(
                    """
                    stub: %s
                    classes: %d
                    size: %d bytes
                    class major: %d
                    game sha256: %s
                    """,
                    output.toAbsolutePath(),
                    summary.classes(),
                    summary.jarBytes(),
                    summary.classMajor(),
                    summary.sha256());
            return 0;
        }
    }

    private static int harvest(String[] args) throws IOException {
        var output = option(args, "--output").map(Main::path).orElse(null);
        if (output == null) {
            System.err.println(USAGE);
            return 2;
        }

        var install = install(args);
        if (install.path() == null) {
            return install.error();
        }

        var gameJar = install.path().resolve("projectzomboid.jar");
        var full = hasFlag(args, "--full");
        try (var jar = GameJar.open(gameJar)) {
            Set<String> classes = full ? jar.entries().keySet() : new ApiClosure(jar).classes();
            var count = Harvester.harvest(jar, classes, output);
            System.out.printf("harvest: %s%nclasses: %d%n", output.toAbsolutePath(), count);
            return 0;
        }
    }

    private static int find(String[] args) {
        var installs = PzGameLocator.windows(gameDir(args)).findAll();
        if (installs.isEmpty()) {
            return missing();
        }
        installs.forEach(System.out::println);
        return 0;
    }

    private record Install(Path path, int error) {}

    private static Install install(String[] args) {
        var installs = PzGameLocator.windows(gameDir(args)).findAll();
        if (installs.isEmpty()) {
            return new Install(null, missing());
        }
        if (installs.size() > 1) {
            System.err.println("Multiple Project Zomboid installs found:");
            installs.forEach(install -> System.err.println("  " + install));
            System.err.println("Pass --game-dir <path> to choose one.");
            return new Install(null, 2);
        }
        return new Install(installs.getFirst(), 0);
    }

    private static int missing() {
        System.err.println("Project Zomboid was not found.");
        System.err.println("Pass --game-dir <path> or set PZ_GAME_DIR.");
        return 1;
    }

    private static boolean hasFlag(String[] args, String flag) {
        for (var arg : args) {
            if (arg.equals(flag)) {
                return true;
            }
        }
        return false;
    }

    private static Path gameDir(String[] args) {
        var option = option(args, "--game-dir");
        if (option.isPresent()) {
            return path(option.get());
        }
        var env = System.getenv("PZ_GAME_DIR");
        return env == null || env.isBlank() ? null : path(env);
    }

    private static Optional<String> option(String[] args, String name) {
        for (var i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return Optional.of(args[i + 1]);
            }
        }
        return Optional.empty();
    }

    private static Path path(String value) {
        try {
            return Path.of(value);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid path: " + value, e);
        }
    }
}
