import com.diffplug.gradle.spotless.SpotlessExtension
import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApis
import groovy.json.JsonSlurper
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Jar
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

// Runs the game windowed, from the IDE, with the built agent and dev mods.
// The game gets its own cache folder under build/, so nothing in the game
// install or in %USERPROFILE%\Zomboid is modified.
val pzGameDir =
    providers
        .gradleProperty("pzGameDir")
        .orElse(providers.environmentVariable("PZ_GAME_DIR"))
        .map { file(it) }
        .orElse(
            providers.provider {
                file("C:/Program Files (x86)/Steam/steamapps/common/ProjectZomboid").takeIf { it.isDirectory }
            },
        )

val pzModsDir = providers.gradleProperty("pzModsDir").map { file(it) }
val pzHotReloadDir = providers.gradleProperty("pzHotReload").map { file(it) }
// Dev cache lives in the project-local Zomboid folder (kept across cleans);
// dev runs never read or write the real ~/Zomboid save folder.
val pzRunDir = layout.projectDirectory.dir("../Zomboid")
val pzModSource = rootDir.parentFile.resolve("mod")

tasks.register("prepareRunDir") {
    group = "pzcore"
    description = "Creates the isolated game cache: windowed options and the PzCore mod enabled."
    notCompatibleWithConfigurationCache("Reads project files and the Steam install at execution time.")
    val runDir = pzRunDir.asFile
    val modSource = pzModSource
    doLast {
        val dir = runDir
        dir.mkdirs()
        // Fresh isolated options; the real ~/Zomboid folder is never read or written.
        val options = mutableListOf("version=8")
        fun set(key: String, value: String) {
            val index = options.indexOfFirst { it.substringBefore('=').trim() == key }
            if (index >= 0) options[index] = "$key=$value" else options.add("$key=$value")
        }
        set("fullScreen", "false")
        set("borderless", "false")
        set("width", "1280")
        set("height", "720")
        dir.resolve("options.ini").writeText(options.joinToString("\n") + "\n")

        val modsDir = dir.resolve("mods")
        modsDir.mkdirs()
        val enabled = mutableListOf<String>()

        // Install the repository's mod into the project-local cache and enable it.
        val modInfo =
            modSource
                .walkTopDown()
                .firstOrNull { it.isFile && it.name == "mod.info" }
        val modId =
            modInfo
                ?.readLines()
                ?.firstOrNull { it.trim().startsWith("id=") }
                ?.substringAfter('=')
                ?.trim()
        if (modSource.isDirectory && !modId.isNullOrBlank() && modInfo != null) {
            val parent = modInfo.parentFile
            val modRoot =
                if (parent.name == "common" || Regex("""\d+(\.\d+)+""").matches(parent.name)) {
                    parent.parentFile
                } else {
                    parent
                }
            val target = modsDir.resolve(modId)
            target.deleteRecursively()
            target.mkdirs()
            modRoot.listFiles()?.forEach { it.copyRecursively(target.resolve(it.name), overwrite = true) }
            // Dev/SDK flavor name in the dev cache (Workshop package keeps "PzCore").
            target
                .walkTopDown()
                .filter { it.isFile && it.name == "mod.info" }
                .forEach { info ->
                    info.writeText(
                        info.readLines().map { line -> if (line.trim().startsWith("name=")) "name=PzCore SDK" else line }
                            .joinToString("\n") + "\n",
                    )
                }
            enabled += modId
        }

        // Workshop mods listed via -PpzWorkshopIds=111,222: enabled here, loaded by
        // the agent directly from Steam workshop content (read-only, never copied).
        val workshopIds =
            providers.gradleProperty("pzWorkshopIds").getOrElse("").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val steamapps = pzGameDir.orNull?.parentFile?.parentFile
        for (workshopId in workshopIds) {
            val contentDir = steamapps?.resolve("workshop/content/108600/$workshopId")
            if (contentDir == null || !contentDir.isDirectory) {
                println("workshop mod $workshopId not found at $contentDir (subscribe in Steam first)")
                continue
            }
            val info = contentDir.walkTopDown().firstOrNull { it.isFile && it.name == "mod.info" }
            val workshopModId =
                info?.readLines()?.firstOrNull { it.trim().startsWith("id=") }?.substringAfter('=')?.trim()
            if (!workshopModId.isNullOrBlank() && workshopModId !in enabled) {
                enabled += workshopModId
            }
        }

        modsDir.resolve("default.txt").writeText(
            buildString {
                append("VERSION = 1,\n\nmods\n{\n")
                enabled.forEach { append("    mod = $it,\n") }
                append("}\n\nmaps\n{\n}\n")
            },
        )
        // Seed the release sentinel so the mods above survive first launch (the
        // game wipes default.txt when it is missing).
        modsDir
            .resolve("reset-mods-42_00.txt")
            .writeText("If this file does not exist, default.txt will be reset to empty (no mods active).")
    }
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

tasks.register<JavaExec>("runGame") {
    group = "pzcore"
    description = "Runs Project Zomboid windowed with the built agent and dev mods."
    dependsOn(":pz-agent:jar", "prepareRunDir")
    notCompatibleWithConfigurationCache("Reads the game launcher config at configuration time.")

    val install = pzGameDir.orNull
    val launcher = install?.resolve("ProjectZomboid64.json")
    if (install == null || launcher == null || !launcher.isFile) {
        onlyIf { error("Project Zomboid not found. Pass -PpzGameDir=<path> or set PZ_GAME_DIR.") }
    } else {
        val config = JsonSlurper().parse(launcher) as Map<*, *>
        val vmArgs = (config["vmArgs"] as? List<*>)?.map { it as String } ?: emptyList()
        val classpathEntries = (config["classpath"] as? List<*>)?.map { install.resolve(it as String) } ?: emptyList()
        val agentJar = project(":pz-agent").tasks.named<Jar>("jar").flatMap { it.archiveFile }

        workingDir = install
        setExecutable(install.resolve("jre64/bin/java.exe").absolutePath)
        classpath = files(classpathEntries)
        mainClass.set((config["mainClass"] as String).replace('/', '.'))
        val steamapps = install.parentFile.parentFile
        val workshopDirs =
            providers
                .gradleProperty("pzWorkshopIds")
                .getOrElse("")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { id -> steamapps.resolve("workshop/content/108600/$id").takeIf { it.isDirectory } }
        val modsValue =
            pzModsDir.orNull?.absolutePath
                ?: (listOf(pzRunDir.asFile.resolve("mods").absolutePath) + workshopDirs.map { it.absolutePath })
                    .joinToString(";")
        val devArgs =
            mutableListOf("-javaagent:${agentJar.get().asFile.absolutePath}").apply {
                add("-Dpzcore.mods=$modsValue")
                pzHotReloadDir.orNull?.let { add("-Dpzcore.hotReload=${it.absolutePath}") }
            }
        jvmArgs(vmArgs.filterNot { it.startsWith("-javaagent:") } + devArgs)
        args("-cachedir=${pzRunDir.asFile.absolutePath}")
    }
}
