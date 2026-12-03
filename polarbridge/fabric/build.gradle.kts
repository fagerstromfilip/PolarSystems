plugins {
    id("net.fabricmc.fabric-loom") version "1.19-SNAPSHOT"
}

group = "net.polarsystems"
version = file("$rootDir/../../VERSION").readText().trim() // the repository-wide VERSION

repositories {
    mavenCentral()
}

val coreMain = file("../core/src/main/java")

sourceSets.main { java.srcDir(coreMain); java.srcDir("../mc/src/main/java") }

dependencies {
    minecraft("com.mojang:minecraft:26.3")
    implementation("net.fabricmc:fabric-loader:0.20.1")
    implementation("net.fabricmc.fabric-api:fabric-api:0.166.2+26.3")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
}

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

tasks.processResources {
    inputs.property("version", project.version) // expand() is not tracked: a version bump must rebuild the descriptor
    filesMatching("fabric.mod.json") { expand("version" to project.version) }
}

tasks.jar {
    archiveFileName = "PolarBridge-fabric-${project.version}.jar"
}

// The manual's role guides are the in-game help (Help.java).
tasks.processResources {
    from(file("../../docs/site/src/guide")) {
        include("player.md", "moderator.md", "admin.md", "owner.md")
        into("guide")
    }
}
