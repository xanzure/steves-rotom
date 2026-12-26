plugins {
    alias(libs.plugins.stevesrotom.convention.common)
}

architectury {
    platformSetupLoomIde()
    fabric()
}

configurations {
    getByName("developmentFabric").extendsFrom(common.get())
}

dependencies {
    modImplementation(libs.fabric.loader)
    modImplementation(libs.fabric.kotlin)
    modImplementation(libs.fabric.api)

    modImplementation(libs.cobblemon.fabric)

    // The brain is plain Kotlin, so it is bundled as it is.
    implementation(projects.brain)
    shadowBundle(projects.brain) {
        isTransitive = false
    }
    shadowBundle(projects.common) {
        targetConfiguration = "transformProductionFabric"
        isTransitive = false
    }
}

tasks {
    processResources {
        inputs.property("version", project.version)

        filesMatching("fabric.mod.json") {
            expand("version" to project.version)
        }
    }
}

