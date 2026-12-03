package net.polarsystems.polarbot.db

import net.polarsystems.polarbot.scanner.AnonymizedText
import java.sql.Connection
import org.slf4j.LoggerFactory

/** Allowed `timeout_secs` range (1 minute to 28 days). */
val TIMEOUT_SECS_RANGE: IntRange = 60..2_419_200

/** Longest stored training text (Unicode scalar values, after anonymisation). */
const val TRAINING_TEXT_MAX: Int = 2000

/** Longest training category name. */
private const val CATEGORY_MAX = 32

/** What the scanner does at or above the punish threshold. */
enum class PunishAction(val wire: String) {
    NONE("none"),
    TIMEOUT("timeout"),
    KICK("kick"),
    BAN("ban"),
    ;

    companion object {
        fun parse(s: String): PunishAction? = entries.firstOrNull { it.wire == s }
    }
}

/** What the scanner does on a hacked-account burst. */
enum class HackedAction(val wire: String) {
    NONE("none"),
    DELETE("delete"),
    DELETE_TIMEOUT("delete_timeout"),
    ;

    companion object {
        fun parse(s: String): HackedAction? = entries.firstOrNull { it.wire == s }
    }
}

/** `all`: scan every channel except exempt ones; `selected`: only monitored channels. */
enum class ChannelMode(val wire: String) {
    ALL("all"),
    SELECTED("selected"),
    ;

    companion object {
        fun parse(s: String): ChannelMode? = entries.firstOrNull { it.wire == s }
    }
}

enum class ChannelRule(val wire: String) {
    MONITOR("monitor"),
    EXEMPT("exempt"),
    ;

