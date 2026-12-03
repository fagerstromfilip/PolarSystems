import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Cross-browser layout, no-JS and accessibility tests (Playwright for Java, Apache-2.0). Tests only: `check` does not run
// them, `./gradlew :browser-tests:browserTest` does (Playwright downloads the browsers on first use).
plugins {
    alias(libs.plugins.kotlin.jvm)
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

// polarweb's test fakes (FakeBot, FakeManager, RecordingMailer) are reused as they are.
evaluationDependsOn(":polarweb")
evaluationDependsOn(":polar-site")
val webTestOutput = rootProject.project(":polarweb").extensions.getByType<SourceSetContainer>()["test"].output

dependencies {
    testImplementation(project(":polarweb"))
    testImplementation(webTestOutput)
    testImplementation(project(":polar-web-ui"))
    testImplementation(project(":polar-db"))
    testImplementation(project(":polar-i18n"))
    testImplementation(project(":polar-botapi"))
    testImplementation(project(":polar-proto"))
    testImplementation(libs.ktor.server.core)
    testImplementation(libs.ktor.server.cio)
    testImplementation(libs.serialization.json)
    testImplementation(libs.coroutines.core)
    testImplementation(libs.playwright)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The static sites, built with polar-site (docs: with the repository changelog staged in).
val sitesOut = layout.buildDirectory.dir("sites")
val docsSrc = layout.buildDirectory.dir("sites-src/docs")
val stageDocs = tasks.register<Sync>("stageDocs") {
    from(rootProject.file("docs/site/src"))
    from(rootProject.file("CHANGELOG.md")) { rename { "changelog.md" } }
    duplicatesStrategy = DuplicatesStrategy.INCLUDE // the repository changelog replaces the placeholder
    into(docsSrc)
}
val siteCp = rootProject.project(":polar-site").extensions.getByType<SourceSetContainer>()["main"].runtimeClasspath
val siteTasks = listOf(
    Triple("www", rootProject.file("site/www"), "https://polarsystems.net"),
    Triple("get", rootProject.file("site/get"), "https://get.polarsystems.net"),
    Triple("docs", docsSrc.get().asFile, "https://docs.polarsystems.net"),
).map { (name, src, base) ->
    tasks.register<JavaExec>("buildSite-$name") {
        dependsOn(stageDocs, ":polar-site:classes")
        classpath = siteCp
        mainClass = "net.polarsystems.site.MainKt"
        args("build", "--site", name, "--src", src.path, "--out", sitesOut.get().dir(name).asFile.path, "--base-url", base)
        doFirst { sitesOut.get().dir(name).asFile.deleteRecursively() }
    }
}
val buildSites = tasks.register("buildSites") { dependsOn(siteTasks) }

// Not wired into `check`: a plain `test` task would run it, so the suite has its own task and `test` is switched off.
tasks.test { enabled = false }

tasks.register<Test>("browserTest") {
    group = "verification"
    description = "Layout, no-JS, accessibility and passkey tests in Chromium, Firefox and WebKit."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    dependsOn("buildSites")
    systemProperty("browser.sites", sitesOut.get().asFile.path)
    systemProperty("polarweb.example", project(":polarweb").projectDir.resolve("config.example.toml").path)
    // `-Pengines=chromium,firefox` runs fewer engines; `-PrequireAll` fails (instead of skipping) when one cannot start.
    findProperty("engines")?.let { systemProperty("browser.engines", it) }
    if (hasProperty("requireAll")) systemProperty("browser.requireAll", "true")
    outputs.upToDateWhen { false }
    testLogging { events("failed", "skipped"); showStandardStreams = false; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
