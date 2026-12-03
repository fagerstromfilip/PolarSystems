package net.polarsystems.install.gui

import net.polarsystems.install.Os
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** The "Add PolarInstall to the applications menu?" offer on Linux (design: Linux archive). */
object MenuEntry {
    private const val LAUNCHER = "PolarInstall"
    private const val ICON = "polarinstall.png"

    private fun home(): Path = Paths.get(System.getProperty("user.home"))
    fun desktopFile(home: Path = home()): Path = home.resolve(".local/share/applications/polarinstall.desktop")
    fun declinedMarker(home: Path = home()): Path = home.resolve(".config/polarinstall/no-menu-entry")

    /** The directory of an unpacked archive (a `jre/` next to `polarinstall-gui.jar`), or null when running from elsewhere. */
    fun appDir(jar: Path? = runCatching { Paths.get(MenuEntry::class.java.protectionDomain.codeSource.location.toURI()) }.getOrNull()): Path? {
        val dir = jar?.toAbsolutePath()?.parent ?: return null
        return dir.takeIf { Files.isDirectory(it.resolve("jre")) && Files.isRegularFile(it.resolve("polarinstall-gui.jar")) }
    }

    /** Whether to ask: Linux, an unpacked archive, no entry yet and no earlier "no thanks". */
    fun shouldOffer(os: Os, appDir: Path?, home: Path = home()): Boolean =
        os == Os.LINUX && appDir != null && Files.notExists(desktopFile(home)) && Files.notExists(declinedMarker(home))

    /** The `.desktop` file text with absolute `Exec` and `Icon` for the archive in [appDir]. */
    fun desktopText(appDir: Path): String {
        val dir = appDir.toAbsolutePath()
        return """
            [Desktop Entry]
            Type=Application
            Name=PolarInstall
            Comment=Install PolarBot as a system service
            Exec=${execQuote(dir.resolve(LAUNCHER).toString())}
            Icon=${dir.resolve(ICON)}
            Terminal=false
            Categories=Utility;System;
            
        """.trimIndent()
    }

    /** Quotes one program path for `Exec=` (Desktop Entry spec: double quotes, reserved characters escaped, `%` doubled). */
    internal fun execQuote(path: String): String {
        val escaped = buildString {
            for (c in path) when (c) {
                '"', '`', '$' -> append('\\').append(c)
                '\\' -> append("\\\\\\\\") // escaped for the Exec quoting, then again for the string syntax
                '%' -> append("%%")
                else -> append(c)
            }
        }
        return "\"$escaped\""
    }

    fun write(appDir: Path, home: Path = home()) {
        val file = desktopFile(home)
        Files.createDirectories(file.parent)
        Files.writeString(file, desktopText(appDir))
    }

    fun decline(home: Path = home()) {
        val marker = declinedMarker(home)
        Files.createDirectories(marker.parent)
        Files.writeString(marker, "")
    }
}
