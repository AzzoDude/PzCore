import com.diffplug.gradle.spotless.SpotlessExtension
import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.forbiddenapis) apply false
    alias(libs.plugins.errorprone) apply false
    id("com.chaoswarehq.pzcore-sdk") version "0.5.1"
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

val pzModsDir = providers.gradleProperty("pzModsDir").map { file(it) }
// Dev cache lives in the project-local Zomboid folder (kept across cleans);
// dev runs never read or write the real ~/Zomboid save folder.
val pzRunDir = layout.projectDirectory.dir("../Zomboid")
val pzModSource = rootDir.parentFile.resolve("mod")

// All run/prepare/watcher logic lives in the pzcore-sdk plugin (prepareRunDir and
// runGame tasks); this project only declares its pzGame overrides: the freshly
// built SDK agent jar, the repo-root Zomboid/ cache, and this repo's mod.
evaluationDependsOn(":pz-agent")
pzGame {
    agentJar.convention(project(":pz-agent").tasks.named<Jar>("jar").map { it.archiveFile.get().asFile })
    cacheDir.set(pzRunDir.asFile)
    mods.set(listOf(pzModSource))
}

tasks.register<Copy>("deployMod") {
    group = "pzcore"
    description = "Copies the PzCore mod package to the game mod store."
    from(pzModSource.resolve("PzCore").takeIf { it.isDirectory } ?: pzModSource)
    into(
        pzModsDir
            .getOrElse(File(System.getProperty("user.home"), "Zomboid/mods"))
            .resolve("PzCore"),
    )
}

// PzCore SDK distribution (GitHub only): SDK agent jar + SDK mod + setup script.
// The workshop package below is the separate end-user "PzCore" distribution.
tasks.register<Zip>("sdkPackage") {
    group = "pzcore"
    description = "Bundles the PzCore SDK distribution (SDK agent, mod, setup) for GitHub releases."
    dependsOn(":pz-agent:jar")
    archiveFileName = "pzcore-sdk.zip"
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(rootDir.parentFile.resolve("tools/setup.ps1")) { into("tools") }
    from(project(":pz-agent").tasks.named<Jar>("jar").flatMap { it.archiveFile }) {
        into("tools")
        rename { "pz-agent-sdk.jar" }
    }
    from(rootDir.parentFile.resolve("mod")) {
        into("mod")
        filesMatching("**/mod.info") {
            filter { line -> if (line.trim().startsWith("name=")) "name=PzCore SDK" else line }
        }
    }
    from(layout.projectDirectory.file("PzCore-SDK-README.txt")) { rename { "README.txt" } }
}

tasks.register<Zip>("workshopPackage") {
    group = "pzcore"
    description = "Bundles the end-user PzCore Workshop package (stripped agent, mod, setup)."
    dependsOn(":pz-agent:workshopJar")
    archiveFileName = "pzcore-workshop.zip"
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(rootDir.parentFile.resolve("tools/setup.ps1")) { into("tools") }
    from(project(":pz-agent").tasks.named<Jar>("workshopJar").flatMap { it.archiveFile }) {
        into("tools")
        rename { "pz-agent.jar" }
    }
    from(rootDir.parentFile.resolve("mod")) { into("mod") }
}
