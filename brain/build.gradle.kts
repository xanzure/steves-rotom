plugins {
    kotlin("jvm")
}

// Plain Kotlin on purpose: nothing here may depend on Minecraft or Cobblemon.
repositories {
    mavenCentral()
}

dependencies {
    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.test {
    useJUnitPlatform()
}
