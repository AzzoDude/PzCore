import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis
import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    id("com.diffplug.spotless") version "8.12.0" apply false
    id("de.thetaphi.forbiddenapis") version "3.11" apply false
}

subprojects {
    plugins.withId("java") {
        pluginManager.apply("de.thetaphi.forbiddenapis")

        tasks.withType<JavaCompile>().configureEach {
            options.release = 25
            options.encoding = "UTF-8"
            options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
        }

        tasks.withType<AbstractArchiveTask>().configureEach {
            isPreserveFileTimestamps = false
            isReproducibleFileOrder = true
        }

        tasks.withType<CheckForbiddenApis>().configureEach {
            bundledSignatures = setOf("jdk-internal-25")
        }

        tasks.named("forbiddenApisTest") {
            enabled = false
        }
    }
}
