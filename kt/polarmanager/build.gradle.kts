import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    implementation(project(":polar-proto"))
    implementation(project(":polar-scan"))
    implementation(libs.coroutines.core)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.websockets)
    implementation(libs.logback.classic)
    implementation(libs.tomlj)
    implementation(project(":polar-db"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass = "net.polarsystems.manager.MainKt"
}

tasks.test {
    useJUnitPlatform()
    systemProperty("polar.testdata", rootProject.file("kt/testdata").path)
    systemProperty("polar.repo", rootProject.projectDir.path)
}

tasks.shadowJar {
    archiveBaseName = "polarmanager"
    archiveClassifier = ""
    archiveVersion = ""
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    manifest {
        attributes(
            "Main-Class" to "net.polarsystems.manager.MainKt",
            "Enable-Native-Access" to "ALL-UNNAMED",
            "Implementation-Version" to project.version.toString(),
            "Polarmanager-Git-Rev" to (findProperty("polarmanager.gitRev") ?: "unknown").toString(),
            "Polarmanager-Build-Date" to (findProperty("polarmanager.buildDate") ?: "unknown").toString(),
        )
    }
}

// The SQL migrations live in `kt/polarmanager/migrations` and are shared (as the bot's are); staged with an index.txt so the
// migrator in kt/polar-db finds them on the classpath, also inside the shaded jar.
val stageMigrations = tasks.register<Sync>("stageMigrations") {
    from(rootProject.file("kt/polarmanager/migrations")) { include("*.sql") }
    into(layout.buildDirectory.dir("generated/migrations/migrations"))
    val dest = layout.buildDirectory.dir("generated/migrations/migrations")
    doLast {
        val names = dest.get().asFile.listFiles { f -> f.name.endsWith(".sql") }!!.map { it.name }.sorted()
        dest.get().file("index.txt").asFile.writeText(names.joinToString("\n", postfix = "\n"))
    }
}

tasks.processResources {
    from(stageMigrations) { into("migrations") }
}

// The manual's role guides are the built-in help (Help.kt): one source, never out of sync.
tasks.processResources {
    from(rootProject.file("docs/site/src/guide")) {
        include("player.md", "moderator.md", "admin.md", "owner.md")
        into("guide")
    }
}
