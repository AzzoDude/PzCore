package com.pzcore.stub.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.tasks.compile.JavaCompile;

/**
 * Generates {@code zombie.jar} API stubs from the local Project Zomboid install and puts
 * them on the compile classpath, so game classes are available to the IDE right after a
 * Gradle sync/build. Apply together with {@code java}; run {@code generateZombieStubs} (or
 * any compile) to harvest.
 */
public class PzStubPlugin implements Plugin<Project> {
    @Override
    public void apply(Project project) {
        var extension = project.getExtensions().create("pzStub", PzStubExtension.class);
        extension
                .getGameDir()
                .convention(project.getProviders()
                        .gradleProperty("pzcore.gameDir")
                        .orElse(project.getProviders().environmentVariable("PZ_GAME_DIR")));
        extension
                .getOutputJar()
                .convention(project.getLayout().getBuildDirectory().file("generated/pzcore-stubs/zombie.jar"));

        var generate = project.getTasks().register("generateZombieStubs", GenerateZombieStubsTask.class, task -> {
            task.setGroup("pzcore");
            task.setDescription("Harvests zombie.jar API stubs from the local Project Zomboid install");
            task.getGameDir().set(extension.getGameDir());
            task.getOutputJar().set(extension.getOutputJar());
            task.getOutputs().upToDateWhen(t -> false);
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
}
