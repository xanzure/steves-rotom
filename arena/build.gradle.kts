import java.util.zip.ZipFile

plugins {
    kotlin("jvm")
    application
}

repositories {
    mavenCentral()
    maven("https://maven.impactdev.net/repository/development/")
}

/** The Cobblemon jar, only for the battle engine packed inside it. */
val engineJar: Configuration by configurations.creating {
    isTransitive = false
}

dependencies {
    implementation(projects.brain)
    implementation(libs.gson)
    engineJar(libs.cobblemon.common)
    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

val showdownDir = layout.buildDirectory.dir("showdown")

val unpackShowdown by tasks.registering(Sync::class) {
    description = "Unpacks the Showdown build that ships inside Cobblemon."
    val nested = provider {
        val zip = temporaryDir.resolve("showdown.zip")
        ZipFile(engineJar.singleFile).use { jar ->
            jar.getInputStream(jar.getEntry("data/cobblemon/showdown.zip")).use { input ->
                zip.outputStream().use { input.copyTo(it) }
            }
        }
        zip
    }
    inputs.files(engineJar)
    from(zipTree(nested))
    exclude("**/*.map")
    into(showdownDir)
}

application {
    mainClass = "com.xanzure.stevesrotom.arena.MainKt"
    applicationDefaultJvmArgs = listOf(
        "-Dshowdown=${showdownDir.get().asFile}",
        "-Dworker=${file("src/main/js/worker.js")}"
    )
}

tasks.named<JavaExec>("run") {
    dependsOn(unpackShowdown)
    workingDir = rootDir
}

tasks.test {
    dependsOn(unpackShowdown)
    useJUnitPlatform()
    systemProperty("showdown", showdownDir.get().asFile)
    systemProperty("worker", file("src/main/js/worker.js"))
}

/** Refreshes the move, ability and item data the brain ships with. Run after updating Cobblemon. */
val exportMechanics by tasks.registering(Exec::class) {
    dependsOn(unpackShowdown)
    commandLine(
        "node", file("src/main/js/export-data.js"), showdownDir.get().asFile,
        rootDir.resolve("brain/src/main/resources/stevesrotom/mechanics.tsv")
    )
}

/** Packs what stats.js made into the file the brain guesses from. */
val exportTeams by tasks.registering(Exec::class) {
    dependsOn(unpackShowdown)
    commandLine(
        "node", file("src/main/js/export-teams.js"), showdownDir.get().asFile, file("teams/stats.json"),
        rootDir.resolve("brain/src/main/resources/stevesrotom/teams.gz")
    )
}
