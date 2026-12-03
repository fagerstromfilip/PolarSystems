package net.polarsystems.proto

// Validated scalar types (Rust `types.rs`). Every one rejects bad input while decoding, so a decoded message never
// carries an over-long string or a malformed id. Messages never echo the value.

class FieldError(message: String) : Exception(message)

private fun String.scalars() = codePointCount(0, length)

/** Rust `char::is_control`: general category Cc (U+0000–U+001F, U+007F–U+009F). */
private fun isControl(cp: Int) = cp <= 0x1F || cp in 0x7F..0x9F

/** Free text of at most [max] Unicode scalar values; control characters other than `\n` and `\t` are rejected. May be empty. */
class Text private constructor(val max: Int, val value: String) {
    override fun equals(other: Any?) = other is Text && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = value

    companion object {
        fun of(max: Int, s: String): Text {
            if (s.scalars() > max) throw FieldError("text is too long")
            if (s.codePoints().anyMatch { isControl(it) && it != '\n'.code && it != '\t'.code }) {
                throw FieldError("text contains control characters")
            }
            return Text(max, s)
        }

        /** Cuts [s] to [max] scalar values and replaces forbidden control characters with spaces (text the manager builds itself). */
        fun lossy(max: Int, s: String): Text {
            val b = StringBuilder()
            var n = 0
            for (cp in s.codePoints()) {
                if (n == max) break
                b.appendCodePoint(if (isControl(cp) && cp != '\n'.code && cp != '\t'.code) ' '.code else cp)
                n++
            }
            return Text(max, b.toString())
        }
    }
}

/** One line of display text: 1..=[max] scalar values, no control characters at all. */
class Line private constructor(val max: Int, val value: String) {
    override fun equals(other: Any?) = other is Line && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = value

    companion object {
        fun of(max: Int, s: String): Line {
            if (s.isEmpty()) throw FieldError("line is empty")
            if (s.scalars() > max) throw FieldError("line is too long")
            if (s.codePoints().anyMatch(::isControl)) throw FieldError("line contains control characters")
            return Line(max, s)
        }
    }
}

/** A string that passed its pattern check; [kind] names the type for the schema. */
abstract class Checked(val value: String) : Comparable<Checked> {
    override fun equals(other: Any?) = other != null && other::class == this::class && (other as Checked).value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = value
    override fun compareTo(other: Checked) = value.compareTo(other.value)
}

private fun isSlug(s: String, max: Int) =
    s.length in 1..max && s.all { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

private fun check(ok: Boolean, err: String) { if (!ok) throw FieldError(err) }

/** A configured client name (`polarbot`, `mc1-polarcraft`, ...), also the envelope's `from`. */
class ClientName(s: String) : Checked(s) { init { check(isSlug(s, 32), "invalid client name") } }

/** A configured game server id (`mc1`, `stormworks`). */
class GameId(s: String) : Checked(s) { init { check(isSlug(s, 32), "invalid game id") } }

/** A message id chosen by the sender. Replies carry it as `ref_id`. */
class MsgId(s: String) : Checked(s) {
    init { check(s.length in 1..64 && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }, "invalid message id") }
}

/** A Discord user id (snowflake) as a decimal string. */
class DiscordId(s: String) : Checked(s) {
    init {
        check(!s.startsWith('0') && s.isNotEmpty() && s.all { it in '0'..'9' } && (s.toULongOrNull() ?: 0uL) > 0uL, "invalid Discord id")
    }
}

/** A Minecraft (Java) player UUID, lowercase and hyphenated. */
class MinecraftUuid(s: String) : Checked(s) {
    init {
        check(
            s.length == 36 && s.withIndex().all { (i, c) -> if (i == 8 || i == 13 || i == 18 || i == 23) c == '-' else c in '0'..'9' || c in 'a'..'f' },
            "invalid Minecraft UUID",
        )
    }
}

/** A Steam64 id of an individual account (17 digits, `7656119...`). */
class SteamId(s: String) : Checked(s) {
    init { check(s.length == 17 && s.startsWith("7656119") && s.all { it in '0'..'9' }, "invalid Steam id") }
}

/** A 10-digit account-link code. */
class LinkCodeStr(s: String) : Checked(s) { init { check(s.length == 10 && s.all { it in '0'..'9' }, "invalid link code") } }

/** A client's authentication token: 32..=256 printable ASCII characters. `toString` never shows it. */
class Token(private val secret: String) {
    init {
        check(secret.length in MIN_LEN..MAX_LEN, "token has an invalid length")
        check(secret.all { it in '!'..'~' }, "token must be printable ASCII")
    }

    fun expose(): String = secret
    override fun equals(other: Any?) = other is Token && other.secret == secret
    override fun hashCode() = secret.hashCode()
    override fun toString() = "Token(<redacted>)"

    companion object {
        const val MIN_LEN = 32
        const val MAX_LEN = 256
    }
}
