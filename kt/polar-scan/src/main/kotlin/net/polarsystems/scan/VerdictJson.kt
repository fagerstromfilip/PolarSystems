package net.polarsystems.scan

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Codec for the Rust scanner goldens (`kt/testdata/scan` (corpus, cases, sequences), see `kt/testdata/README.md`).
 * The DTOs mirror the JSON exactly (unknown keys are an error); `toDomain()` converts to the scanner
 * types. A signal's weight is rebuilt from `weight_bits` (read as Long: negative f32 bit patterns
 * exceed Int), never from the decimal `weight`.
 */
object VerdictJson {
    val json: Json = Json { ignoreUnknownKeys = false }

    fun decodeCorpus(text: String): List<CorpusEntry> = json.decodeFromString(ListSerializer(CorpusEntry.serializer()), text)

    fun decodeCases(text: String): List<CaseEntry> =
        json.decodeFromString(ListSerializer(CaseEntry.serializer()), text).onEach { c ->
            c.analysis?.attachments?.forEach { it.content.validate(c.name) }
        }

    fun decodeSequences(text: String): List<SequenceEntry> =
        json.decodeFromString(ListSerializer(SequenceEntry.serializer()), text).onEach { seq ->
            seq.steps.forEachIndexed { i, step -> step.validate("${seq.name}#$i") }
        }

    fun decodeVerdict(text: String): VerdictDto = json.decodeFromString(VerdictDto.serializer(), text)
}

