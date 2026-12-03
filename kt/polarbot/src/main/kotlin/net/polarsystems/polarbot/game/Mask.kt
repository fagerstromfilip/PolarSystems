package net.polarsystems.polarbot.game

// Console output is masked before it is posted to Discord (a copy of PolarManager's log masking: PolarBot does not depend on it).

private const val HIDDEN = "[hidden]"

/** Discord bot token shape: `<id>.<timestamp>.<hmac>`. */
private val DISCORD_TOKEN = Regex("[A-Za-z0-9_-]{23,28}\\.[A-Za-z0-9_-]{6,7}\\.[A-Za-z0-9_-]{27,}")

/** A JSON web token (`eyJ…`). */
private val JWT = Regex("eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+")

/**
 * `token=…`, `password: …`, `Authorization: …`, `"api_key":"…"`: the key stays, the value goes. A quoted value is taken
 * whole, an unquoted one runs to the end of the line. An existing `[hidden]` is matched alone, so masking twice is the
 * same as masking once.
 */
private val KEY_VALUE = Regex(
    """(?i)((?:authorization|token|password|passwd|secret|api[_-]?key|bearer|auth|credential|session|cookie)["']?\s*[=:]\s*)""" +
        """(?:\[hidden]|"[^"]*"|'[^']*'|.*)""",
)

/** A bare `Bearer <credential>` / `Basic <credential>`. */
private val SCHEME = Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]{8,}""")

private val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

/** [s] without terminal escape sequences (a colour code inside `password` must not hide it from [mask]). */
fun stripAnsi(s: String): String = s.replace(ANSI, "").replace("\u001B", "")

/** [line] with Discord tokens, JWTs, `key=value` secrets and bearer/basic credentials replaced by `[hidden]`. */
fun mask(line: String): String = line
    .replace(DISCORD_TOKEN, HIDDEN)
    .replace(JWT, HIDDEN)
    .replace(KEY_VALUE) { it.groupValues[1] + HIDDEN }
    .replace(SCHEME) { it.groupValues[1] + " " + HIDDEN }

/** IPv4 addresses (players' and servers') and `scheme://user:password@host` credentials: console output goes to a Discord channel. */
private val IPV4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
private val URL_CREDENTIALS = Regex("""(://)[^/\s:@]+:[^@\s]+@""")

/** Full or `::`-compressed IPv6; plain `12:30:45` clock times are not touched (a compressed address always has `::`). */
private val IPV6 = Regex("""(?<![\w:])(?:(?:[0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}|(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4}){0,6})?::(?:[0-9a-fA-F]{1,4}(?::[0-9a-fA-F]{1,4}){0,6})?)(?![\w:])""")

internal fun maskMore(s: String): String = mask(s).replace(URL_CREDENTIALS) { it.groupValues[1] + HIDDEN + "@" }.replace(IPV4, HIDDEN).replace(IPV6, HIDDEN)
