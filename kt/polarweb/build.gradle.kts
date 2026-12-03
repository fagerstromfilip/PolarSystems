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
    implementation(project(":polar-web-ui"))
    implementation(project(":polar-db"))
    implementation(project(":polar-i18n"))
    implementation(project(":polar-botapi"))
    implementation(project(":polar-proto"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.logback.classic)
    implementation(libs.tomlj)
    implementation(libs.coroutines.core)
    implementation(libs.zxcvbn4j)
    implementation(libs.bcprov)
    implementation(libs.angus.mail)
    implementation(libs.zxing.core)
    implementation(libs.webauthn4j.core)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.server.websockets)
    testImplementation("com.webauthn4j:webauthn4j-test:${libs.versions.webauthn4j.get()}")
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass = "net.polarsystems.web.MainKt"
}

tasks.test {
    useJUnitPlatform()
    systemProperty("polarweb.example", projectDir.resolve("config.example.toml").path)
}

tasks.shadowJar {
    archiveBaseName = "polarweb"
    archiveClassifier = ""
    archiveVersion = ""
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    manifest {
        attributes(
            "Main-Class" to "net.polarsystems.web.MainKt",
            "Enable-Native-Access" to "ALL-UNNAMED",
            "Implementation-Version" to project.version.toString(),
            "Polarweb-Git-Rev" to (findProperty("polarweb.gitRev") ?: "unknown").toString(),
            "Polarweb-Build-Date" to (findProperty("polarweb.buildDate") ?: "unknown").toString(),
        )
    }
}

// The SQL migrations live in `kt/polarweb/migrations`; staged with an index.txt so the
// migrator in kt/polar-db finds them on the classpath, also inside the shaded jar.
val stageMigrations = tasks.register<Sync>("stageMigrations") {
    from(rootProject.file("kt/polarweb/migrations")) { include("*.sql") }
    into(layout.buildDirectory.dir("generated/migrations/migrations"))
    val dest = layout.buildDirectory.dir("generated/migrations/migrations")
    doLast {
        val names = dest.get().asFile.listFiles { f -> f.name.endsWith(".sql") }!!.map { it.name }.sorted()
        dest.get().file("index.txt").asFile.writeText(if (names.isEmpty()) "" else names.joinToString("\n", postfix = "\n"))
    }
}

tasks.processResources {
    from(stageMigrations) { into("migrations") }
}
