package net.polarsystems.polarbot.platform

import java.nio.file.Path

private val windows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

/** `%ProgramData%\PolarBot`, falling back to `C:\ProgramData\PolarBot` when unset or empty. */
private fun windowsBase(): Path =
    Path.of(System.getenv("ProgramData")?.takeIf { it.isNotEmpty() } ?: """C:\ProgramData""", "PolarBot")

/** Linux `/etc/polarbot/config.toml`, Windows `%ProgramData%\PolarBot\config.toml`. */
fun defaultConfigPath(): Path =
    if (windows) windowsBase().resolve("config.toml") else Path.of("/etc/polarbot/config.toml")

/** Linux `/var/lib/polarbot`, Windows `%ProgramData%\PolarBot\data`. */
fun defaultDataDir(): Path =
    if (windows) windowsBase().resolve("data") else Path.of("/var/lib/polarbot")
