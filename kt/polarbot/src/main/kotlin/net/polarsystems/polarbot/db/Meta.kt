package net.polarsystems.polarbot.db

/** `bot_meta`: process-wide key/value state (no personal or guild data). */
class MetaRepo(private val db: Db) {
    /** The stored value of [key], `null` without a row. */
    fun get(key: String): String? =
        db.read { c -> c.queryOne("SELECT value FROM bot_meta WHERE key = ?", key) { it.getString(1) } }

    /**
     * Sets [key] to [value] only if it is unset (`expected == null`) or currently holds [expected];
     * returns whether it was written. A compare-and-swap, so two processes racing cannot both win.
     */
    fun swap(key: String, expected: String?, value: String): Boolean = db.tx { c ->
        val n = if (expected == null) {
            c.execute("INSERT INTO bot_meta (key, value) VALUES (?, ?) ON CONFLICT DO NOTHING", key, value)
        } else {
            c.execute("UPDATE bot_meta SET value = ? WHERE key = ? AND value = ?", value, key, expected)
        }
        n == 1
    }
}