private fun ULong.clampToLong(): Long = if (this > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else toLong()

@Serializable
data class MessageInputDto(
    @SerialName("guild_id") val guildId: Long,
    @SerialName("channel_id") val channelId: Long,
    @SerialName("message_id") val messageId: Long,
    @SerialName("author_id") val authorId: Long,
    val content: String,
    @SerialName("attachment_names") val attachmentNames: List<String>,
    @SerialName("account_created_at") val accountCreatedAt: Long,
    @SerialName("joined_at") val joinedAt: Long?,
    @SerialName("mention_count") val mentionCount: ULong,
    @SerialName("role_mention_count") val roleMentionCount: ULong,
    @SerialName("is_edit") val isEdit: Boolean,
    @SerialName("prior_punishments") val priorPunishments: Int,
) {
    fun toDomain() = MessageInput(
        guildId, channelId, messageId, authorId, content, attachmentNames, accountCreatedAt,
        joinedAt, mentionCount.clampToLong(), roleMentionCount.clampToLong(), isEdit, priorPunishments,
    )
}

@Serializable
data class GuildListsDto(
    val allow: List<String>,
    val block: List<String>,
    @SerialName("allow_invites") val allowInvites: Boolean,
) {
    fun toDomain() = GuildLists(allow.toSet(), block.toSet(), allowInvites)
}

@Serializable
data class ReasonDto(val key: String, val args: List<List<String>>) {
    fun toDomain() = Reason(
        key,
        args.map {
            require(it.size == 2) { "reason arg must be [name, value]: $it" }
            it[0] to it[1]
        },
    )
}

@Serializable
data class SignalDto(
    val kind: String,
    @SerialName("kind_id") val kindId: String,
    /** Shortest decimal of the f32; informational, [weightBits] is authoritative. */
    val weight: Double,
    @SerialName("weight_bits") val weightBits: Long,
    val detail: ReasonDto,
) {
    fun toDomain(): Signal {
        val k = SignalKind.valueOf(kind)
        require(k.kindId == kindId) { "kind_id $kindId does not match $kind" }
        require(weightBits in 0..0xFFFFFFFFL) { "weight_bits out of range: $weightBits" }
        return Signal(k, Float.fromBits(weightBits.toInt()), detail.toDomain())
    }
}

@Serializable
data class HackedDto(val messages: List<List<Long>>) {
    fun toDomain() = HackedBurst(
        messages.map {
            require(it.size == 2) { "hacked message must be [channel_id, message_id]: $it" }
            it[0] to it[1]
        },
    )
}

@Serializable
data class VerdictDto(
    val score: Int,
    val signals: List<SignalDto>,
    val domains: List<String>,
    @SerialName("risky_domains") val riskyDomains: List<String>,
    val hacked: HackedDto?,
    @SerialName("nsfw_link") val nsfwLink: Boolean,
) {
    fun toDomain() = Verdict(
        score, signals.map { it.toDomain() }, domains, riskyDomains, hacked?.toDomain(), nsfwLink,
    )
}

/** `links::extract_urls` output as exported. */
@Serializable
data class ExtractedUrlDto(
    val raw: String,
    val host: String,
    @SerialName("unicode_host") val unicodeHost: String,
    val registrable: String?,
    @SerialName("is_ip") val isIp: Boolean,
    @SerialName("is_punycode") val isPunycode: Boolean,
    @SerialName("masked_text") val maskedText: String?,
)

@Serializable
data class AttachmentInDto(
    val filename: String,
    @SerialName("content_type") val contentType: String?,
    val size: Long,
)

@Serializable
data class AttachmentContentDto(
    /** `not_applicable`, `pending` or `analyzed`. */
    val type: String,
    val signals: List<SignalDto>? = null,
) {
    /** An analyzed attachment must carry its signals; the other two types carry none. */
    internal fun validate(where: String) {
        when (type) {
            "analyzed" -> if (signals == null) throw SerializationException("$where: analyzed attachment without signals")
            "not_applicable", "pending" -> if (signals != null) throw SerializationException("$where: $type attachment with signals")
            else -> throw SerializationException("$where: unknown attachment content type '$type'")
        }
    }
}

@Serializable
data class AttachmentAnalysisDto(
    val filename: String,
    @SerialName("class") val attachmentClass: String,
    val size: Long,
    val signals: List<SignalDto>,
    val content: AttachmentContentDto,
)

/** `Scanner::analyze` output, present when a case has attachments. */
@Serializable
data class AnalysisDto(
    @SerialName("attachments_in") val attachmentsIn: List<AttachmentInDto>,
    val verdict: VerdictDto,
    val rating: Int,
    val attachments: List<AttachmentAnalysisDto>,
)

/** `behavior_snapshot` after a sequence step. */
@Serializable
data class SnapshotDto(
    @SerialName("recent_messages") val recentMessages: Int,
    @SerialName("flood_window_messages") val floodWindowMessages: Int,
    val flooding: Boolean,
    @SerialName("burst_channels") val burstChannels: Int,
    val burst: Boolean,
    @SerialName("last_seen") val lastSeen: Long,
)

@Serializable
data class CorpusEntry(
    val source: String,
    val input: MessageInputDto,
    val lists: GuildListsDto,
    @SerialName("threat_list") val threatList: List<String>,
    val now: Long,
    val verdict: VerdictDto,
)

@Serializable
data class CaseEntry(
    val name: String,
    val group: String,
    val input: MessageInputDto,
    val lists: GuildListsDto,
    @SerialName("threat_list") val threatList: List<String>,
    @SerialName("adult_list") val adultList: List<String>,
    val now: Long,
    val urls: List<ExtractedUrlDto>,
    val verdict: VerdictDto,
    val analysis: AnalysisDto? = null,
)

/**
 * One step: `op` is `scan`, `evaluate` or `sweep`. A scan carries input, lists, verdict and snapshot; an evaluate
 * input, lists and verdict (a snapshot is optional); a sweep only `now` and `tracked_users`.
 */
@Serializable
data class StepDto(
    val op: String,
    val input: MessageInputDto? = null,
    val lists: GuildListsDto? = null,
    val now: Long,
    val verdict: VerdictDto? = null,
    val snapshot: SnapshotDto? = null,
    @SerialName("tracked_users") val trackedUsers: Int,
) {
    internal fun validate(where: String) {
        fun need(name: String, present: Boolean) {
            if (!present) throw SerializationException("$where: $op step without $name")
        }
        when (op) {
            "scan" -> {
                need("input", input != null)
                need("lists", lists != null)
                need("verdict", verdict != null)
                need("snapshot", snapshot != null)
            }
            "evaluate" -> {
                need("input", input != null)
                need("lists", lists != null)
                need("verdict", verdict != null)
            }
            "sweep" -> if (input != null || lists != null || verdict != null || snapshot != null) {
                throw SerializationException("$where: sweep step with message data")
            }
            else -> throw SerializationException("$where: unknown op '$op'")
        }
    }
}

@Serializable
data class SequenceEntry(
    val name: String,
    val note: String,
    @SerialName("threat_list") val threatList: List<String>,
    @SerialName("adult_list") val adultList: List<String>,
    val steps: List<StepDto>,
)
