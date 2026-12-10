plugins {
    application
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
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
    "errorprone"(libs.errorprone.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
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
