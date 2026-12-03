// One jar for Spigot, Paper, Purpur and Folia (Folia/Paper-only code is guarded at runtime).
dependencies {
    // The Paper build the server runs (deploy/games/install-paper.sh); Paper's API is a superset of Spigot's.
    compileOnly("io.papermc.paper:paper-api:26.3.build.214-stable")
    implementation(project(":core"))
}

tasks.withType<JavaCompile>().configureEach { options.release = 25 } // Minecraft 26.x needs Java 25

tasks.processResources {
    inputs.property("version", project.version) // expand() is not tracked: a version bump must rebuild plugin.yml
    filesMatching("plugin.yml") { expand("version" to project.version) }
}

tasks.jar {
    archiveFileName = "PolarBridge-bukkit-${project.version}.jar"
    // Our own core goes into the jar; no third-party code is bundled.
    from(project(":core").sourceSets["main"].output)
}
