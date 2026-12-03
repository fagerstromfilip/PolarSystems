package net.polarsystems.polarbot.platform

import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.readText

private val SECRET_NAME = Regex("[a-z0-9_]{1,64}")

/** systemd's `LoadCredential=` directory, if the service was started with one. */
fun credentialsDir(): Path? = System.getenv("CREDENTIALS_DIRECTORY")?.takeIf { it.isNotEmpty() }?.let(Path::of)

/**
 * `<credsDir>/<name>` (one trailing newline stripped), else env `POLARBOT_<NAME_UPPERCASE>`.
 * Empty counts as missing (null). A credential file that exists but can't be read throws
 * [IOException], like Rust's `SecretError::Io`. [name] must match `[a-z0-9_]{1,64}`, which rules
 * out path traversal and keeps the env var name well-formed.
 */
fun readSecret(
    name: String,
    credsDir: Path? = credentialsDir(),
    env: (String) -> String? = System::getenv,
): String? {
    require(SECRET_NAME.matches(name)) { "invalid secret name: $name" }

    if (credsDir != null) {
        val raw = try {
            credsDir.resolve(name).readText()
        } catch (_: NoSuchFileException) {
            null
        } catch (e: IOException) {
            throw IOException("could not read secret `$name`: ${e.message}", e)
        }
        if (raw != null) {
            val value = raw.removeSuffix("\r\n").let { if (it.length == raw.length) raw.removeSuffix("\n") else it }
            if (value.isNotEmpty()) return value
        }
    }

    return env("POLARBOT_${name.uppercase()}")?.takeIf { it.isNotEmpty() }
}
