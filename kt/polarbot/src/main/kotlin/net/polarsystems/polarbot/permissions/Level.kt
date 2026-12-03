package net.polarsystems.polarbot.permissions

/** A staff level, stored in `role_levels.level` (1..=4). Ordered `USER < MOD < ADMIN < OWNER`. */
enum class Level(val value: Int) {
    USER(1),
    MOD(2),
    ADMIN(3),
    OWNER(4),
    ;

    /** The stored column value (Rust `as_i64`). */
    fun asI64(): Long = value.toLong()

    companion object {
        /** Rust `Level::try_from(i64)`: `null` for anything outside 1..=4. */
        fun fromI64(v: Long): Level? = entries.firstOrNull { it.value.toLong() == v }
    }
}
