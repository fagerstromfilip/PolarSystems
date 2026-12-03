package net.polarsystems.manager.db

import net.polarsystems.manager.config.MANAGER_TUNING
import net.polarsystems.db.Db
import net.polarsystems.proto.DiscordId
import net.polarsystems.proto.FieldError
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Identity
import net.polarsystems.proto.LinkCodeStr
import net.polarsystems.proto.MinecraftUuid
import net.polarsystems.proto.ModAction
import net.polarsystems.proto.Origin
import net.polarsystems.proto.SteamId
import java.nio.file.Path
import java.security.SecureRandom
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

// SQLite (Rust `db.rs`): identities and links, moderation history, link codes, ranks, audit log. Every function takes
// `now` (unix seconds) so tests control time. Calls block (JDBC); the hub runs them on the IO dispatcher.

/** Moderation history and the audit log are kept this long (PolarBot's retention). */
val RETENTION_SECS: Long get() = MANAGER_TUNING["retention.days"] * 24 * 3600

/** A link code is valid this long. */
val LINK_CODE_TTL_SECS: Long get() = MANAGER_TUNING["links.code_ttl_secs"]

/** Debug-mode entries (action `debug_*`) are kept this long and at most this many. */
const val DEBUG_SECS = 24 * 3600L
const val DEBUG_MAX_ROWS = 100_000

class DbException(message: String) : Exception(message)

/** One platform account. */
sealed class Account(val platform: String, val id: String) {
    class Discord(val discord: DiscordId) : Account("discord", discord.value)
    class Minecraft(val uuid: MinecraftUuid) : Account("minecraft", uuid.value)
    class Steam(val steam: SteamId) : Account("steam", steam.value)

    override fun equals(other: Any?) = other is Account && other.platform == platform && other.id == id
    override fun hashCode() = platform.hashCode() * 31 + id.hashCode()
    override fun toString() = "$platform:$id"

    fun intoIdentity(): Identity = when (this) {
        is Discord -> Identity(discord = discord)
        is Minecraft -> Identity(minecraft = uuid)
        is Steam -> Identity(steam = steam)
    }

    fun addTo(i: Identity): Identity = when (this) {
        is Discord -> i.copy(discord = discord)
        is Minecraft -> i.copy(minecraft = uuid)
        is Steam -> i.copy(steam = steam)
    }

    companion object {
        fun parse(platform: String, account: String): Account? = try {
            when (platform) {
                "discord" -> Discord(DiscordId(account))
                "minecraft" -> Minecraft(MinecraftUuid(account))
                "steam" -> Steam(SteamId(account))
                else -> null
            }
        } catch (_: FieldError) {
            null
        }

        /** The accounts of [identity], Discord first. */
        fun all(identity: Identity): List<Account> =
            listOfNotNull(identity.discord?.let(::Discord), identity.minecraft?.let(::Minecraft), identity.steam?.let(::Steam))

        /** The account an action on [identity] is recorded against (Discord first). */
        fun primary(identity: Identity): Account? = all(identity).firstOrNull()
    }
}

/** A moderation action to store. */
data class NewModeration(
    val target: Identity,
    val action: ModAction,
    val reason: String,
    val durationSecs: ULong?,
    val issuerName: String,
    val issuer: Account?,
    val origin: Origin,
    val client: String,
    val game: GameId?,
)

data class ModRecord(val caseId: Long, val action: ModAction, val reason: String, val expiresAt: Long?, val origin: String, val createdAt: Long)

/** A stored link: the account and when it was linked. */
data class LinkRow(val account: Account, val linkedAt: Long)

data class Linked(val identity: Identity, val account: Account, val game: String, val client: String)

enum class LinkError(val message: String) {
    UNKNOWN("unknown link code"),
    EXPIRED("this link code has expired; ask for a new one in game"),
    ALREADY_LINKED("one of these accounts is already linked to another account; unlink it first"),
}

data class PurgeStats(val moderation: Int = 0, val linkCodes: Int = 0, val audit: Int = 0, val identities: Int = 0)

/** SQL condition: the moderation row is still in force at `?` (now). */
private const val ACTIVE =
    "revoked_at IS NULL AND (action = 'ban' OR (action IN ('tempban', 'mute') AND (expires_at IS NULL OR expires_at > ?)))"

