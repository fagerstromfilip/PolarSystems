package net.polarsystems.proto

// The Polar protocol (version 1), port of Rust `polar-proto`: `{ "v", "id", "type", "from", "data" }`. Decoding is
// strict: size, then version, then the envelope fields, then the type, then the body, then [validate]. No I/O here.

const val PROTOCOL_VERSION = 1
const val MAX_FRAME_BYTES = 64 * 1024
const val MAX_CAPABILITIES = 16
const val MANAGER_NAME = "polarmanager"

/** Why a frame was refused; [code] is the protocol error to answer with. */
sealed class DecodeException(message: String) : Exception(message) {
    abstract val code: ErrorCode

    class TooLarge(val len: Int) : DecodeException("frame is $len bytes, more than the $MAX_FRAME_BYTES allowed") {
        override val code get() = ErrorCode.BAD_REQUEST
    }

    class Malformed(reason: String) : DecodeException("malformed message: ${short(reason)}") {
        override val code get() = ErrorCode.BAD_REQUEST
    }

    class UnsupportedVersion : DecodeException("unsupported protocol version (this side speaks $PROTOCOL_VERSION)") {
        override val code get() = ErrorCode.UNSUPPORTED_VERSION
    }

    class UnknownType : DecodeException("unknown message type") {
        override val code get() = ErrorCode.UNKNOWN_TYPE
    }

    class Invalid(val kind: String, reason: String) : DecodeException("invalid $kind: ${short(reason)}") {
        override val code get() = ErrorCode.BAD_REQUEST
    }
}

class EncodeTooLargeException(val len: Int) : Exception("encoded frame is $len bytes, more than the $MAX_FRAME_BYTES allowed")

/** Cuts an error text to 200 characters so an error reply stays small. */
private fun short(s: String) = if (s.length > 200) s.substring(0, if (Character.isLowSurrogate(s[200])) 199 else 200) else s

private fun utf8Len(s: String): Int {
    var n = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        n += when {
            c.code < 0x80 -> 1
            c.code < 0x800 -> 2
            Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
            else -> 3
        }
        i++
    }
    return n
}

/** One protocol message with its envelope. */
data class Envelope(val id: MsgId, val from: ClientName, val message: Message) {
    /** Encodes to one frame (`v, id, from, type, data`); throws [EncodeTooLargeException] beyond [MAX_FRAME_BYTES]. */
    fun encode(): String {
        val text = obj(
            "v" to num(PROTOCOL_VERSION.toLong()),
            "id" to str(id.value),
            "from" to str(from.value),
            "type" to str(message.typeName),
            "data" to encodeBody(message),
        ).compact()
        val len = utf8Len(text)
        if (len > MAX_FRAME_BYTES) throw EncodeTooLargeException(len)
        return text
    }

    companion object {
        /** Strictly decodes one frame; throws [DecodeException]. */
        fun decode(text: String): Envelope {
            val len = utf8Len(text)
            if (len > MAX_FRAME_BYTES) throw DecodeException.TooLarge(len)
            val value = try {
                parseJson(text)
            } catch (e: JsonSyntaxException) {
                throw DecodeException.Malformed(e.message ?: "invalid JSON")
            }
            val o = value as? JValue.Obj ?: throw DecodeException.Malformed("not a JSON object")
            when (val v = o.fields["v"]) {
                null -> throw DecodeException.Malformed("missing field `v`")
                is JValue.Num -> if (v.integer() != java.math.BigInteger.ONE) throw DecodeException.UnsupportedVersion()
                else -> throw DecodeException.UnsupportedVersion()
            }
            val (id, type, from, data) = try {
                val f = Fields(o, "RawEnvelope", listOf("v", "id", "type", "from", "data"))
                // `data` is a serde `Value`: present means anything, even `null`.
                if ("data" !in o.fields) throw BodyError("missing field `data`")
                listOf(MsgId(f.req("id").string()), f.req("type").string(), ClientName(f.req("from").string()), o.fields.getValue("data"))
            } catch (e: BodyError) {
                throw DecodeException.Malformed(e.message ?: "invalid envelope")
            } catch (e: FieldError) {
                throw DecodeException.Malformed(e.message ?: "invalid envelope")
            }
            val kind = type as String
            if (kind !in Message.TYPES) throw DecodeException.UnknownType()
            val message = try {
                decodeBody(kind, data as JValue)
            } catch (e: BodyError) {
                throw DecodeException.Invalid(kind, e.message ?: "invalid body")
            }
            message.validate()?.let { throw DecodeException.Invalid(kind, it) }
            return Envelope(id as MsgId, from as ClientName, message)
        }
    }
}
