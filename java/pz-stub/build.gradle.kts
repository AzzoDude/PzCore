import org.gradle.api.tasks.bundling.AbstractArchiveTask

plugins {
    application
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
}

application {
    applicationName = "pzstub"
    mainClass = "com.pzcore.stub.Main"
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

spotless {
    java {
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
    archiveFileName = "pzstub.jar"
    manifest {
        attributes(
            "Main-Class" to "com.pzcore.stub.Main",
            "Implementation-Title" to "pzstub",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "PzCore",
            "Automatic-Module-Name" to "com.pzcore.stub",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("pzcore.realInstall", providers.gradleProperty("pzcore.realInstall").getOrElse("false"))
}
