package net.polarsystems.manager.platform

import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.readText

// Paths and secrets (Rust `platform.rs`). PolarManager drives systemd, so it is Linux-only in practice; the paths are
// the Debian defaults.

class SecretException(message: String) : Exception(message)

fun defaultConfigPath(): Path = Path.of("/etc/polarmanager/config.toml")

fun defaultDataDir(): Path = Path.of("/var/lib/polarmanager")

/** `[a-z0-9_]{1,64}` rules out path traversal in the credentials directory and keeps the env var name well-formed. */
fun isValidSecretName(name: String): Boolean =
    name.length in 1..64 && name.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

private fun missing(name: String) = SecretException(
    "secret `$name` is missing: provide it as a systemd credential (\$CREDENTIALS_DIRECTORY/$name) or set the " +
        "environment variable POLARMANAGER_${name.uppercase()}",
)

/** `$CREDENTIALS_DIRECTORY/<name>` (one trailing newline stripped), else env `POLARMANAGER_<NAME>`. Empty counts as missing. */
fun readSecret(
    name: String,
    credsDir: Path? = System.getenv("CREDENTIALS_DIRECTORY")?.takeIf { it.isNotEmpty() }?.let(Path::of),
    env: (String) -> String? = System::getenv,
): String {
    if (!isValidSecretName(name)) throw missing(name)
    if (credsDir != null) {
        val raw = try {
            credsDir.resolve(name).readText()
        } catch (_: NoSuchFileException) {
            null
        } catch (e: IOException) {
            throw SecretException("could not read secret `$name`: ${e.javaClass.simpleName}")
        }
        if (raw != null) {
            val value = if (raw.endsWith("\r\n")) raw.dropLast(2) else raw.removeSuffix("\n")
            if (value.isNotEmpty()) return value
        }
    }
    return env("POLARMANAGER_${name.uppercase()}")?.takeIf { it.isNotEmpty() } ?: throw missing(name)
}
