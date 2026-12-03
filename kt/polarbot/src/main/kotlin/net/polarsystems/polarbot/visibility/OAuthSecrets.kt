package net.polarsystems.polarbot.visibility

import net.polarsystems.polarbot.platform.readSecret
import java.io.IOException
import java.util.HexFormat

/** The two OAuth credentials (systemd credentials `discord_client_secret`, `oauth_key`; Rust `OAuthSecrets`). */
class OAuthSecrets(val clientSecret: String, oauthKey: ByteArray) {
    /** Decoded from 64 hex characters. */
    val oauthKey: ByteArray = oauthKey.copyOf()

    init {
        require(oauthKey.size == 32) { "oauth_key must be 32 bytes" }
    }

    override fun toString(): String = "OAuthSecrets { .. }"

    companion object {
        /**
         * `null` when either credential is missing or unreadable (visibility sync disabled); throws
         * [IllegalArgumentException] when `oauth_key` is not 64 hex characters.
         */
        fun load(read: (String) -> String? = ::readSecret): OAuthSecrets? {
            fun get(name: String) = try {
                read(name)
            } catch (_: IOException) {
                null
            }
            val clientSecret = get("discord_client_secret") ?: return null
            val key = get("oauth_key") ?: return null
            val hex = key.trim()
            val bytes = if (hex.length == 64) runCatching { HexFormat.of().parseHex(hex) }.getOrNull() else null
            requireNotNull(bytes) { "oauth_key must be 32 bytes as 64 hex characters" }
            return OAuthSecrets(clientSecret, bytes)
        }
    }
}
