plugins {
    id("java-library")
    id("net.neoforged.moddev") version "2.0.148"
}

group = "net.polarsystems"
version = file("$rootDir/../../VERSION").readText().trim() // the repository-wide VERSION

sourceSets.main { java.srcDir("../core/src/main/java"); java.srcDir("../mc/src/main/java") }

java.toolchain.languageVersion = JavaLanguageVersion.of(25)
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

neoForge {
    version = "26.3.0.109"
}

tasks.processResources {
    inputs.property("version", project.version) // expand() is not tracked: a version bump must rebuild the descriptor
    filesMatching("META-INF/neoforge.mods.toml") { expand("version" to project.version) }
}

tasks.jar { archiveFileName = "PolarBridge-neoforge-${project.version}.jar" }

// The manual's role guides are the in-game help (Help.java).
tasks.processResources {
    from(file("../../docs/site/src/guide")) {
        include("player.md", "moderator.md", "admin.md", "owner.md")
        into("guide")
    }
}
