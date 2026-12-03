plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.shadow) apply false
}

allprojects {
    group = "net.polarsystems"
    // One version for every component: the VERSION file (also read by the PolarBridge builds, render.sh and the version test).
    version = file("$rootDir/VERSION").readText().trim()
}
