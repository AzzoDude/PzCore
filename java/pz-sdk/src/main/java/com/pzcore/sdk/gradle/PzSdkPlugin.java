package com.pzcore.sdk.gradle;

import java.io.File;
import java.util.List;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Generates {@code zombie.jar} API stubs from the local Project Zomboid install and puts
 * them on the compile classpath, so game classes are available to the IDE right after a
 * Gradle sync/build. Apply together with {@code java}; run {@code generateZombieStubs} (or
 * any compile) to harvest.
 */
public class PzSdkPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        var extension = project.getExtensions().create("pzSdk", PzSdkExtension.class);
        extension
                .getGameDir()
                .convention(project.getProviders()
                        .gradleProperty("pzcore.gameDir")
                        .orElse(project.getProviders().environmentVariable("PZ_GAME_DIR")));
        extension
                .getOutputJar()
                .convention(project.getLayout().getBuildDirectory().file("generated/pzcore-stubs/zombie.jar"));

        var pzGame = project.getExtensions().create("pzGame", PzGameExtension.class);
        pzGame.getGameDir().convention(extension.getGameDir());
        pzGame.getAgentJar().convention(project.getProviders().provider(() -> {
            var value = project.getProviders().gradleProperty("pzAgentJar").getOrNull();
            return value != null && !value.isBlank()
                    ? project.file(value)
                    : new File(System.getProperty("user.home"), "Zomboid/PzCore/pz-agent.jar");
        }));
        pzGame.getHotReload()
                .convention(project.getProviders()
                        .gradleProperty("pzHotReload")
                        .map(value -> !value.isBlank())
                        .orElse(true));
        pzGame.getHotReloadDir().convention(project.getProviders().provider(() -> {
            var value = project.getProviders().gradleProperty("pzHotReload").getOrNull();
            return value != null && !value.isBlank()
                    ? project.file(value)
                    : project.getLayout()
                            .getBuildDirectory()
                            .dir("classes/java/main")
                            .get()
                            .getAsFile();
        }));
        pzGame.getWorkshopIds()
                .convention(project.getProviders()
                        .gradleProperty("pzWorkshopIds")
                        .map(value -> value.split(",").length == 0
                                ? List.<String>of()
                                : java.util.Arrays.stream(value.split(","))
                                        .map(String::trim)
                                        .filter(s -> !s.isEmpty())
                                        .toList())
                        .orElse(List.of()));
        pzGame.getWidth()
                .convention(project.getProviders().gradleProperty("pzWidth").orElse("1280"));
        pzGame.getHeight()
                .convention(project.getProviders().gradleProperty("pzHeight").orElse("720"));
        pzGame.getCacheDir()
                .convention(project.getProviders()
                        .provider(() -> project.getLayout()
                                .getProjectDirectory()
                                .dir("Zomboid")
                                .getAsFile()));

        var generate = project.getTasks().register("generateZombieStubs", GenerateZombieStubsTask.class, task -> {
            task.setGroup("pzcore");
            task.setDescription("Harvests zombie.jar API stubs from the local Project Zomboid install");
            task.getGameDir().set(extension.getGameDir());
            task.getOutputJar().set(extension.getOutputJar());
            task.getOutputs().upToDateWhen(t -> false);
        });

        var prepareRunDir = project.getTasks().register("prepareRunDir", task -> {
            task.setGroup("pzcore");
            task.setDescription("Creates the isolated dev cache under pzGame.cacheDir (options, mods, default.txt).");
            dependOnJarIfPresent(project, task);
            task.notCompatibleWithConfigurationCache("Reads the game install and project files at execution time.");
            task.doLast(t -> RunSupport.prepare(project, pzGame));
        });

        project.getTasks().register("runGame", JavaExec.class, task -> {
            task.setGroup("pzcore");
            task.setDescription("Runs Project Zomboid windowed with the PzCore agent (pzGame DSL).");
            task.dependsOn(prepareRunDir);
            dependOnJarIfPresent(project, task);
            // Input (not dependsOn): Gradle infers the producing task when the agent jar is
            // a task output (e.g. :pz-agent:jar) and tolerates a plain installed file.
            task.getInputs().file(pzGame.getAgentJar());
            task.notCompatibleWithConfigurationCache(
                    "Starts the game as a long-lived external process with a compile-on-save watcher thread.");
            task.doFirst(t -> {
                var exec = (JavaExec) t;
                RunSupport.configureExec(exec, project, pzGame);
                var stubJar = extension.getOutputJar().get().getAsFile().toPath();
                var watcher = RunSupport.startWatcher(project, pzGame, stubJar);
                if (watcher != null) {
                    exec.getExtensions().getExtraProperties().set("pzWatcher", watcher);
                }
            });
            task.doLast(t -> {
                var extra = t.getExtensions().getExtraProperties();
                if (extra.has("pzWatcher")) {
                    try {
                        ((AutoCloseable) extra.get("pzWatcher")).close();
                    } catch (Exception _) {
                        // Watcher thread is a daemon; nothing to clean up on failure.
                    }
                }
            });
        });

        project.getPlugins().withId("java", plugin -> {
            var stubs =
                    project.files(generate.map(task -> task.getOutputJar().get().getAsFile()));
            project.getDependencies().add("compileOnly", stubs);
            project.getDependencies().add("testCompileOnly", stubs);
            project.getTasks().named("compileJava", JavaCompile.class).configure(task -> task.dependsOn(generate));
            project.getTasks().named("compileTestJava", JavaCompile.class).configure(task -> task.dependsOn(generate));
        });
    }

    /**
     * Makes {@code task} depend on this project's {@code jar} task when one exists, so dev
     * runs always execute freshly compiled classes (and the built jar prepare copies into
     * the cache). Projects without a {@code jar} task (e.g. a root project aggregating
     * subprojects) simply skip this.
     */
    private static void dependOnJarIfPresent(Project project, Task task) {
        try {
            task.dependsOn(project.getTasks().named("jar"));
        } catch (UnknownTaskException _) {
            // No jar task in this project; nothing to depend on.
        }
    }
}
