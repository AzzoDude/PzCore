package com.pzcore.stub.gradle;

import com.pzcore.stub.api.ApiClosure;
import com.pzcore.stub.api.GameJar;
import com.pzcore.stub.api.StubWriter;
import com.pzcore.stub.game.PzGameLocator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Harvests {@code zombie.jar} API stubs from the local Project Zomboid install. Always runs
 * (the game jar can change without its path changing); the stub writer's SHA-256 check keeps
 * the jar untouched when it is already current.
 */
@DisableCachingByDefault(
        because = "Harvests from an external game install; the action itself skips work when the stub jar is current")
public abstract class GenerateZombieStubsTask extends DefaultTask {
    /** Game install directory, or empty to auto-detect (Steam/GOG). */
    @Input
    @Optional
    public abstract Property<String> getGameDir();

    /** Jar that receives the harvested API stubs. */
    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @TaskAction
    public void generate() throws IOException {
        var output = getOutputJar().get().getAsFile().toPath();
        var installs = PzGameLocator.windows(gameDir()).findAll();
        if (installs.isEmpty()) {
            throw new GradleException(
                    "Project Zomboid install not found. Set pzStub.gameDir, the pzcore.gameDir project"
                            + " property, or the PZ_GAME_DIR environment variable.");
        }
        if (installs.size() > 1) {
            throw new GradleException(
                    "Multiple Project Zomboid installs found: " + installs + ". Set pzStub.gameDir to choose one.");
        }

        var gameJar = installs.getFirst().resolve("projectzomboid.jar");
        try (var jar = GameJar.open(gameJar)) {
            var writer = new StubWriter(jar);
            if (writer.isCurrent(output)) {
                getLogger().lifecycle("pz-stub: up to date {}", output);
                return;
            }
            var closure = new ApiClosure(jar).classes();
            var parent = output.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            var summary = writer.write(closure, output);
            getLogger().lifecycle("pz-stub: {} ({} classes, {} bytes)", output, summary.classes(), summary.jarBytes());
        }
    }

    private Path gameDir() {
        var value = getGameDir().getOrElse(null);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Path.of(value);
        } catch (InvalidPathException e) {
            throw new GradleException("Invalid pzStub.gameDir: " + value, e);
        }
    }
}
