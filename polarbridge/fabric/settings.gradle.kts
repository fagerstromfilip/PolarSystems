// Standalone build (Fabric Loom is a snapshot plugin; keep it out of the main PolarBridge build).
// The core's sources are compiled straight into the mod; Fabric loads Gson from Minecraft itself.
pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/")
        gradlePluginPortal()
    }
}
rootProject.name = "PolarBridge-fabric"
