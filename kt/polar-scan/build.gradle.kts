import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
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
    // The VerdictJson golden codec lives in main so the bot module's parity tests can reuse it.
    api(libs.serialization.json)
    // Link parsing: ICU4J for UTS 46 (IDNA), confusable skeletons and script data; Guava for the public suffix list.
    implementation(libs.icu4j)
    implementation(libs.guava)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    systemProperty("polar.testdata", rootProject.file("kt/testdata").path)
    systemProperty("polar.corpus", rootProject.file("kt/polar-scan/corpus").path)
    systemProperty("polar.locales", rootProject.file("kt/polar-i18n/locales").path)
}
