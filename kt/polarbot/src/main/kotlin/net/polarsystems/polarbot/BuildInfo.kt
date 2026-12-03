package net.polarsystems.polarbot

import java.util.jar.Manifest

/**
 * What was built: version, commit, build date and release channel, read from the manifest of the
 * jar we run from. Outside a jar (tests, IDE) the dev fallbacks apply.
 */
object BuildInfo {
    internal data class Values(val version: String, val gitRev: String, val buildDate: String, val channel: String)

    internal fun fromManifest(manifest: Manifest?): Values {
        fun attr(name: String, fallback: String): String =
            manifest?.mainAttributes?.getValue(name)?.takeIf { it.isNotEmpty() } ?: fallback
        return Values(
            version = attr("Implementation-Version", "0.9.0-beta.1"),
            gitRev = attr("Polarbot-Git-Rev", "unknown"),
            buildDate = attr("Polarbot-Build-Date", "unknown"),
            channel = attr("Polarbot-Channel", "dev"),
        )
    }

    private fun ownManifest(): Manifest? = runCatching {
        val location = BuildInfo::class.java.protectionDomain?.codeSource?.location ?: return null
        val path = java.nio.file.Path.of(location.toURI())
        if (!java.nio.file.Files.isRegularFile(path)) return null
        java.util.jar.JarFile(path.toFile()).use { it.manifest }
    }.getOrNull()

    private val values = fromManifest(ownManifest())

    val VERSION: String = values.version
    val GIT_REV: String = values.gitRev
    val BUILD_DATE: String = values.buildDate
    val CHANNEL: String = values.channel
}
