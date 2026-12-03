package net.polarsystems.polarbot.game

/** What the bot reads off a Paper console answer when a bridge reports no TPS or version itself (PolarBridge 0.7.x). */
private val COLOUR = Regex("§.")
private val NUMBER = Regex("\\d{1,3}(?:\\.\\d+)?")

/** `TPS from last 1m, 5m, 15m: 20.0, *20.0, 19.5` (colour codes, ANSI and the `*` Paper puts before a value above 20 are ignored) as 1m, 5m, 15m; `null` for anything else. */
internal fun parseTps(output: String): Triple<Double, Double, Double>? {
    val clean = stripAnsi(output).replace(COLOUR, "").replace("*", "")
    val after = clean.substringAfter("15m:", "").takeIf { it.isNotBlank() } ?: return null
    val v = NUMBER.findAll(after.lineSequence().first()).map { it.value.toDouble() }.take(3).toList()
    return if (v.size == 3) Triple(minOf(v[0], 20.0), minOf(v[1], 20.0), minOf(v[2], 20.0)) else null
}

private val MC_VERSION = Regex("\\(MC: ([0-9][0-9A-Za-z._-]{0,31})\\)")
private val API_VERSION = Regex("API version (\\d+(?:\\.\\d+){1,2})-R")
private val PAPER_VERSION = Regex("Paper version (\\d+(?:\\.\\d+){1,2})")

/**
 * The Minecraft version out of Paper's `version` answer (several lines, colour codes possible): `(MC: 1.21.4)` if present, else `API version 1.21.4-R0.1-SNAPSHOT`,
 * else the leading number of `Paper version 1.21.4-123-main@abc`. The "Checking version, please wait..." line says nothing; `null` when no version is there.
 */
internal fun parseMcVersion(output: String): String? {
    val text = stripAnsi(output).replace(COLOUR, "").lineSequence().filterNot { it.contains("Checking version", ignoreCase = true) }.joinToString("\n")
    return listOf(MC_VERSION, API_VERSION, PAPER_VERSION).firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) }
}

/** The first answer of `version` is only "Checking version, please wait..." while Paper looks it up: ask again a moment later. */
internal fun stillChecking(output: String): Boolean = output.contains("Checking version", ignoreCase = true) && parseMcVersion(output) == null
