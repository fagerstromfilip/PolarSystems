// Standalone build (ModDevGradle downloads the NeoForge toolchain; keep it out of the main PolarBridge build).
// The core's sources are compiled straight into the mod; Minecraft ships Gson.
pluginManagement {
    repositories {
        maven("https://maven.neoforged.net/releases")
        gradlePluginPortal()
    }
}
rootProject.name = "PolarBridge-neoforge"
