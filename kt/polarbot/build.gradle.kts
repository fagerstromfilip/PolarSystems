import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.shadow)
    application
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        freeCompilerArgs.add("-Xjdk-release=21")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach { options.release = 21 }

dependencies {
    implementation(project(":polar-i18n"))
    implementation(project(":polar-scan"))
    implementation(project(":polar-proto"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    implementation(libs.jda)
    implementation(libs.coroutines.core)
    implementation(libs.logback.classic)
    implementation(libs.tomlj)
    implementation(libs.serialization.json)
    implementation(project(":polar-db"))
    implementation(project(":polar-botapi"))
    implementation(libs.imageio.webp)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.serialization.json)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The SQL migrations live in `kt/polarbot/migrations` and are shared, not copied into the source tree. They are staged
// under `migrations/` in the build directory together with an `index.txt` listing them, so the migrator can
// find them on the classpath both from build/ and from inside the shaded jar (no directory listing there).
val stageMigrations = tasks.register<Sync>("stageMigrations") {
    from(rootProject.file("kt/polarbot/migrations")) { include("*.sql") }
    into(layout.buildDirectory.dir("generated/migrations/migrations"))
    val dest = layout.buildDirectory.dir("generated/migrations/migrations")
    doLast {
        val names = dest.get().asFile.listFiles { f -> f.name.endsWith(".sql") }!!.map { it.name }.sorted()
        dest.get().file("index.txt").asFile.writeText(names.joinToString("\n", postfix = "\n"))
    }
}

// The font (and its license) of generated pictures lives under `kt/` as well.
tasks.processResources {
    from(stageMigrations) { into("migrations") }
    from(rootProject.file("kt/polarbot/assets/fonts")) { into("fonts") }
    // The changelog the release notice quotes is the repo's own, bundled from the root (no copy in the tree).
    from(rootProject.file("CHANGELOG.md"))
    // The shared web stylesheet, copied from the design module's resources (the bot does not depend on that module).
    from(rootProject.file("kt/polar-web-ui/src/main/resources/static/polar.css")) { into("static") }
}

application {
    mainClass = "net.polarsystems.polarbot.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    systemProperty("java.awt.headless", "true")
    systemProperty("polar.testdata", rootProject.file("kt/testdata").path)
    systemProperty("polar.repo", rootProject.projectDir.path)
}

tasks.shadowJar {
    archiveBaseName = "polarbot"
    archiveClassifier = ""
    archiveVersion = ""
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    manifest {
        attributes(
            "Main-Class" to "net.polarsystems.polarbot.MainKt",
            "Enable-Native-Access" to "ALL-UNNAMED",
            "Implementation-Version" to project.version.toString(),
            "Polarbot-Channel" to (findProperty("polarbot.channel") ?: "dev").toString(),
            "Polarbot-Git-Rev" to (findProperty("polarbot.gitRev") ?: "unknown").toString(),
            "Polarbot-Build-Date" to (findProperty("polarbot.buildDate") ?: "unknown").toString(),
        )
    }
}
