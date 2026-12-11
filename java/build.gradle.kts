import com.diffplug.gradle.spotless.SpotlessExtension
import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.spotless) apply false
    alias(libs.plugins.forbiddenapis) apply false
    alias(libs.plugins.errorprone) apply false
    id("com.chaoswarehq.pzcore-sdk") version "0.7.2"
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
val pzModSource = rootDir.parentFile.resolve("mod")

// All run/prepare/watcher logic lives in the pzcore-sdk plugin (prepareRunDir and
// runGame tasks); this project only declares its pzCore overrides: the freshly
// built SDK agent jar and the repo-root Zomboid/ cache (kept across cleans; dev
// runs never read or write the real ~/Zomboid save folder).
evaluationDependsOn(":pz-agent")

// The built SDK agent is installed into the same project-local cache the dev run
// uses; this path is also the pzCore.agentJar convention.
val pzAgentHome = pzCore.cacheDir.map { it.resolve("PzCore") }
val pzAgentJar = pzAgentHome.map { it.resolve("pz-agent.jar") }
val installAgentJar = tasks.register<Copy>("installAgentJar") {
    group = "pzcore"
    description = "Copies the built SDK agent into the dev cache (Zomboid/PzCore/pz-agent.jar)."
    from(project(":pz-agent").tasks.named<Jar>("jar").flatMap { it.archiveFile })
    into(pzAgentHome)
    rename { "pz-agent.jar" }
}

pzCore {
    agentJar.convention(providers.gradleProperty("pzAgentJar").map { file(it) }.orElse(pzAgentJar))
    cacheDir.set(file("../Zomboid"))
    mods.set(listOf(file("../mod")))
}

tasks.named("prepareRunDir") {
    dependsOn(installAgentJar)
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

// Stages the portable SteamCMD bootstrap under tools\steamcmd\ (next to setup.ps1,
// outside build/ so gradle clean keeps it; the folder is gitignored - never committed).
// Downloaded once from Valve's official installer URL when missing; setup.ps1 installs
// it to ~/Zomboid/PzCore/steamcmd and runs it once so SteamCMD self-updates there.
tasks.register("stageSteamCmd") {
    group = "pzcore"
    description = "Downloads the official SteamCMD bootstrap into tools/steamcmd when missing."
    notCompatibleWithConfigurationCache("Downloads from the network and writes outside the build directory.")
    val steamCmdExe = rootDir.parentFile.resolve("tools/steamcmd/steamcmd.exe")
    doLast {
        if (steamCmdExe.isFile) {
            val hash =
                MessageDigest.getInstance("SHA-256")
                    .digest(steamCmdExe.readBytes())
                    .joinToString("") { "%02x".format(it) }
            logger.lifecycle("steamcmd bootstrap: {} ({} bytes, sha256 {})", steamCmdExe, steamCmdExe.length(), hash)
            return@doLast
        }
        val dir = steamCmdExe.parentFile
        dir.mkdirs()
        val url = "https://client-update.steamstatic.com/installer/steamcmd.zip"
        logger.lifecycle("Downloading SteamCMD bootstrap from {} to {} ...", url, dir)
        val canonicalDir = dir.canonicalFile
        URI.create(url).toURL().openStream().use { download ->
            ZipInputStream(download).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(dir, entry.name)
                    check(outFile.canonicalFile.toPath().startsWith(canonicalDir.toPath())) {
                        "Bad zip entry: ${entry.name}"
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile.mkdirs()
                        outFile.outputStream().use { zis.copyTo(it) }
                    }
                    entry = zis.nextEntry
                }
            }
        }
        check(steamCmdExe.isFile) { "steamcmd.exe missing after extracting $url" }
        logger.lifecycle("steamcmd bootstrap staged: {} ({} bytes)", steamCmdExe, steamCmdExe.length())
    }
}

// PzCore SDK distribution (GitHub only): SDK agent jar + SDK mod + setup script +
// portable SteamCMD bootstrap. The workshop package below is the separate
// end-user "PzCore" distribution (no SteamCMD).
tasks.register<Zip>("sdkPackage") {
    group = "pzcore"
    description = "Bundles the PzCore SDK distribution (SDK agent, mod, setup, SteamCMD) for GitHub releases."
    dependsOn(":pz-agent:jar", "stageSteamCmd")
    archiveFileName = "pzcore-sdk.zip"
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(rootDir.parentFile.resolve("tools/setup.ps1")) { into("tools") }
    from(rootDir.parentFile.resolve("tools/steamcmd")) { into("tools/steamcmd") }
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
