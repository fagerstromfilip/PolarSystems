package net.polarsystems.install

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Where the install scripts keep the bot token on [os]. */
fun storedTokenPath(os: Os): Path = when (os) {
    Os.LINUX -> Paths.get("/etc/polarbot/discord_token.cred")
    Os.MAC -> Paths.get("/Library/Application Support/PolarSystems/polarbot/credentials/discord_token")
    Os.WINDOWS -> Paths.get(System.getenv("ProgramData") ?: "C:\\ProgramData", "PolarBot", "credentials", "discord_token")
}

/**
 * True unless the stored token is known to be absent. On macOS the credentials directory is
 * root:_polarbot 0750, so a normal user cannot tell; "cannot tell" counts as stored.
 */
fun tokenStored(os: Os, notExists: (Path) -> Boolean = { Files.notExists(it) }): Boolean =
    !notExists(storedTokenPath(os))

/** null = no new token (keep the stored one, or let the script ask). */
fun chooseToken(tokenFile: Path?, stored: Boolean, yes: Boolean, p: Prompter?): CharArray? {
    tokenFile?.let { return readTokenFile(it) }
    if (stored) {
        if (yes || p == null || !p.confirm("A token is already stored. Replace it?", false)) return null
    }
    if (p == null) throw PromptAborted("no bot token: pass --token-file FILE")
    while (true) {
        val t = trimmed(p.secret("Discord bot token (input hidden)"))
        if (t.isNotEmpty()) return t
        println("The token cannot be empty.")
    }
}

/** Reads a token file without going through a String; surrounding whitespace (the newline) is dropped. */
private fun readTokenFile(file: Path): CharArray {
    val bytes = Files.readAllBytes(file)
    val chars = StandardCharsets.UTF_8.decode(java.nio.ByteBuffer.wrap(bytes))
    try {
        return trimmed(CharArray(chars.remaining()).also { chars.get(it) })
    } finally {
        bytes.fill(0)
        if (chars.hasArray()) chars.array().fill('\u0000')
    }
}

/** A copy of [chars] without surrounding whitespace; [chars] is wiped. */
internal fun trimmed(chars: CharArray): CharArray {
    try {
        var start = 0
        var end = chars.size
        while (start < end && chars[start].isWhitespace()) start++
        while (end > start && chars[end - 1].isWhitespace()) end--
        return chars.copyOfRange(start, end)
    } finally {
        chars.fill('\u0000')
    }
}
