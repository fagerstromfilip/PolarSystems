import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

dependencies {
    api(libs.kotlinx.html)
    api(project(":polar-i18n"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

// Terminology check: scans interface text for terms banned by docs/style/terms.md.
val checkTerms by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Fails on banned terms in interface text (docs/style/terms.md)."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "net.polarsystems.webui.Terms"
    workingDir = rootProject.projectDir
    args(rootProject.file("docs/style/terms.md").path, rootProject.projectDir.path)
}

tasks.check { dependsOn(checkTerms) }
