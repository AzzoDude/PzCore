plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "pzcore-java"

include("pz-agent", "pz-stub")