private fun PreparedStatement.bind(args: Array<out Any?>) = args.forEachIndexed { i, a ->
    when (a) {
        null -> setNull(i + 1, Types.NULL)
        is Long -> setLong(i + 1, a)
        is Int -> setLong(i + 1, a.toLong())
        is String -> setString(i + 1, a)
        else -> throw IllegalArgumentException("unsupported SQL argument ${a::class}")
    }
}

private fun Connection.exec(sql: String, vararg args: Any?): Int = prepareStatement(sql).use { it.bind(args); it.executeUpdate() }

private fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { st -> st.bind(args); st.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } } }

private fun Connection.insertId(sql: String, vararg args: Any?): Long {
    exec(sql, *args)
    return query("SELECT last_insert_rowid()") { it.getLong(1) }.single()
}

private fun ResultSet.longOrNull(col: String): Long? = getLong(col).takeUnless { wasNull() }

private fun accountOf(platform: String, account: String): Account = Account.parse(platform, account) ?: throw DbException("corrupt row: invalid account in links")

class Store(private val db: Db) : AutoCloseable {
    private val rng = SecureRandom()

    override fun close() = db.close()

    private fun identityId(c: Connection, a: Account): Long? =
        c.query("SELECT identity_id FROM links WHERE platform = ? AND account = ?", a.platform, a.id) { it.getLong(1) }.firstOrNull()

    /** The identity id of [account], creating identity and link if needed; updates the stored display name when given. */
    private fun ensureIn(c: Connection, account: Account, name: String?, now: Long): Long {
        identityId(c, account)?.let { id ->
            if (name != null) c.exec("UPDATE links SET name = ? WHERE platform = ? AND account = ?", name, account.platform, account.id)
            return id
        }
        val id = c.insertId("INSERT INTO identities (created_at) VALUES (?)", now)
        c.exec("INSERT INTO links (platform, account, identity_id, name, linked_at) VALUES (?, ?, ?, ?, ?)", account.platform, account.id, id, name, now)
        return id
    }

    /** Records that [account] exists (player join etc.), keeping its display name current. */
    fun ensureAccount(account: Account, name: String?, now: Long): Long = db.tx { ensureIn(it, account, name, now) }

    private fun identityIn(c: Connection, identityId: Long): Identity =
        c.query("SELECT platform, account FROM links WHERE identity_id = ?", identityId) { accountOf(it.getString(1), it.getString(2)) }
            .fold(Identity()) { i, a -> a.addTo(i) }

    /** Every account linked with [account] (just [account] when it is not linked). */
    fun expand(account: Account): Identity = db.read { c ->
        identityId(c, account)?.let { account.addTo(identityIn(c, it)) } ?: account.intoIdentity()
    }

    /** Stores a moderation action once, against the target's person. Returns the case id and the target's full identity. */
    fun recordModeration(m: NewModeration, now: Long): Pair<Long, Identity> {
        val primary = Account.primary(m.target) ?: throw DbException("invalid: empty target")
        val duration = m.durationSecs?.let { if (it > Long.MAX_VALUE.toULong()) throw DbException("invalid: duration") else it.toLong() }
        val (caseId, stored) = db.tx { c ->
            val identityId = ensureIn(c, primary, null, now)
            val expires = duration?.let { d -> if (now > Long.MAX_VALUE - d) Long.MAX_VALUE else now + d }
            val case = c.insertId(
                "INSERT INTO moderation (identity_id, target_platform, target_account, action, reason, duration_secs, expires_at, " +
                    "issuer_name, issuer_platform, issuer_account, origin, client, game, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                identityId, primary.platform, primary.id, m.action.wire, m.reason, duration, expires, m.issuerName,
                m.issuer?.platform, m.issuer?.id, m.origin.wire, m.client, m.game?.value, now,
            )
            case to identityIn(c, identityId)
        }
        return caseId to Account.all(m.target).fold(stored) { i, a -> a.addTo(i) }
    }

    private fun modRecord(rs: ResultSet) = ModRecord(
        rs.getLong("id"),
        ModAction.parse(rs.getString("action")) ?: throw DbException("corrupt row: moderation action"),
        rs.getString("reason"), rs.longOrNull("expires_at"), rs.getString("origin"), rs.getLong("created_at"),
    )

