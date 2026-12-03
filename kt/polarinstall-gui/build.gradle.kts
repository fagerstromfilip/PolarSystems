import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.shadow)
    alias(libs.plugins.launch4j)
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
    implementation(project(":polarinstall"))
    implementation(libs.flatlaf)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    mainClass = "net.polarsystems.install.gui.MainKt"
}

tasks.test {
    useJUnitPlatform { excludeTags("gui") }
    systemProperty("java.awt.headless", "true")
}

// The page tests need a display (DISPLAY or WAYLAND_DISPLAY); not part of `check`.
val guiTest by tasks.registering(Test::class) {
    description = "Builds every wizard page off-screen; needs a display."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("gui") }
    systemProperty("java.awt.headless", "false")
}

// build-release.sh writes core-sums.txt and release.txt into a directory and passes it here; a dev
// build without the property has no release data (the app then shows its "no release data" page).
findProperty("polarinstall.releaseResources")?.let { dir ->
    sourceSets.main { resources.srcDir(dir) }
}

tasks.shadowJar {
    archiveBaseName = "polarinstall-gui"
    archiveClassifier = ""
    archiveVersion = ""
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    exclude("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    manifest {
        attributes(
            "Main-Class" to "net.polarsystems.install.gui.MainKt",
            "Enable-Native-Access" to "ALL-UNNAMED",
            "Implementation-Version" to project.version.toString(),
            "Polarinstall-Release" to (findProperty("polarinstall.release") ?: "dev").toString(),
        )
    }
}

// The exe's FileVersion/ProductVersion come from the release tag (v1.2.3 or v1.2.3-rc1); a dev build is 0.0.0.0.
val releaseTag = (findProperty("polarinstall.release") ?: "dev").toString()
val releaseParts = Regex("""^v?(\d+)\.(\d+)\.(\d+)""").find(releaseTag)?.groupValues
val releaseNumeric = releaseParts?.let { "${it[1]}.${it[2]}.${it[3]}.0" } ?: "0.0.0.0"
val releaseText = releaseTag.removePrefix("v")

// PolarInstall.exe: wraps the app jar and only ever starts the JRE unpacked next to it (jre\).
launch4j {
    mainClassName = "net.polarsystems.install.gui.MainKt"
    headerType = "gui"
    outfile = "PolarInstall.exe"
    setJarTask(tasks.shadowJar as Provider<Task>)
    bundledJrePath = "jre"
    requiresJdk = false
    // No jreMinVersion/jreMaxVersion: with a min version launch4j searches the registry for a system
    // Java when jre\ is missing and then asks for Java. We ship and pin the JRE, so nothing is checked.
    // Only the wrapped jar is on the classpath (no lib\ next to the exe joins the elevated process).
    copyConfigurable = files()
    jreMinVersion = ""
    downloadUrl = ""
    version = releaseNumeric
    textVersion = releaseText
    errTitle = "PolarInstall"
    // Every launch4j message that can appear names the zip, never Java.
    messagesJreNotFoundError = "Unpack the whole zip first, then start PolarInstall.exe"
    messagesJreVersionError = "Unpack the whole zip first, then start PolarInstall.exe"
    messagesLauncherError = "Unpack the whole zip first, then start PolarInstall.exe"
    messagesStartupError = "PolarInstall could not start. Unpack the whole zip first, then start PolarInstall.exe"
    icon = rootProject.file("install/windows/polarinstall.ico").absolutePath
    manifest = rootProject.file("install/windows/PolarInstall.manifest").absolutePath
    productName = "PolarInstall"
    fileDescription = "PolarInstall"
    companyName = "PolarSystems"
    copyright = "PolarSystems"
}
