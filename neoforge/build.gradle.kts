plugins {
    alias(libs.plugins.stevesrotom.convention.common)
}

architectury {
    platformSetupLoomIde()
    neoForge()
}

configurations {
    getByName("developmentNeoForge").extendsFrom(common.get())
}

repositories {
    maven {
        name = "NeoForged"
        url = uri("https://maven.neoforged.net/releases")
    }
    maven {
        name = "Kotlin for Forge"
        url = uri("https://thedarkcolour.github.io/KotlinForForge/")
    }
}

dependencies {
    neoForge(libs.neoforge)

    // The brain is plain Kotlin, so it is bundled as it is.
    implementation(projects.brain)
    shadowBundle(projects.brain) {
        isTransitive = false
    }
    shadowBundle(projects.common) {
        targetConfiguration = "transformProductionNeoForge"
    }

    modImplementation(libs.cobblemon.neoforge)

    implementation(libs.kotlinforforge.neoforge) {
        exclude(group = "net.neoforged.fancymodloader", module = "loader")
    }
}

tasks {
    processResources {
        inputs.property("version", project.version)

        filesMatching("META-INF/neoforge.mods.toml") {
            expand(mapOf("version" to project.version))
        }
    }
}

