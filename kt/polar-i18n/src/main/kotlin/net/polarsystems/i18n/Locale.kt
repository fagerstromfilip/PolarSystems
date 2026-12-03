package net.polarsystems.i18n

/** Supported languages. The bot is English-only; the enum stays so another can be added. */
enum class Locale {
    EN;

    companion object {
        /** The bot only speaks English, so every Discord locale maps to [EN]. */
        @Suppress("UNUSED_PARAMETER")
        fun fromDiscordOrDefault(tag: String?): Locale = EN
    }
}