    /** Moderation history of [account]'s person plus rows naming [account] itself. */
    fun history(account: Account): List<ModRecord> = db.read { c ->
        c.query(
            "SELECT * FROM moderation WHERE identity_id = (SELECT identity_id FROM links WHERE platform = ? AND account = ?) " +
                "OR (target_platform = ? AND target_account = ?) ORDER BY id",
            account.platform, account.id, account.platform, account.id, map = ::modRecord,
        )
    }

    /** Bans, tempbans and mutes in force for [account] (or its person) at [now]. */
    fun activeSanctions(account: Account, now: Long): List<ModRecord> = db.read { c ->
        c.query(
            "SELECT * FROM moderation WHERE (identity_id = (SELECT identity_id FROM links WHERE platform = ? AND account = ?) " +
                "OR (target_platform = ? AND target_account = ?)) AND $ACTIVE ORDER BY id",
            account.platform, account.id, account.platform, account.id, now, map = ::modRecord,
        )
    }

    /** Lifts the sanctions of [actions] in force at [now] for every account of the target's person. Returns (lifted, identity). */
    fun revoke(target: Identity, actions: List<ModAction>, now: Long): Pair<Int, Identity> {
        val primary = Account.primary(target) ?: throw DbException("invalid: empty target")
        val identity = Account.all(target).fold(expand(primary)) { i, a -> a.addTo(i) }
        val lifted = db.tx { c ->
            var n = 0
            for (account in Account.all(identity)) {
                for (action in actions) {
                    n += c.exec(
                        "UPDATE moderation SET revoked_at = ? WHERE action = ? AND (identity_id = (SELECT identity_id FROM links WHERE " +
                            "platform = ? AND account = ?) OR (target_platform = ? AND target_account = ?)) AND $ACTIVE",
                        now, action.wire, account.platform, account.id, account.platform, account.id, now,
                    )
                }
            }
            n
        }
        return lifted to identity
    }

    /** A fresh 10-digit code for a game account, replacing its previous one. */
    fun createLinkCode(account: Account, name: String, game: GameId, client: String, now: Long): LinkCodeStr {
        if (account is Account.Discord) throw DbException("invalid: link codes are for game accounts")
        return db.tx { c ->
            c.exec("DELETE FROM link_codes WHERE expires_at <= ? OR (platform = ? AND account = ?)", now, account.platform, account.id)
            repeat(16) {
                val code = randomCode()
                val inserted = c.exec(
                    "INSERT OR IGNORE INTO link_codes (code, platform, account, name, game, client, expires_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    code.value, account.platform, account.id, name, game.value, client, now + LINK_CODE_TTL_SECS,
                )
                if (inserted == 1) return@tx code
            }
            throw DbException("invalid: no free link code")
        }
    }

    /** Uniform over 0000000000..=9999999999 (rejection sampling on 63 bits). */
    private fun randomCode(): LinkCodeStr {
        val limit = Long.MAX_VALUE - Long.MAX_VALUE % 10_000_000_000L
        while (true) {
            val v = rng.nextLong() and Long.MAX_VALUE
            if (v < limit) return LinkCodeStr(String.format("%010d", v % 10_000_000_000L))
        }
    }

