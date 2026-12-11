import org.gradle.plugin.compatibility.compatibility

plugins {
    alias(libs.plugins.pluginpublish)
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
}

group = "com.chaoswarehq"
version = "0.5.1"

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    "errorprone"(libs.errorprone.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

gradlePlugin {
    website.set("https://github.com/ChaoswareHQ/PzCore")
    vcsUrl.set("https://github.com/ChaoswareHQ/PzCore")
    plugins {
        create("pzcoreSdk") {
            id = "com.chaoswarehq.pzcore-sdk"
            displayName = "PzCore SDK"
            description =
                "Project Zomboid development tools: zombie.jar API stubs from a local install for compile-time use in the IDE"
            implementationClass = "com.pzcore.sdk.gradle.PzSdkPlugin"
            tags.set(listOf("pzcore", "project-zomboid", "stubs", "dev-tools"))
            compatibility {
                features {
                    configurationCache = true
                }
            }
        }
    }
}

tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "pzcore-sdk",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "PzCore",
            "Automatic-Module-Name" to "com.chaoswarehq.sdk",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("pzcore.realInstall", providers.gradleProperty("pzcore.realInstall").getOrElse("false"))
}
