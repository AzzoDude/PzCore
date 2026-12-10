import org.gradle.plugin.compatibility.compatibility

plugins {
    alias(libs.plugins.pluginpublish)
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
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
        create("pzStub") {
            id = "com.chaoswarehq.pz-stub"
            displayName = "PzCore zombie stub harvester"
            description =
                "Generates zombie.jar API stubs from a local Project Zomboid install for compile-time use in the IDE"
            implementationClass = "com.pzcore.stub.gradle.PzStubPlugin"
            tags.set(listOf("pzcore", "project-zomboid", "stubs"))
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
            "Implementation-Title" to "pzstub",
            "Implementation-Version" to project.version,
            "Implementation-Vendor" to "PzCore",
            "Automatic-Module-Name" to "com.chaoswarehq.stub",
        )
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("pzcore.realInstall", providers.gradleProperty("pzcore.realInstall").getOrElse("false"))
}
