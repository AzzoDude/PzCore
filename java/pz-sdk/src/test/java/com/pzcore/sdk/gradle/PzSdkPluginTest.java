package com.pzcore.sdk.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.sdk.TestJar;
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

class PzSdkPluginTest {
    @TempDir
    Path temp;

    @Test
    void registersExtensionTaskAndDependencies() {
        var project = newProject();

        var extension = (PzSdkExtension) project.getExtensions().getByName("pzSdk");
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
    void registersPzCoreExtensionWithDefaultsAndPzGameAlias() {
        var project = newProject();

        var pzCore = (PzCoreExtension) project.getExtensions().getByName("pzCore");

        assertEquals("1280", pzCore.getWidth().get());
        assertEquals("720", pzCore.getHeight().get());
        assertTrue(pzCore.getHotReload().get());
        assertTrue(pzCore.getCacheDir().get().toPath().endsWith(Path.of("Zomboid")));
        assertEquals(
                pzCore.getCacheDir().get().toPath().resolve(Path.of("PzCore", "pz-agent.jar")),
                pzCore.getAgentJar().get().toPath());
        assertTrue(pzCore.getWorkshopIds().get().isEmpty());
        assertTrue(pzCore.getWorkshopMods().get().isEmpty());
        assertTrue(pzCore.getMods().get().isEmpty());
        org.junit.jupiter.api.Assertions.assertSame(
                pzCore, project.getExtensions().getByName("pzGame"), "pzGame must alias the pzCore instance");
    }

    @Test
    void agentJarFollowsCacheDir() {
        var project = newProject();
        var pzCore = (PzCoreExtension) project.getExtensions().getByName("pzCore");
        var cacheDir = temp.resolve("custom-cache");
        pzCore.getCacheDir().set(cacheDir.toFile());

        assertEquals(
                cacheDir.resolve(Path.of("PzCore", "pz-agent.jar")),
                pzCore.getAgentJar().get().toPath());
    }

    @Test
    void workshopModHelperAddsNamedEntryAndMergesWithPlainIds() {
        var project = newProject();
        var pzCore = (PzCoreExtension) project.getExtensions().getByName("pzCore");
        pzCore.workshopMod("Some Workshop Mod", "1234567890");
        pzCore.getWorkshopIds().add("2345678901");
        pzCore.getWorkshopIds().add("1234567890");

        var requests = RunSupport.mergeWorkshopRequests(pzCore);

        assertEquals(2, requests.size());
        assertEquals("1234567890", requests.get(0).id());
        assertEquals("Some Workshop Mod", requests.get(0).label());
        assertEquals("2345678901", requests.get(1).id());
    }

    @Test
    void nestedWorkshopBlockMergesWithFlatEntries() {
        var project = newProject();
        var pzCore = (PzCoreExtension) project.getExtensions().getByName("pzCore");
        pzCore.getWorkshop().mod("Nested Mod", "3456789012");
        pzCore.getWorkshop().id("4567890123");
        pzCore.workshopMod("Flat Mod", "5678901234");

        var requests = RunSupport.mergeWorkshopRequests(pzCore);

        assertEquals(3, requests.size());
        assertEquals("3456789012", requests.get(0).id());
        assertEquals("Nested Mod", requests.get(0).label());
        assertEquals("5678901234", requests.get(1).id());
        assertEquals("Flat Mod", requests.get(1).label());
        assertEquals("4567890123", requests.get(2).id());
    }

    @Test
    void disabledWorkshopEntriesAreSkipped() {
        var project = newProject();
        var pzCore = (PzCoreExtension) project.getExtensions().getByName("pzCore");
        var workshop = pzCore.getWorkshop();
        workshop.mod("Enabled Mod", "111111111");
        workshop.mod("Disabled Mod", "222222222", false);
        workshop.id("333333333");
        workshop.id("444444444", false);
        // Flat entries cannot re-enable an ID that the nested block disabled.
        pzCore.getWorkshopIds().add("222222222");
        pzCore.getWorkshopIds().add("555555555");

        var requests = RunSupport.mergeWorkshopRequests(pzCore);

        assertEquals(
                java.util.List.of("111111111", "333333333", "555555555"),
                requests.stream().map(RunSupport.WorkshopRequest::id).toList());
        assertTrue(workshop.getDisabledIds().get().contains("222222222"));
        assertTrue(workshop.getDisabledIds().get().contains("444444444"));
    }

    @Test
    void mergeVmArgsLetsUserReplaceHeapButKeepsRequiredArgs() {
        var merged = RunSupport.mergeVmArgs(
                java.util.List.of("-Xmx3072m", "-Dzomboid.steam=1", "-javaagent:old.jar"),
                java.util.List.of("-Xmx4096m", "-Dzomboid.steam=0", "-Dmy.custom=1"));

        assertEquals(1, merged.stream().filter(arg -> arg.startsWith("-Xmx")).count());
        assertTrue(merged.contains("-Xmx4096m"));
        assertTrue(merged.contains("-Dzomboid.steam=1"));
        assertFalse(merged.contains("-Dzomboid.steam=0"));
        assertTrue(merged.contains("-Dmy.custom=1"));
        assertTrue(merged.contains("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED"));
        assertTrue(merged.stream().noneMatch(arg -> arg.startsWith("-javaagent:")));
    }

    @Test
    void formatsReadableModListEntries() {
        var entries = java.util.List.of(
                new RunSupport.ModEntry("PzCore SDK", "PzCore", "local", "C:/mods/PzCore", null),
                new RunSupport.ModEntry(
                        "Some Workshop Mod", "SomeModId", "workshop 1234567890", "C:/content/123", "1234567890"));

        var text = RunSupport.formatEntries(entries);

        assertTrue(text.contains("PzCore SDK (PzCore) [local] C:/mods/PzCore"));
        assertTrue(text.contains("Some Workshop Mod (SomeModId) [workshop 1234567890] C:/content/123"));
    }

    @Test
    void parsesModInfoName() throws IOException {
        var info = temp.resolve("mod.info");
        Files.writeString(info, "name=Readable Name\nid=SomeModId\n");

        assertEquals("Readable Name", RunSupport.parseName(info).orElse(""));
    }

    @Test
    void registersRunTasks() {
        var project = newProject();

        assertNotNull(project.getTasks().getByName("prepareRunDir"));
        assertTrue(project.getTasks().getByName("runGame") instanceof org.gradle.api.tasks.JavaExec);
    }

    @Test
    void gameConfigDefaultsWhenLauncherMissing() throws IOException {
        var config = GameConfig.read(temp.resolve("missing.json"));

        assertEquals("zombie.gameStates.MainScreenState", config.mainClass());
        assertFalse(config.classpath().isEmpty());
        assertTrue(config.vmArgs().stream().anyMatch(arg -> arg.startsWith("-Xmx")));
    }

    @Test
    void harvestsStubJarFromGameDir() throws IOException {
        var project = newProject();
        var gameDir = Files.createDirectories(temp.resolve("game"));
        TestJar.write(
                gameDir.resolve("projectzomboid.jar"),
                "zombie/gameStates/MainScreenState.class",
                "zombie/fixture/GameClass.class",
                "com/pzcore/sdk/fixture/ApiRoot.class",
                "com/pzcore/sdk/fixture/ApiMiddle.class",
                "com/pzcore/sdk/fixture/ApiExternal.class",
                "com/pzcore/sdk/fixture/ApiException.class");

        var extension = (PzSdkExtension) project.getExtensions().getByName("pzSdk");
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
        var extension = (PzSdkExtension) project.getExtensions().getByName("pzSdk");
        extension.getGameDir().set(temp.resolve("missing").toString());

        var failure = assertThrows(GradleException.class, () -> execute(project));
        assertTrue(failure.getMessage().contains("PZ_GAME_DIR"), failure.getMessage());
    }

    private Project newProject() {
        var project = ProjectBuilder.builder().withProjectDir(temp.toFile()).build();
        project.getPlugins().apply("java");
        project.getPlugins().apply(PzSdkPlugin.class);
        return project;
    }

    private static void execute(Project project) {
        var task = project.getTasks().getByName("generateZombieStubs");
        task.getActions().forEach(action -> action.execute(task));
    }
}
