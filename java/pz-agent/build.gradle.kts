import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApisExtension

plugins {
    java
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
    alias(libs.plugins.jmh)
}

group = "com.chaoswarehq"
version = "0.1.0"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
    withSourcesJar()
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    "errorprone"(libs.errorprone.core)

    "jmh"(libs.jmh.core)
    "jmhAnnotationProcessor"(libs.jmh.generator.annprocess)
}

jmh {
    includeTests.set(true)
}

extensions.configure<CheckForbiddenApisExtension> {
    signaturesFiles = files("forbiddenapis/agent-signatures.txt")
}

val agentJar = tasks.jar.flatMap { it.archiveFile }
val runtimeDependencies = configurations.runtimeClasspath.map { it.files }

tasks.register("checkNoRuntimeDependencies") {
    group = "verification"
    description = "Fails if the agent gains runtime dependencies."
    val dependencies = runtimeDependencies
    doLast {
        val files = dependencies.get()
        check(files.isEmpty()) {
            "The agent must remain dependency-free, but found: ${files.joinToString()}"
        }
    }
}

tasks.check {
    dependsOn("checkNoRuntimeDependencies")
}

tasks.jar {
    archiveFileName = "pz-agent.jar"
    duplicatesStrategy = DuplicatesStrategy.FAIL
    manifest {
        attributes(
            "Premain-Class" to "com.pzcore.agent.PzCoreAgent",
            "Agent-Class" to "com.pzcore.agent.PzCoreAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true",
            "Automatic-Module-Name" to "com.pzcore.agent",
            "Implementation-Title" to "PzCore SDK",
            "PzCore-Flavor" to "sdk",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "PzCore",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    dependsOn(tasks.jar)
    systemProperty("agent.jar", agentJar.get().asFile.absolutePath)
}

// Workshop (end-user) flavor: same pz-agent.jar name and entry points, but the real
// hotswap implementation is replaced by the no-op stub in src/workshop/java, so no
// file watching or dynamic class loading ships to end users.
val compileWorkshopStub =
    tasks.register<JavaCompile>("compileWorkshopStub") {
        source = fileTree("src/workshop/java") { include("**/*.java") }
        classpath = files(sourceSets.main.get().output)
        destinationDirectory.set(layout.buildDirectory.dir("classes/workshopStub"))
    }

tasks.register<Jar>("workshopJar") {
    group = "pzcore"
    description = "End-user (Workshop) agent jar: pz-agent.jar without hot reload."
    archiveFileName = "pz-agent.jar"
    destinationDirectory.set(layout.buildDirectory.dir("libs/workshop"))
    duplicatesStrategy = DuplicatesStrategy.FAIL
    dependsOn(compileWorkshopStub)
    from(sourceSets.main.get().output) { exclude("com/pzcore/agent/hotswap/**") }
    from(compileWorkshopStub.map { it.destinationDirectory }) { include("com/pzcore/agent/hotswap/**") }
    manifest {
        attributes(
            "Premain-Class" to "com.pzcore.agent.PzCoreAgent",
            "Agent-Class" to "com.pzcore.agent.PzCoreAgent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true",
            "Automatic-Module-Name" to "com.pzcore.agent",
            "Implementation-Title" to "PzCore",
            "PzCore-Flavor" to "workshop",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "PzCore",
        )
    }
}