    /** Consumes [code] (single use, also when it fails) and links its game account to the Discord user; history moves along. */
    fun confirmLink(code: LinkCodeStr, discord: DiscordId, discordName: String, now: Long): Result<Linked> = db.tx { c ->
        data class Row(val platform: String, val account: String, val name: String?, val game: String, val client: String, val expires: Long)
        val row = c.query("SELECT platform, account, name, game, client, expires_at FROM link_codes WHERE code = ?", code.value) {
            Row(it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getLong(6))
        }.firstOrNull() ?: return@tx Result.failure(LinkFailure(LinkError.UNKNOWN))
        c.exec("DELETE FROM link_codes WHERE code = ?", code.value)
        if (row.expires <= now) return@tx Result.failure(LinkFailure(LinkError.EXPIRED))
        val gameAccount = accountOf(row.platform, row.account)
        val dId = ensureIn(c, Account.Discord(discord), discordName, now)
        val gId = ensureIn(c, gameAccount, row.name, now)
        if (dId != gId) {
            // The game account's person must not overlap the Discord user's person on any platform.
            val overlap = c.query(
                "SELECT COUNT(*) FROM links g JOIN links d ON d.platform = g.platform WHERE g.identity_id = ? AND d.identity_id = ?", gId, dId,
            ) { it.getLong(1) }.single()
            if (overlap > 0) return@tx Result.failure(LinkFailure(LinkError.ALREADY_LINKED))
            c.exec("UPDATE links SET identity_id = ?, linked_at = ? WHERE identity_id = ?", dId, now, gId)
            c.exec("UPDATE moderation SET identity_id = ? WHERE identity_id = ?", dId, gId)
            c.exec("DELETE FROM identities WHERE id = ?", gId)
        }
        Result.success(Linked(identityIn(c, dId), gameAccount, row.game, row.client))
    }

    class LinkFailure(val error: LinkError) : Exception(error.message)

    /** Removes [account] from its person; ranks go with a Discord account; an empty person is deleted. Returns whether it was linked. */
    fun unlink(account: Account): Boolean = db.tx { c ->
        val id = identityId(c, account) ?: return@tx false
        c.exec("DELETE FROM links WHERE platform = ? AND account = ?", account.platform, account.id)
        if (account is Account.Discord) c.exec("DELETE FROM ranks WHERE identity_id = ?", id)
        c.exec("DELETE FROM identities WHERE id = ? AND NOT EXISTS (SELECT 1 FROM links WHERE identity_id = ?)", id, id)
        true
    }

    enum class RemoveResult { REMOVED, NOT_FOUND, SANCTIONED }

    /**
     * Removes exactly one game account from the person of [owner] (never the Discord account itself, never another
     * person's account) and audit-logs it in the same transaction. Refused ([RemoveResult.SANCTIONED]) while a ban,
     * tempban or mute is in force for that person or that account: unlinking must not lift a sanction.
     */
    fun removeLink(owner: Account.Discord, account: Account, client: String, origin: Origin, now: Long): RemoveResult {
        if (account is Account.Discord) throw DbException("invalid: only game accounts can be removed")
        return db.tx { c ->
            val id = identityId(c, owner) ?: return@tx RemoveResult.NOT_FOUND
            val linked = c.query("SELECT 1 FROM links WHERE platform = ? AND account = ? AND identity_id = ?", account.platform, account.id, id) { 1 }
            if (linked.isEmpty()) return@tx RemoveResult.NOT_FOUND
            val active = c.query(
                "SELECT COUNT(*) FROM moderation WHERE (identity_id = ? OR (target_platform = ? AND target_account = ?)) AND $ACTIVE",
                id, account.platform, account.id, now,
            ) { it.getLong(1) }.single()
            if (active > 0) return@tx RemoveResult.SANCTIONED
            c.exec("DELETE FROM links WHERE platform = ? AND account = ? AND identity_id = ?", account.platform, account.id, id)
            c.exec(
                "INSERT INTO audit_log (at, client, origin, action, game, detail) VALUES (?, ?, ?, ?, ?, ?)",
                now, client, origin.wire, "link_remove", null, "$owner removed $account",
            )
            RemoveResult.REMOVED
        }
    }

    /** The game accounts linked to the person of [owner] (not the Discord account), by platform then account. */
    fun linksOf(owner: Account.Discord): List<LinkRow> = db.read { c ->
        c.query(
            "SELECT platform, account, linked_at FROM links WHERE platform != 'discord' AND identity_id = " +
                "(SELECT identity_id FROM links WHERE platform = 'discord' AND account = ?) ORDER BY platform, account",
            owner.id,
        ) { LinkRow(accountOf(it.getString(1), it.getString(2)), it.getLong(3)) }
    }

    /** Replaces the ranks of a Discord user's person. */
    fun setRanks(discord: DiscordId, ranks: List<String>, source: String, now: Long): Identity = db.tx { c ->
        val id = ensureIn(c, Account.Discord(discord), null, now)
        c.exec("DELETE FROM ranks WHERE identity_id = ? AND (source = ? OR source = '')", id, source) // '' = copied by migration 0002; nobody else could ever clear them
        for (rank in ranks.toSortedSet()) c.exec("INSERT INTO ranks (identity_id, rank, source) VALUES (?, ?, ?)", id, rank, source)
        identityIn(c, id)
    }

