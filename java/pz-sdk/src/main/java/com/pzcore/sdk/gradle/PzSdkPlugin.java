package com.pzcore.sdk.gradle;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.UnknownTaskException;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.gradle.jvm.toolchain.JvmVendorSpec;

/**
 * Generates {@code zombie.jar} API stubs from the local Project Zomboid install and puts
 * them on the compile classpath, so game classes are available to the IDE right after a
 * Gradle sync/build. Apply together with {@code java}; run {@code generateZombieStubs} (or
 * any compile) to harvest. Also registers the {@code prepareRunDir} and {@code runGame}
 * tasks driven by the {@code pzCore} extension (aliased as {@code pzGame}).
 */
public class PzSdkPlugin implements Plugin<Project> {
    // runGame keeps its watcher here rather than in task extra properties: accessing
    // Task.getExtensions() during execution is deprecated and an error on Gradle 10.
    private static final Map<Task, RunSupport.Watcher> WATCHERS = new ConcurrentHashMap<>();

    @Override
    public void apply(Project project) {
        var extension = project.getExtensions().create("pzSdk", PzSdkExtension.class);
        extension
                .getGameDir()
                .convention(project.getProviders()
                        .gradleProperty("pzcore.gameDir")
                        .orElse(project.getProviders().gradleProperty("pzGameDir"))
                        .orElse(project.getProviders().environmentVariable("PZ_GAME_DIR")));
        extension
                .getOutputJar()
                .convention(project.getLayout().getBuildDirectory().file("generated/pzcore-stubs/zombie.jar"));

        var pzCore = project.getExtensions().create("pzCore", PzCoreExtension.class);
        project.getExtensions().add("pzGame", pzCore);
        var workshop = pzCore.getExtensions().create("workshop", PzWorkshopExtension.class);
        pzCore.setWorkshop(workshop);
        var modsSpec = new PzModsExtension(project);
        pzCore.setModsSpec(modsSpec);
        pzCore.getGameDir().convention(extension.getGameDir());
        pzCore.getAgentJar()
                .convention(project.getProviders()
                        .gradleProperty("pzAgentJar")
                        .map(value -> project.file(value))
                        .orElse(pzCore.getCacheDir().map(dir -> new File(dir, "PzCore/pz-agent.jar"))));
        var hotReload = project.getProviders().gradleProperty("pzHotReload");
        pzCore.getHotReload()
                .convention(hotReload.map(value -> !isHotReloadDisabled(value)).orElse(true));
        pzCore.getHotReloadDir().convention(project.getProviders().provider(() -> {
            var value = hotReload.getOrNull();
            return isHotReloadDir(value)
                    ? project.file(value)
                    : project.getLayout()
                            .getBuildDirectory()
                            .dir("classes/java/main")
                            .get()
                            .getAsFile();
        }));
        pzCore.getWorkshopIds()
                .convention(project.getProviders()
                        .gradleProperty("pzWorkshopIds")
                        .map(value -> Arrays.stream(value.split(","))
                                .map(String::trim)
                                .filter(s -> !s.isEmpty())
                                .toList())
                        .orElse(List.of()));
        pzCore.getWidth()
                .convention(project.getProviders().gradleProperty("pzWidth").orElse("1280"));
        pzCore.getHeight()
                .convention(project.getProviders().gradleProperty("pzHeight").orElse("720"));
        pzCore.getCacheDir()
                .convention(project.getProviders()
                        .provider(() -> project.getLayout()
                                .getProjectDirectory()
                                .dir("Zomboid")
                                .getAsFile()));
        pzCore.getJavaHome().convention(project.getProviders().gradleProperty("pzJavaHome"));

        var generate = project.getTasks().register("generateZombieStubs", GenerateZombieStubsTask.class, task -> {
            task.setGroup("pzcore");
            task.setDescription("Harvests zombie.jar API stubs from the local Project Zomboid install");
            task.getGameDir().set(extension.getGameDir());
            task.getOutputJar().set(extension.getOutputJar());
            task.getOutputs().upToDateWhen(t -> false);
        });

        var prepareRunDir = project.getTasks().register("prepareRunDir", task -> {
            task.setGroup("pzcore");
            task.setDescription("Creates the isolated dev cache under pzCore.cacheDir (options, mods, default.txt).");
            dependOnJarIfPresent(project, task);
            task.notCompatibleWithConfigurationCache("Reads the game install and project files at execution time.");
            task.doLast(t -> RunSupport.prepare(project, pzCore));
        });

        var runGame = project.getTasks().register("runGame", JavaExec.class, task -> {
            task.setGroup("pzcore");
            task.setDescription("Runs Project Zomboid windowed with the PzCore agent (pzCore DSL).");
            // pzCore.javaHome picks the game JVM. The launcher property is final by execution
            // time, so this must happen in configuration: select a JetBrains Runtime 25
            // launcher (RunSupport validates/probes the configured home itself and falls
            // back to setting the executable when no launcher resolves).
            var configuredHome = pzCore.getJavaHome().getOrNull();
            if (configuredHome != null && !configuredHome.isBlank()) {
                var toolchains = project.getExtensions().getByType(JavaToolchainService.class);
                task.getJavaLauncher()
                        .set(toolchains.launcherFor(spec -> {
                            spec.getLanguageVersion().set(JavaLanguageVersion.of(25));
                            spec.getVendor().set(JvmVendorSpec.JETBRAINS);
                        }));
            }
            task.dependsOn(prepareRunDir);
            dependOnJarIfPresent(project, task);
            // Input (not dependsOn): Gradle infers the producing task when the agent jar is
            // a task output (e.g. :pz-agent:jar) and tolerates a plain installed file.
            task.getInputs().file(pzCore.getAgentJar());
            task.notCompatibleWithConfigurationCache(
                    "Starts the game as a long-lived external process with a compile-on-save watcher thread.");
            task.doFirst(t -> {
                var exec = (JavaExec) t;
                RunSupport.configureExec(exec, project, pzCore);
                var stubJar = extension.getOutputJar().get().getAsFile().toPath();
                var watcher = RunSupport.startWatcher(project, pzCore, stubJar);
                if (watcher != null) {
                    WATCHERS.put(t, watcher);
                }
            });
            task.doLast(t -> {
                var watcher = WATCHERS.remove(t);
                if (watcher != null) {
                    watcher.close();
                }
            });
        });

        // A failed runGame skips its doLast, so a finalizer stops the watcher thread too.
        var stopWatcher = project.getTasks().register("stopRunGameWatcher", task -> {
            task.setDescription("Stops the PzCore hot-reload watcher if runGame did not finish cleanly.");
            task.doLast(t -> {
                WATCHERS.values().forEach(RunSupport.Watcher::close);
                WATCHERS.clear();
            });
        });
        runGame.configure(task -> task.finalizedBy(stopWatcher));

        // A modProject/sibling jar must be built before prepareRunDir installs it. Wait for
        // the java plugin so the dependency also works when the sibling is configured later.
        modsSpec.setJarDependency(modProject -> modProject.getPlugins().withId("java", plugin -> {
            var jar = modProject.getTasks().named("jar");
            prepareRunDir.configure(task -> task.dependsOn(jar));
            runGame.configure(task -> task.dependsOn(jar));
        }));

        project.getPlugins().withId("java", plugin -> {
            var stubs =
                    project.files(generate.map(task -> task.getOutputJar().get().getAsFile()));
            project.getDependencies().add("compileOnly", stubs);
            project.getDependencies().add("testCompileOnly", stubs);
            project.getTasks().named("compileJava", JavaCompile.class).configure(task -> task.dependsOn(generate));
            project.getTasks().named("compileTestJava", JavaCompile.class).configure(task -> task.dependsOn(generate));
        });
    }

    /** {@code -PpzHotReload} is a kill switch when empty or {@code false}. */
    private static boolean isHotReloadDisabled(String value) {
        return value == null || value.isBlank() || value.equalsIgnoreCase("false");
    }

    /** Any other non-blank {@code -PpzHotReload} value is a classes directory to watch. */
    private static boolean isHotReloadDir(String value) {
        return value != null && !value.isBlank() && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false");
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