    companion object {
        fun parse(s: String): ChannelRule? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * What the scanner does with a link to an adult site (separate from the scam score, never in
 * age-restricted channels).
 */
enum class NsfwAction(val wire: String) {
    IGNORE("ignore"),
    LOG("log"),
    DELETE("delete"),
    DELETE_TIMEOUT("delete_timeout"),
    ;

    companion object {
        fun parse(s: String): NsfwAction? = entries.firstOrNull { it.wire == s }
    }
}

enum class DomainList(val wire: String) {
    ALLOW("allow"),
    BLOCK("block"),
    ;

    companion object {
        fun parse(s: String): DomainList? = entries.firstOrNull { it.wire == s }
    }
}

/** A moderator's verdict on a flagged message. */
enum class TrainingVerdict(val wire: String) {
    VIOLATION("violation"),
    OK("ok"),
    ;

    companion object {
        fun parse(s: String): TrainingVerdict? = entries.firstOrNull { it.wire == s }
    }
}

/** Invariant: `1 <= logThreshold <= deleteThreshold <= punishThreshold <= 100` (checked on write). */
data class ScanSettings(
    val guildId: Long,
    val enabled: Boolean,
    val logThreshold: Int,
    val deleteThreshold: Int,
    val punishThreshold: Int,
    val punishAction: PunishAction,
    /** In [TIMEOUT_SECS_RANGE]. */
    val timeoutSecs: Int,
    val hackedAction: HackedAction,
    val modRoleId: Long?,
    val allowInvites: Boolean,
    val channelMode: ChannelMode,
    /**
     * `false`: log-only mode. Flagged messages are logged and get a card, but nothing is deleted and
     * nobody is punished, whatever the thresholds and actions say.
     */
    val actionsEnabled: Boolean,
    /** Adult-site links. In log-only mode anything but [NsfwAction.IGNORE] only logs. */
    val nsfwAction: NsfwAction,
) {
    companion object {
        /**
         * Defaults for a guild without a row: enabled, 60/90/97, 1 h timeout, hacked => delete + timeout,
         * invites not allowed, all channels, actions enabled, adult-site links deleted. (Guilds that existed
         * before the scanner shipped got a log-only row in migration 0002; existing rows got
         * `nsfw_action = log` in 0007.)
         */
        fun defaults(guildId: Long) = ScanSettings(
            guildId = guildId,
            enabled = true,
            logThreshold = 60,
            deleteThreshold = 90,
            punishThreshold = 97,
            punishAction = PunishAction.TIMEOUT,
            timeoutSecs = 3600,
            hackedAction = HackedAction.DELETE_TIMEOUT,
            modRoleId = null,
            allowInvites = false,
            channelMode = ChannelMode.ALL,
            actionsEnabled = true,
            nsfwAction = NsfwAction.DELETE,
        )
    }
}

/** One anonymized training example (exported as a JSONL line). */
data class TrainingExample(
    val id: Long,
    val text: String,
    /** Rule category, e.g. `scam`, `spam`. */
    val category: String,
    val verdict: TrainingVerdict,
    /** The day it was stored: unix seconds at 00:00 UTC (never the exact time). */
    val createdAt: Long,
)

private fun corrupt(column: String, value: Any?) = CorruptRowException("$column: $value")

/** Threshold order and timeout range; the same rules as the table's CHECK constraints. */
private fun validateSettings(s: ScanSettings) {
    val (log, delete, punish) = Triple(s.logThreshold, s.deleteThreshold, s.punishThreshold)
    require(log in 1..delete && delete <= punish && punish <= 100) {
        "thresholds must satisfy 1 <= log <= delete <= punish <= 100 (got $log/$delete/$punish)"
    }
    require(s.timeoutSecs in TIMEOUT_SECS_RANGE) {
        "timeout_secs must be in ${TIMEOUT_SECS_RANGE.first}..=${TIMEOUT_SECS_RANGE.last} (got ${s.timeoutSecs})"
    }
}

private fun Char.isLowerAscii() = this in 'a'..'z'

private fun Char.isDigitAscii() = this in '0'..'9'

/** Lowercase ASCII registrable domain: letters, digits, `-` and `.`, at most 253 chars. */
private fun validateDomain(domain: String) {
    val ok = domain.length <= 253 &&
        '.' in domain &&
        !domain.startsWith('.') &&
        !domain.endsWith('.') &&
        domain.all { it.isLowerAscii() || it.isDigitAscii() || it == '-' || it == '.' }
    require(ok) { "not a normalized domain: \"$domain\"" }
}

/** `[a-z0-9_-]{1,32}`. */
private fun validateCategory(category: String) {
    val ok = category.length in 1..CATEGORY_MAX &&
        category.all { it.isLowerAscii() || it.isDigitAscii() || it == '_' || it == '-' }
    require(ok) { "bad training category: \"$category\"" }
}

/** At most [max] Unicode scalar values (SQLite's `length(text)` counts them, as Rust's `chars().take`). */
private fun truncateScalars(text: String, max: Int): String =
    if (text.codePointCount(0, text.length) <= max) text else text.substring(0, text.offsetByCodePoints(0, max))

/**
 * Scanner settings, lists, training examples and the punishment-history queries the scanner needs
 * (Rust `db/scan.rs`; tables from `migrations/0002_scanner.sql`). Invalid input raises
 * [IllegalArgumentException] (Rust `DbError::Invalid`).
 */
class ScanRepo(private val db: Db) {
    private val log = LoggerFactory.getLogger(ScanRepo::class.java)

    /** Missing row => [ScanSettings.defaults]; writes nothing. */
    fun scanSettings(guild: Long): ScanSettings {
        val row = db.read { c ->
            c.queryOne(
                """SELECT enabled, log_threshold, delete_threshold, punish_threshold, punish_action,
                          timeout_secs, hacked_action, mod_role_id, allow_invites, channel_mode,
                          actions_enabled, nsfw_action
                     FROM scan_settings WHERE guild_id = ?""",
                guild,
            ) { rs ->
                ScanSettings(
                    guildId = guild,
                    enabled = rs.getLong(1) != 0L,
                    logThreshold = threshold(rs.getLong(2), "scan_settings.log_threshold"),
                    deleteThreshold = threshold(rs.getLong(3), "scan_settings.delete_threshold"),
                    punishThreshold = threshold(rs.getLong(4), "scan_settings.punish_threshold"),
                    punishAction = rs.getString(5).let {
                        PunishAction.parse(it) ?: throw corrupt("scan_settings.punish_action", it)
                    },
                    timeoutSecs = rs.getLong(6).let {
                        if (it !in 0..UINT_MAX || it > Int.MAX_VALUE) throw corrupt("scan_settings.timeout_secs", it)
                        it.toInt()
                    },
                    hackedAction = rs.getString(7).let {
                        HackedAction.parse(it) ?: throw corrupt("scan_settings.hacked_action", it)
                    },
                    modRoleId = rs.longOrNull(8)?.let { idFromDb(it, "scan_settings.mod_role_id") },
                    allowInvites = rs.getLong(9) != 0L,
                    channelMode = rs.getString(10).let {
                        ChannelMode.parse(it) ?: throw corrupt("scan_settings.channel_mode", it)
                    },
                    actionsEnabled = rs.getLong(11) != 0L,
                    nsfwAction = rs.getString(12).let {
                        NsfwAction.parse(it) ?: throw corrupt("scan_settings.nsfw_action", it)
                    },
                )
            }
        }
        return row ?: ScanSettings.defaults(guild)
    }

    /** Validates (threshold order, timeout range) and upserts; [IllegalArgumentException] on bad input. */
    fun updateScanSettings(s: ScanSettings) {
        db.tx { updateScanSettings(it, s) }
    }

    /** [updateScanSettings] in the caller's transaction (the settings registry applies several changes in one). */
    internal fun updateScanSettings(c: Connection, s: ScanSettings) {
        validateSettings(s)
        c.execute(
            """INSERT INTO scan_settings
                 (guild_id, enabled, log_threshold, delete_threshold, punish_threshold,
                  punish_action, timeout_secs, hacked_action, mod_role_id, allow_invites,
                  channel_mode, actions_enabled, nsfw_action, updated_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT(guild_id) DO UPDATE SET
                 enabled = excluded.enabled,
                 log_threshold = excluded.log_threshold,
                 delete_threshold = excluded.delete_threshold,
                 punish_threshold = excluded.punish_threshold,
                 punish_action = excluded.punish_action,
                 timeout_secs = excluded.timeout_secs,
                 hacked_action = excluded.hacked_action,
                 mod_role_id = excluded.mod_role_id,
                 allow_invites = excluded.allow_invites,
                 channel_mode = excluded.channel_mode,
                 actions_enabled = excluded.actions_enabled,
                 nsfw_action = excluded.nsfw_action,
                 updated_at = excluded.updated_at""",
            s.guildId, s.enabled.toInt(), s.logThreshold, s.deleteThreshold, s.punishThreshold,
            s.punishAction.wire, s.timeoutSecs, s.hackedAction.wire, s.modRoleId, s.allowInvites.toInt(),
            s.channelMode.wire, s.actionsEnabled.toInt(), s.nsfwAction.wire, nowUnix(),
        )
    }

    /** `null` removes the channel's rule. */
    fun setChannelRule(guild: Long, channel: Long, rule: ChannelRule?) {
        db.tx { c ->
            if (rule != null) {
                c.execute(
                    """INSERT INTO scan_channels (guild_id, channel_id, rule) VALUES (?, ?, ?)
                       ON CONFLICT(guild_id, channel_id) DO UPDATE SET rule = excluded.rule""",
                    guild, channel, rule.wire,
                )
            } else {
                c.execute("DELETE FROM scan_channels WHERE guild_id = ? AND channel_id = ?", guild, channel)
            }
        }
    }

    /** Ordered by channel id. One bad row must not break the guild's whole configuration: it is skipped (logged). */
    fun channelRules(guild: Long): List<Pair<Long, ChannelRule>> {
        val rows = db.read { c ->
            c.queryList(
                "SELECT channel_id, rule FROM scan_channels WHERE guild_id = ? ORDER BY channel_id",
                guild,
            ) { it.getLong(1) to it.getString(2) }
        }
        return rows.mapNotNull { (channel, rule) ->
            try {
                val id = idFromDb(channel, "scan_channels.channel_id")
                id to (ChannelRule.parse(rule) ?: throw corrupt("scan_channels.rule", rule))
            } catch (e: CorruptRowException) {
                log.warn("skipping invalid scan_channels row guild={} error={}", guild, e.message)
                null
            }
        }
    }

    fun setExemptRole(guild: Long, role: Long, exempt: Boolean) {
        db.tx { c ->
            if (exempt) {
                c.execute(
                    """INSERT INTO scan_exempt_roles (guild_id, role_id) VALUES (?, ?)
                       ON CONFLICT(guild_id, role_id) DO NOTHING""",
                    guild, role,
                )
            } else {
                c.execute("DELETE FROM scan_exempt_roles WHERE guild_id = ? AND role_id = ?", guild, role)
            }
        }
    }

    /** Ordered by role id; a bad row is skipped (logged). */
    fun exemptRoles(guild: Long): List<Long> {
        val rows = db.read { c ->
            c.queryList("SELECT role_id FROM scan_exempt_roles WHERE guild_id = ? ORDER BY role_id", guild) {
                it.getLong(1)
            }
        }
        return rows.mapNotNull {
            try {
                idFromDb(it, "scan_exempt_roles.role_id")
            } catch (e: CorruptRowException) {
                log.warn("skipping invalid scan_exempt_roles row guild={} error={}", guild, e.message)
                null
            }
        }
    }

    /**
     * [domain] is an already normalized registrable domain; `null` unlists it. Listing rejects anything but
     * lowercase ASCII `[a-z0-9.-]` with a dot, at most 253 chars ([IllegalArgumentException]); unlisting
     * accepts any string so a bad row can always be removed.
     */
    fun setDomain(guild: Long, domain: String, list: DomainList?) {
        if (list != null) validateDomain(domain)
        db.tx { c ->
            if (list != null) {
                c.execute(
                    """INSERT INTO scan_domains (guild_id, domain, list) VALUES (?, ?, ?)
                       ON CONFLICT(guild_id, domain) DO UPDATE SET list = excluded.list""",
                    guild, domain, list.wire,
                )
            } else {
                c.execute("DELETE FROM scan_domains WHERE guild_id = ? AND domain = ?", guild, domain)
            }
        }
    }

    /** `(allow, block)`. */
    fun domains(guild: Long): Pair<Set<String>, Set<String>> {
        val rows = db.read { c ->
            c.queryList("SELECT domain, list FROM scan_domains WHERE guild_id = ?", guild) {
                it.getString(1) to it.getString(2)
            }
        }
        val allow = HashSet<String>()
        val block = HashSet<String>()
        for ((domain, list) in rows) {
            when (DomainList.parse(list)) {
                DomainList.ALLOW -> allow += domain
                DomainList.BLOCK -> block += domain
                null -> log.warn("skipping invalid scan_domains row guild={} list={}", guild, list)
            }
        }
        return allow to block
    }

    /**
     * Stores an already anonymised training example ([AnonymizedText] only comes from `Anon.anonymize`, ruling
     * R3-7; Rust anonymised inside this call) truncated to [TRAINING_TEXT_MAX] scalar values, stamped with the day only. Returns the row id.
     * [IllegalArgumentException] if [category] is not `[a-z0-9_-]{1,32}`.
     */
    fun insertTrainingExample(anonymizedText: AnonymizedText, category: String, verdict: TrainingVerdict): Long {
        validateCategory(category)
        val text = truncateScalars(anonymizedText.value, TRAINING_TEXT_MAX)
        return db.tx { c ->
            c.execute(
                "INSERT INTO training_examples (text, category, verdict, created_at) VALUES (?, ?, ?, ?)",
                text, category, verdict.wire, dayStart(nowUnix()),
            )
            c.lastInsertRowid()
        }
    }

    /** Returns every example and deletes them in the same transaction (tests; the CLI uses [exportTrainingExamplesWith]). */
    internal fun exportTrainingExamples(): List<TrainingExample> = exportTrainingExamplesWith { }

    /**
     * Like [exportTrainingExamples], but hands the rows to [write] before deleting them, inside one write
     * transaction: rows are deleted only if [write] returns (the export file is written and fsynced), and a row
     * inserted concurrently is never deleted unexported (ids above the last exported one stay). [write] runs
     * synchronously (offline CLI use only); whatever it throws propagates and the rows stay.
     */
    fun exportTrainingExamplesWith(write: (List<TrainingExample>) -> Unit): List<TrainingExample> = db.tx { c ->
        val examples = c.queryList(
            "SELECT id, text, category, verdict, created_at FROM training_examples ORDER BY id",
        ) { rs ->
            val verdict = rs.getString(4)
            TrainingExample(
                id = rs.getLong(1),
                text = rs.getString(2),
                category = rs.getString(3),
                verdict = TrainingVerdict.parse(verdict) ?: throw corrupt("training_examples.verdict", verdict),
                createdAt = rs.getLong(5),
            )
        }
        write(examples)
        examples.lastOrNull()?.let { c.execute("DELETE FROM training_examples WHERE id <= ?", it.id) }
        examples
    }

    /**
     * Ban, kick and timeout `mod_actions` plus warnings for [user] in [guild] within the retention window.
     * `warn` mod actions are not counted: `/warn` also writes the `warnings` row, which is.
     */
    fun recentPunishments(guild: Long, user: Long, now: Long): Int {
        val cutoff = now.saturatingSub(PUNISHMENT_RETENTION_SECS)
        val count = db.read { c ->
            c.queryOne(
                """SELECT
                     (SELECT COUNT(*) FROM mod_actions
                       WHERE guild_id = ?1 AND target_id = ?2 AND created_at >= ?3
                         AND action IN ('ban', 'kick', 'timeout'))
                   + (SELECT COUNT(*) FROM warnings
                       WHERE guild_id = ?1 AND user_id = ?2 AND created_at >= ?3)""",
                guild, user, cutoff,
            ) { it.getLong(1) }!!
        }
        return count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * "Not scam" on a scanner card: deletes the scanner-made `mod_actions` row the card stands for, so a false
     * positive does not count as punishment history. That is the row with moderator [bot], the card's [target]
     * and [kind], whose `created_at` is closest to the card's time [around] and at most [windowSecs] away from
     * it. Returns whether a row was deleted.
     */
    fun deleteScannerAction(
        guild: Long,
        bot: Long,
        target: Long,
        kind: ModActionKind,
        around: Long,
        windowSecs: Long,
    ): Boolean = db.tx { c ->
        c.execute(
            """DELETE FROM mod_actions WHERE id = (
                 SELECT id FROM mod_actions
                  WHERE guild_id = ?1 AND moderator_id = ?2 AND target_id = ?3 AND action = ?4
                    AND created_at BETWEEN ?5 - ?6 AND ?5 + ?6
                  ORDER BY ABS(created_at - ?5), id DESC
                  LIMIT 1)""",
            guild, bot, target, kind.wire, around, windowSecs.coerceAtLeast(0),
        ) > 0
    }

    private companion object {
        const val UINT_MAX = 4_294_967_295L

        fun threshold(v: Long, column: String): Int {
            if (v !in 0..255) throw corrupt(column, v)
            return v.toInt()
        }

        fun Boolean.toInt() = if (this) 1 else 0
    }
}