    fun rankSources(prefix: String): List<String> = db.read { c ->
        c.query("SELECT DISTINCT source FROM ranks WHERE source LIKE ? ESCAPE '\\'", prefix.replace("%", "\\%").replace("_", "\\_") + "%") { it.getString(1) }
    }

    /** Deletes every rank sent by [source] (a removed link); returns the Discord users who had one. */
    fun dropRankSource(source: String): List<DiscordId> = db.tx { c ->
        val users = c.query(
            "SELECT DISTINCT l.account FROM links l JOIN ranks r ON r.identity_id = l.identity_id WHERE l.platform = 'discord' AND r.source = ?", source,
        ) { DiscordId(it.getString(1)) }
        c.exec("DELETE FROM ranks WHERE source = ?", source)
        users
    }

    fun ranks(account: Account): List<String> = db.read { c ->
        c.query(
            "SELECT DISTINCT r.rank FROM ranks r JOIN links l ON l.identity_id = r.identity_id WHERE l.platform = ? AND l.account = ? ORDER BY r.rank",
            account.platform, account.id,
        ) { it.getString(1) }
    }

    /** The display name stored for [account] (the name it last joined or linked with). */
    fun linkName(account: Account): String? = db.read { c ->
        c.query("SELECT name FROM links WHERE platform = ? AND account = ?", account.platform, account.id) { it.getString(1) }.firstOrNull()
    }

    /** Ranks the owner gave [player] (a Minecraft name, any case) on [game] with `polarmanager server admin`; they need no Discord link. */
    fun serverRanks(game: String, player: String): List<String> = db.read { c ->
        c.query("SELECT rank FROM server_ranks WHERE game = ? AND player = ? ORDER BY rank", game, player) { it.getString(1) }
    }

    fun serverRankList(game: String): List<Pair<String, String>> = db.read { c ->
        c.query("SELECT player, rank FROM server_ranks WHERE game = ? ORDER BY player, rank", game) { it.getString(1) to it.getString(2) }
    }

    fun addServerRank(game: String, player: String, rank: String) {
        db.tx { c -> c.exec("INSERT OR IGNORE INTO server_ranks (game, player, rank) VALUES (?, ?, ?)", game, player, rank) }
    }

    /** Removes [rank] (or every rank when null) of [player] on [game]; whether anything was removed. */
    fun removeServerRank(game: String, player: String, rank: String?): Boolean = db.tx { c ->
        (if (rank == null) c.exec("DELETE FROM server_ranks WHERE game = ? AND player = ?", game, player)
        else c.exec("DELETE FROM server_ranks WHERE game = ? AND player = ? AND rank = ?", game, player, rank)) > 0
    }

    /** Steam ids linked to a Discord account (PolarScript's "verified" list). */
    fun verifiedSteamIds(): List<String> = db.read { c ->
        c.query(
            "SELECT s.account FROM links s JOIN links d ON d.identity_id = s.identity_id AND d.platform = 'discord' WHERE s.platform = 'steam' ORDER BY s.account",
        ) { it.getString(1) }
    }

    /** Steam ids whose person holds any of [ranks] (PolarScript's admin list). */
    fun steamIdsWithRanks(ranks: List<String>): List<String> = db.read { c ->
        ranks.flatMap { rank ->
            c.query("SELECT l.account FROM links l JOIN ranks r ON r.identity_id = l.identity_id WHERE l.platform = 'steam' AND r.rank = ?", rank) { it.getString(1) }
        }.toSortedSet().toList()
    }

    /** Appends to the audit log (console commands, server control). */
    fun audit(client: String, origin: Origin, action: String, game: GameId?, detail: String, now: Long) {
        db.tx { c -> c.exec("INSERT INTO audit_log (at, client, origin, action, game, detail) VALUES (?, ?, ?, ?, ?, ?)", now, client, origin.wire, action, game?.value, detail) }
    }

