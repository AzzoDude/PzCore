package com.pzcore.stub.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.stub.TestJar;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Manifest;
import java.util.zip.ZipFile;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PzStubPluginTest {
    @TempDir
    Path temp;

    @Test
    void registersExtensionTaskAndDependencies() {
        var project = newProject();

        var extension = (PzStubExtension) project.getExtensions().getByName("pzStub");
        assertTrue(extension
                .getOutputJar()
                .get()
                .getAsFile()
                .toPath()
                .endsWith(Path.of("generated", "pzcore-stubs", "zombie.jar")));

        var task = project.getTasks().getByName("generateZombieStubs");
        assertTrue(task instanceof GenerateZombieStubsTask);
        assertEquals("pzcore", task.getGroup());

        var compileJava = project.getTasks().getByName("compileJava");
        assertTrue(compileJava.getDependsOn().stream()
                .anyMatch(dep -> dep.equals(task)
                        || (dep instanceof TaskProvider<?> provider
                                && provider.get().equals(task))));
        assertFalse(project.getConfigurations()
                .getByName("compileOnly")
                .getDependencies()
                .isEmpty());
    }

    @Test
    void harvestsStubJarFromGameDir() throws IOException {
        var project = newProject();
        var gameDir = Files.createDirectories(temp.resolve("game"));
        TestJar.write(
                gameDir.resolve("projectzomboid.jar"),
                "zombie/gameStates/MainScreenState.class",
                "zombie/fixture/GameClass.class",
                "com/pzcore/stub/fixture/ApiRoot.class",
                "com/pzcore/stub/fixture/ApiMiddle.class",
                "com/pzcore/stub/fixture/ApiExternal.class",
                "com/pzcore/stub/fixture/ApiException.class");

        var extension = (PzStubExtension) project.getExtensions().getByName("pzStub");
        extension.getGameDir().set(gameDir.toString());
        var output = temp.resolve("zombie.jar");
        extension.getOutputJar().set(output.toFile());

        execute(project);

        assertTrue(Files.isRegularFile(output));
        try (var zip = new ZipFile(output.toFile())) {
            assertNotNull(zip.getEntry("zombie/fixture/GameClass.class"));
            var manifest = new Manifest(zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")));
            assertEquals("1", manifest.getMainAttributes().getValue("PzCore-Stub-Format"));
        }
    }

    @Test
    void failsWithGuidanceWhenGameIsMissing() {
        var project = newProject();
        var extension = (PzStubExtension) project.getExtensions().getByName("pzStub");
        extension.getGameDir().set(temp.resolve("missing").toString());

        var failure = assertThrows(GradleException.class, () -> execute(project));
        assertTrue(failure.getMessage().contains("PZ_GAME_DIR"), failure.getMessage());
    }

    private Project newProject() {
        var project = ProjectBuilder.builder().withProjectDir(temp.toFile()).build();
        project.getPlugins().apply("java");
        project.getPlugins().apply(PzStubPlugin.class);
        return project;
    }

    private static void execute(Project project) {
        var task = project.getTasks().getByName("generateZombieStubs");
        task.getActions().forEach(action -> action.execute(task));
    }
}
