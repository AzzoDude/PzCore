import de.thetaphi.forbiddenapis.gradle.CheckForbiddenApisExtension
import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    java
    id("com.diffplug.spotless")
}

group = "com.pzcore"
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

val jmh = sourceSets.create("jmh")

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    "jmhImplementation"(sourceSets.main.get().output)
    "jmhImplementation"(sourceSets.test.get().output)
    "jmhImplementation"("org.openjdk.jmh:jmh-core:1.37")
    "jmhAnnotationProcessor"("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

tasks.register<JavaExec>("jmh") {
    group = "verification"
    description = "Runs the JMH microbenchmarks."

    dependsOn("jmhClasses")
    classpath = jmh.runtimeClasspath
    mainClass = "org.openjdk.jmh.Main"
}

spotless {
    java {
        target("src/main/java/**/*.java", "src/test/java/**/*.java", "src/jmh/java/**/*.java")
        palantirJavaFormat("2.103.0")
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        ktlint("1.8.0")
        trimTrailingWhitespace()
        endWithNewline()
    }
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

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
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
            "Implementation-Title" to "PzCore Agent",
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