    /** Whether the last admin start/stop/restart of [game] in the audit log wanted it running (`null`: no such entry). */
    fun lastServerControl(game: GameId): Boolean? = db.read { c ->
        c.query(
            "SELECT detail FROM audit_log WHERE action = 'server_control' AND game = ? AND detail IN ('start', 'stop', 'restart') ORDER BY at DESC, id DESC LIMIT 1",
            game.value,
        ) { it.getString(1) }.firstOrNull()?.let { it != "stop" }
    }

    class AuditRow(val at: Long, val client: String, val origin: String, val action: String, val game: String?, val detail: String, val id: Long = 0)

    /** `polarmanager log`: the newest [limit] entries since [since] (unix seconds), optionally of one [client]. */
    fun auditList(since: Long, client: String?, limit: Int): List<AuditRow> = db.read { c ->
        c.query(
            "SELECT at, client, origin, action, game, detail FROM audit_log WHERE at >= ? AND (? IS NULL OR client = ?) ORDER BY at DESC, id DESC LIMIT ?",
            since, client, client, limit,
        ) { AuditRow(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getString(6)) }
    }

    /** Entries after [afterId] (oldest first) for `polarmanager log --follow`; [AuditRow.id] is set. */
    fun auditAfter(afterId: Long, client: String?, limit: Int): List<AuditRow> = db.read { c ->
        c.query(
            "SELECT at, client, origin, action, game, detail, id FROM audit_log WHERE id > ? AND (? IS NULL OR client = ?) ORDER BY id LIMIT ?",
            afterId, client, client, limit,
        ) { AuditRow(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5), it.getString(6), it.getLong(7)) }
    }

    fun auditMaxId(): Long = db.read { c -> c.query("SELECT COALESCE(MAX(id), 0) FROM audit_log") { it.getLong(1) }.single() }

    /** Debug entries live 24 hours and at most [DEBUG_MAX_ROWS] (the newest), so debug mode cannot fill the disk. Returns rows deleted. */
    fun purgeDebug(now: Long): Int = db.tx { c -> purgeDebugIn(c, now) }

    private fun purgeDebugIn(c: java.sql.Connection, now: Long): Int =
        c.exec("DELETE FROM audit_log WHERE action LIKE 'debug\\_%' ESCAPE '\\' AND at < ?", now - DEBUG_SECS) +
            c.exec("DELETE FROM audit_log WHERE action LIKE 'debug\\_%' ESCAPE '\\' AND id <= COALESCE((SELECT id FROM audit_log WHERE action LIKE 'debug\\_%' ESCAPE '\\' ORDER BY id DESC LIMIT 1 OFFSET ?), 0)", DEBUG_MAX_ROWS)

    fun auditCount(): Long = db.read { c -> c.query("SELECT COUNT(*) FROM audit_log") { it.getLong(1) }.single() }

    /** Retention: old moderation unless in force, expired link codes, old audit entries, persons without accounts. */
    fun purge(now: Long): PurgeStats = db.tx { c ->
        val cutoff = now - RETENTION_SECS
        PurgeStats(
            moderation = c.exec("DELETE FROM moderation WHERE created_at < ? AND NOT ($ACTIVE)", cutoff, now),
            linkCodes = c.exec("DELETE FROM link_codes WHERE expires_at <= ?", now),
            // Who did what (console, moderation, links, server admin, backups) keeps `[retention] days`; the high-volume rows (connections, requests, game events) follow `[events] days`.
            audit = c.exec("DELETE FROM audit_log WHERE at < ?", cutoff) +
                c.exec("DELETE FROM audit_log WHERE (action IN ('request', 'request_refused', 'client_connected', 'client_disconnected') OR action LIKE 'game\\_%' ESCAPE '\\') AND at < ?", now - MANAGER_TUNING["events.days"] * 24 * 3600) +
                c.exec("DELETE FROM audit_log WHERE action = 'chat' AND at < ?", now - MANAGER_TUNING["events.chat_days"] * 24 * 3600) +
                purgeDebugIn(c, now),
            identities = c.exec("DELETE FROM identities WHERE NOT EXISTS (SELECT 1 FROM links WHERE links.identity_id = identities.id)"),
        )
    }

    companion object {
        fun open(path: Path): Store = Store(Db.open(path, "PolarManager"))
    }
}
