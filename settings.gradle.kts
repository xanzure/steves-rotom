enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        maven("https://maven.architectury.dev/")
        maven("https://files.minecraftforge.net/maven/")
        gradlePluginPortal()
    }

    includeBuild("gradle/build-logic")
}

rootProject.name = "stevesrotom"

include("brain")
include("arena")
include("common")
include("fabric")
include("neoforge")
