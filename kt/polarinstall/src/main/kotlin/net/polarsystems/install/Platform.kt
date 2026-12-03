package net.polarsystems.install

enum class Os { LINUX, MAC, WINDOWS }

data class Platform(val os: Os, val arch: String) {
    val id: String get() = "${os.name.lowercase()}-$arch"

    companion object
}

/** Detects the running platform; null for an OS or CPU architecture we do not ship for. */
fun Platform.Companion.detect(
    osName: String = System.getProperty("os.name"),
    osArch: String = System.getProperty("os.arch"),
): Platform? {
    val name = osName.lowercase()
    val os = when {
        name.startsWith("linux") -> Os.LINUX
        name.startsWith("mac") || name.startsWith("darwin") -> Os.MAC
        name.startsWith("windows") -> Os.WINDOWS
        else -> return null
    }
    val arch = when (osArch.lowercase()) {
        "amd64", "x86_64" -> "x64"
        "aarch64", "arm64" -> "aarch64"
        else -> return null
    }
    // Windows on ARM runs the x64 JRE under emulation, so we only ship x64 there.
    return Platform(os, if (os == Os.WINDOWS) "x64" else arch)
}
