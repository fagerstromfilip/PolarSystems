package net.polarsystems.web.platform

import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.readBytes

class SecretException(message: String) : Exception(message)

/** Names polarweb reads; each is a systemd credential of the same name. */
object SecretNames {
    const val SESSION_KEY = "session_key"
    const val PEPPER = "pepper"
    const val TOTP_KEY = "totp_key"
    const val DEVICE_KEY = "device_key"
    const val BOT_API_KEY = "bot_api_key"
    const val MANAGER_TOKEN = "manager_token"
    const val DISCORD_CLIENT_SECRET = "discord_client_secret"
}

/** `[a-z0-9_]{1,64}`: rules out path traversal in the credentials directory and keeps the env var name well-formed. */
fun isValidSecretName(name: String): Boolean =
    name.length in 1..64 && name.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

private fun missing(name: String) = SecretException(
    "secret `$name` is missing: provide it as a systemd credential (\$CREDENTIALS_DIRECTORY/$name)",
)

private const val MAX_SECRET_BYTES = 64 * 1024

/**
 * `$CREDENTIALS_DIRECTORY/<name>` byte for byte (no newline stripping: write credentials without a trailing newline,
 * e.g. `printf %s`), else, only when the system property `polarweb.dev=true`, env `POLARWEB_<NAME>` as UTF-8.
 * Empty counts as missing; files over 64 KiB are refused. Errors never contain the value.
 */
fun readSecret(
    name: String,
    credsDir: Path? = System.getenv("CREDENTIALS_DIRECTORY")?.takeIf { it.isNotEmpty() }?.let(Path::of),
    dev: Boolean = System.getProperty("polarweb.dev") == "true",
    env: (String) -> String? = System::getenv,
): ByteArray {
    if (!isValidSecretName(name)) throw missing(name)
    if (credsDir != null) {
        val file = credsDir.resolve(name)
        val raw = try {
            if (Files.size(file) > MAX_SECRET_BYTES) throw SecretException("secret `$name` is too large")
            file.readBytes()
        } catch (_: NoSuchFileException) {
            null
        } catch (e: IOException) {
            throw SecretException("could not read secret `$name`: ${e.javaClass.simpleName}")
        }
        if (raw != null && raw.isNotEmpty()) return raw
    }
    if (dev) env("POLARWEB_${name.uppercase()}")?.takeIf { it.isNotEmpty() }?.let { return it.toByteArray(Charsets.UTF_8) }
    throw missing(name)
}
