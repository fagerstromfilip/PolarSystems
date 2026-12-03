package net.polarsystems.scan

/** One message to scan. Timestamps are unix seconds. Port of `types.rs` `MessageInput`. */
data class MessageInput(
    val guildId: Long,
    val channelId: Long,
    val messageId: Long,
    val authorId: Long,
    val content: String,
    val attachmentNames: List<String>,
    val accountCreatedAt: Long,
    val joinedAt: Long?,
    /** Rust's `usize`; values above Long.MAX_VALUE (the goldens use usize::MAX) are clamped. Add saturating. */
    val mentionCount: Long,
    val roleMentionCount: Long,
    val isEdit: Boolean,
    /** The author's punishment-history rows in this guild over the last 180 days. */
    val priorPunishments: Int,
)

/** Variants in Rust's declaration order; [kindId] is `SignalKind::as_str`. */
enum class SignalKind(val kindId: String) {
    ThreatListDomain("threat-list"),
    GuildBlockedDomain("guild-blocked"),
    LookalikeDomain("lookalike"),
    PunycodeDomain("punycode"),
    IpAddressUrl("ip-url"),
    UrlShortener("shortener"),
    SuspiciousTld("suspicious-tld"),
    MaskedLink("masked-link"),
    DiscordInvite("invite"),
    ScamPhrase("scam-phrase"),
    MassMention("mass-mention"),
    EveryoneAttempt("everyone"),
    NewAccount("new-account"),
    RecentlyJoined("recently-joined"),
    HackedAccountBurst("hacked-burst"),
    Flood("flood"),
    AllowlistedDomain("allowlisted"),
    PriorPunishments("prior-punishments"),

    /** An attachment that runs code (program, installer or script); dry-run analysis only. */
    ExecutableAttachment("executable"),

    /** A harmless-looking extension in front of one that runs code (`photo.png.exe`). */
    DoubleExtension("double-extension"),

    /** The attachment's content type and extension disagree, and one of them runs code. */
    AttachmentTypeMismatch("type-mismatch"),

    /** A phrase that almost only ever appears in scams, outside a discussion about scams. Sets a floor. */
    CriticalPhrase("critical-phrase"),

    /** A step of the "move off Discord" funnel, or the bonus for several of them. */
    SocialFunnel("social-funnel"),

    /** A link to a Discord user profile (`discord.com/users/<id>`). */
    ProfileRedirect("profile-redirect"),

    /** A link to an adult site. Weight 0, never raises the score; sets [Verdict.nsfwLink]. */
    AdultDomain("adult-domain"),

    /**
     * One of the server's own phrases (`/scanner phrase`), 0.5.0. Not in Rust: appended after the Rust variants so their
     * order stays; it only adds weight and has no floor.
     */
    CustomPhrase("custom-phrase"),
    ;

    companion object {
        /** Every kind, in Rust order (`SignalKind::ALL`). */
        val ALL: List<SignalKind> = entries

        fun fromKindId(id: String): SignalKind? = entries.firstOrNull { it.kindId == id }
    }
}

/** A translatable explanation: a Fluent key (`scan-reason-*`) plus its arguments, in order. */
data class Reason(val key: String, val args: List<Pair<String, String>>)

/** [weight] is an f32 log-odds contribution (see [fuse]); goldens compare it by raw bits. */
data class Signal(val kind: SignalKind, val weight: Float, val detail: Reason) {
    /** The f32 bit pattern as an unsigned value (golden `weight_bits`). */
    val weightBits: Long get() = weight.toRawBits().toLong() and 0xFFFFFFFFL
}

/** The messages of a hacked-account burst, as `(channelId, messageId)`. */
data class HackedBurst(val messages: List<Pair<Long, Long>> = emptyList())

data class Verdict(
    /** 0..=100. */
    val score: Int,
    val signals: List<Signal>,
    /** Registrable domains found in the message. */
    val domains: List<String>,
    /** The subset of [domains] that carried a domain signal of their own. Never official domains. */
    val riskyDomains: List<String>,
    val hacked: HackedBurst?,
    /** A link to an adult site; separate from the scam score. */
    val nsfwLink: Boolean,
)

/**
 * One of a server's own scam phrases. [normalized] is [normalizePhrase] of what the admin typed (already in phrase form);
 * [weight] is 1..=5 and is mapped onto the phrase weight scale by [customPhraseWeight].
 */
data class CustomPhrase(val normalized: String, val weight: Int)

/**
 * Per-guild lists; domains are registrable, lowercase, punycode. [customPhrases] are the server's own phrases (at most
 * [MAX_CUSTOM_PHRASES] are looked at); empty (the default) gives exactly the 0.4.0 verdict.
 */
data class GuildLists(
    val allow: Set<String>,
    val block: Set<String>,
    val allowInvites: Boolean,
    val customPhrases: List<CustomPhrase> = emptyList(),
)
