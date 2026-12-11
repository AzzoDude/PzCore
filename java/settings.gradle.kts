pluginManagement {
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Version catalogs are not available in settings plugin blocks; keep in sync with
    // the foojay version in gradle/libs.versions.toml.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "pzcore-java"

include("pz-agent", "pz-sdk")
