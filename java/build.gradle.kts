import com.diffplug.gradle.spotless.SpotlessExtension
import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.forbiddenapis) apply false
    alias(libs.plugins.errorprone) apply false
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

        tasks.withType<Test>().configureEach {
            testLogging {
                events("passed", "skipped", "failed")
                exceptionFormat = TestExceptionFormat.FULL
            }
        }

        tasks.withType<CheckForbiddenApis>().configureEach {
            bundledSignatures = setOf("jdk-internal-25")
        }

        tasks.named("forbiddenApisTest") {
            enabled = false
        }
    }

    plugins.withId("net.ltgt.errorprone") {
        tasks.withType<JavaCompile>().configureEach {
            if (name == "compileJmhJava") {
                // JMH generated benchmark harness code uses Thread.yield() intentionally.
                options.errorprone.disable("ThreadPriorityCheck")
            }
        }
    }

    plugins.withId("com.diffplug.spotless") {
        extensions.configure<SpotlessExtension> {
            java {
                target("src/main/java/**/*.java", "src/test/java/**/*.java", "src/jmh/java/**/*.java")
                palantirJavaFormat(libs.versions.palantir.get())
                removeUnusedImports()
                trimTrailingWhitespace()
                endWithNewline()
            }
            kotlinGradle {
                ktlint(libs.versions.ktlint.get())
                trimTrailingWhitespace()
                endWithNewline()
            }
        }
    }
}
