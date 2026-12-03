dependencies {
    // Every platform ships Gson; the core compiles against it only.
    compileOnly("com.google.code.gson:gson:2.13.2")
    testImplementation("com.google.code.gson:gson:2.13.2")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // The protocol fixtures shared with kt/polar-proto (ProtoTest.polarcraftFixturesAreValidFrames).
    systemProperty("polarbridge.fixtures", file("src/test/resources/protocol-fixtures.json").absolutePath)
    // ManagerClientE2ETest runs the Kotlin PolarManager jar (./gradlew :polarmanager:shadowJar); skipped without it.
    systemProperty("polarcraft.manager", rootDir.resolve("../kt/polarmanager/build/libs/polarmanager.jar").absolutePath)
}

// The manual's role guides are the in-game help (Help.java): one source, never out of sync.
tasks.processResources {
    from(rootDir.resolve("../docs/site/src/guide")) {
        include("player.md", "moderator.md", "admin.md", "owner.md")
        into("guide")
    }
}
