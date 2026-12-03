package net.polarsystems.db

/**
 * One integer config setting: `[section] key`, its recommended [default] and the accepted range. [floor] marks a
 * security-sensitive setting whose range is a safety bound: its weak-side limit is the recommended default, so an operator can only tighten it.
 */
class Setting(
    val section: String,
    val key: String,
    val default: Long,
    val min: Long,
    val max: Long,
    val unit: String,
    val doc: String,
    val floor: Boolean = false,
) {
    val name get() = "$section.$key"
}

/**
 * A component's integer settings. [load] validates them out of a parsed TOML tree (unknown keys are the caller's
 * business: it adds [keys] to its known-key lists) and installs them; every parse re-installs, so a missing key is
 * always the default. Messages name the key, never the value.
 */
class Tunables(val specs: List<Setting>, private val fail: (String) -> Nothing) {
    private val byName = specs.associateBy { it.name }
    @Volatile private var values: Map<String, Long> = specs.associate { it.name to it.default }

    init {
        require(byName.size == specs.size) { "duplicate setting" }
        require(specs.all { it.default in it.min..it.max }) { "default outside range" }
    }

    /** The sections these settings live in. */
    val sections: List<String> get() = specs.map { it.section }.distinct()

    /** This component's keys in [section] (to append to the caller's known keys). */
    fun keys(section: String): List<String> = specs.filter { it.section == section }.map { it.key }

    operator fun get(name: String): Long = values.getValue(name)

    fun load(root: Map<String, Any?>) {
        val out = HashMap<String, Long>()
        for (s in specs) {
            val v = (root[s.section] as? Map<*, *>)?.get(s.key)
            out[s.name] = when {
                v == null -> s.default
                v !is Long -> fail("${s.name} must be an integer")
                v < s.min || v > s.max -> fail("${s.name} must be between ${s.min} and ${s.max}")
                else -> v
            }
        }
        values = out
    }

    fun reset() { values = specs.associate { it.name to it.default } }

    /** The reference page: every key, default, range and what it does. */
    fun markdown(title: String): String = buildString {
        appendLine("# $title: tuning settings\n")
        appendLine("Every key is optional; a missing key uses the default (the recommended value). Values outside the range stop startup.")
        appendLine("Settings marked **security** have a range that is a safety bound, not just a sanity check.\n")
        for (sec in sections) {
            appendLine("## `[$sec]`\n")
            appendLine("| Key | Default | Range | Unit | Meaning |")
            appendLine("|---|---|---|---|---|")
            for (s in specs.filter { it.section == sec }) {
                appendLine("| `${s.key}`${if (s.floor) " **security**" else ""} | ${s.default} | ${s.min}..${s.max} | ${s.unit} | ${s.doc} |")
            }
            appendLine()
        }
    }
}
