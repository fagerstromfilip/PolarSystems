package net.polarsystems.i18n

/** Fluent resource files loaded for every locale, in the same order as the Rust crate. */
object Resources {
    val NAMES: List<String> = listOf(
        "main", "errors", "commands", "setup", "moderation", "scan-links", "scan-content",
        "scan-behavior", "scan-threat", "scanner-cmd", "scanner-card", "logging", "visibility",
        "privacy", "help", "lookup", "scan-explain", "gif", "game", "fun",
    )

    /** Extra files for the web modules. The bot loads only [NAMES]. */
    val WEB_NAMES: List<String> = listOf("web-common", "web-account", "web-dash", "web-mail")
}

class Translator {
    private val formatter: Formatter

    /**
     * Loads [names] (default [Resources.NAMES], so the bot is unchanged; web modules pass
     * `Resources.NAMES + Resources.WEB_NAMES`). Throws [IllegalArgumentException] naming the file
     * if a resource fails to parse or has duplicate ids.
     */
    constructor(names: List<String> = Resources.NAMES) {
        val all = LinkedHashMap<String, Pattern>()
        for (name in names) {
            val file = "${Locale.EN.name.lowercase()}/$name.ftl"
            val stream = Translator::class.java.getResourceAsStream("/$file")
                ?: throw IllegalArgumentException("missing resource $file")
            val src = stream.use { it.readBytes().toString(Charsets.UTF_8) }
            for ((id, pattern) in FluentResource.parse(file, src).messages) {
                require(all.put(id, pattern) == null) { "duplicate id $id in $file" }
            }
        }
        formatter = Formatter(all)
    }

    val keys: Set<String> get() = formatter.messages.keys

    fun has(key: String): Boolean = key in formatter.messages

    /** A missing key returns the key itself, like the Rust bot. */
    @Suppress("UNUSED_PARAMETER")
    fun t(locale: Locale, key: String, args: Map<String, Any> = emptyMap()): String =
        if (key in formatter.messages) formatter.format(key, args) else key
}
