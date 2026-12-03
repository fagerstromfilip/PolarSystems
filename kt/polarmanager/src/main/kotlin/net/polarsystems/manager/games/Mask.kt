package net.polarsystems.manager.games

// Secrets that game servers (or their plugins) print must not reach the website: every log line goes through [mask]
// before it leaves the manager.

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

/** First words of commands whose arguments are credentials or private messages: such a command is never logged (event log, debug frames). Keep in step with PolarBridge's `Events.SECRET`. */
private val SECRET_COMMANDS = setOf(
    "login", "l", "log", "register", "reg", "unregister", "unreg", "changepassword", "changepass", "changepw", "cp", "password", "passwd", "pass", "pw", "setpassword", "setpass", "resetpassword",
    "createaccount", "auth", "authme", "nlogin", "premium", "2fa", "totp", "captcha", "email", "link", "verify",
    "msg", "tell", "w", "whisper", "m", "t", "r", "reply", "pm", "dm", "mail", "emsg", "etell", "ewhisper", "epm", "er", "ereply", "teammsg", "tm",
)

/** Whether [command] (any leading `/`, any whitespace, with or without a `plugin:` prefix, any case) is one of the [SECRET_COMMANDS]. */
fun isSecretCommand(command: String): Boolean {
    val word = command.trim().trimStart('/').trim().split(Regex("\\s"), limit = 2)[0].substringAfterLast(':').lowercase()
    return word in SECRET_COMMANDS
}
