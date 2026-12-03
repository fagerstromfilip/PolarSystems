// Velocity proxy plugin. velocity-plugin.json is written by hand (no annotation processor).
dependencies {
    compileOnly("com.velocitypowered:velocity-api:4.3.1")
    implementation(project(":core"))
}

tasks.withType<JavaCompile>().configureEach { options.release = 25 } // Velocity 4 needs Java 25

tasks.processResources {
    inputs.property("version", project.version) // expand() is not tracked: a version bump must rebuild the descriptor
    filesMatching("velocity-plugin.json") { expand("version" to project.version) }
}

tasks.jar {
    archiveFileName = "PolarBridge-velocity-${project.version}.jar"
    from(project(":core").sourceSets["main"].output)
}
