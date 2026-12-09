import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis

plugins {
    id("com.diffplug.spotless") version "8.12.0" apply false
    id("de.thetaphi.forbiddenapis") version "3.11" apply false
}

subprojects {
    plugins.withId("java") {
        pluginManager.apply("de.thetaphi.forbiddenapis")

        tasks.withType<CheckForbiddenApis>().configureEach {
            bundledSignatures = setOf("jdk-internal-25")
        }

        tasks.named("forbiddenApisTest") {
            enabled = false
        }
    }
}
