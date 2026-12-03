package net.polarsystems.polarbot.raid

import net.polarsystems.polarbot.permissions.PingRoles
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.MessageEmbed
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.LocksRepo
import net.polarsystems.polarbot.db.OverwriteTarget
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.LOCK_BOT_PERMISSIONS
import net.polarsystems.polarbot.moderation.LOCK_PERMISSIONS
import net.polarsystems.polarbot.moderation.LockChannel
import net.polarsystems.polarbot.moderation.LockGateway
import net.polarsystems.polarbot.moderation.LockService
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.OverwriteGoneException
import net.polarsystems.polarbot.moderation.OverwriteState
import net.polarsystems.polarbot.moderation.RoleInfo
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.scanner.BOT
import net.polarsystems.polarbot.scanner.Card
import net.polarsystems.polarbot.scanner.FakeScanGateway
import net.polarsystems.polarbot.scanner.G
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.SharedThreatIndex
import java.nio.file.Path

const val LOG = 99L
const val MOD_ROLE = 100L
const val MOD_USER = 5L
const val PLAIN_USER = 6L
const val CH_A = 50L // no overwrite
const val CH_B = 51L // a custom @everyone overwrite
const val CH_C = 52L // locked by hand before the raid

private val B_ALLOW = Permission.getRaw(Permission.MESSAGE_ATTACH_FILES)
private val ALL_LOCKED = Permission.getRaw(LOCK_PERMISSIONS)

/** A fake Discord for locks: the overwrites of each channel change as the service puts and deletes them. */
class FakeLockGateway : LockGateway {
    class Chan(val overwrites: LinkedHashMap<Long, OverwriteState> = LinkedHashMap())

    val chans = LinkedHashMap<Long, Chan>()
    override val botUserId = BOT
    val calls = mutableListOf<String>()
    val audits = mutableListOf<String>()
    val failDelete = mutableSetOf<Pair<Long, Long>>()
    val posted = mutableListOf<Pair<Long, MessageEmbed>>()

    init {
        chans[CH_A] = Chan()
        chans[CH_B] = Chan(linkedMapOf(G to OverwriteState(G, OverwriteTarget.ROLE, B_ALLOW, 0)))
        chans[CH_C] = Chan()
    }

    fun everyone(ch: Long) = chans.getValue(ch).overwrites[G]
    fun lockedFor(ch: Long) = everyone(ch)?.let { it.deny and ALL_LOCKED == ALL_LOCKED } ?: false
    fun writes() = calls.count { it.startsWith("put") || it.startsWith("delete") }

    private fun snapshot(id: Long, c: Chan) = LockChannel(id, "c$id", LOCK_BOT_PERMISSIONS, c.overwrites.values.toList())

    override suspend fun roles() = mapOf(MOD_ROLE to RoleInfo(10, 0))
    override suspend fun channel(channelId: Long) = chans[channelId]?.let { snapshot(channelId, it) }
    override suspend fun lockableChannels() = chans.map { (id, c) -> snapshot(id, c) }
    override suspend fun memberCanView(channelId: Long, userId: Long) = chans.containsKey(channelId)
    override suspend fun freshOverwrites(channelId: Long): List<OverwriteState> =
        (chans[channelId] ?: throw OverwriteGoneException(channelGone = true)).overwrites.values.toList()

    override suspend fun putOverwrite(channelId: Long, overwrite: OverwriteState, auditReason: String) {
        calls += "put $channelId ${overwrite.targetId}"
        audits += auditReason
        chans.getValue(channelId).overwrites[overwrite.targetId] = overwrite
    }

    override suspend fun deleteOverwrite(channelId: Long, targetId: Long, auditReason: String) {
        calls += "delete $channelId $targetId"
        audits += auditReason
        if (channelId to targetId in failDelete) throw ModException.BotMissingPermission()
        chans[channelId]?.overwrites?.remove(targetId)
    }

    override suspend fun postModlog(channelId: Long, embed: MessageEmbed) {
        posted += channelId to embed
    }
}

/** One database, the fakes and a controllable clock; [service] can be built again over the same database (a restart). */
class RaidEnv(tmp: Path, logChannel: Long? = LOG, modRole: Long? = MOD_ROLE, permsMod: Boolean = true) {
    val tr: Translator = CommandDefs.translator
    val db: Db = openTempDb(tmp)
    var nowMs = 50_000_000_000L
    var nowSecs = 1_800_000_000L
    val lockGw = FakeLockGateway()
    val scanGw = FakeScanGateway()
    val roles = RolesRepo(db)
    val raids = RaidRepo(db)
    val locks = LocksRepo(db)
    val lockService = LockService(locks, roles)
    val scanner = ScannerService(db, SharedThreatIndex(), clock = { nowMs })
    var service: RaidService = newService()

    init {
        if (logChannel != null) GuildsRepo(db).setLogChannel(G, logChannel)
        if (permsMod) roles.setRoleLevel(G, MOD_ROLE, Level.MOD)
        if (modRole != null) {
            val repo = ScanRepo(db)
            repo.updateScanSettings(repo.scanSettings(G).copy(modRoleId = modRole))
        }
        scanGw.memberRoles[MOD_USER] = listOf(MOD_ROLE)
        scanGw.memberRoles[PLAIN_USER] = emptyList()
    }

    /** A new service on the same database with a fresh detector: what a restart gives. */
    fun newService(): RaidService =
        RaidService(raids, GuildsRepo(db), PingRoles(net.polarsystems.polarbot.db.RolesRepo(db), ScanRepo(db)), lockService, { lockGw }, scanGw, tr, RaidDetector { nowMs }, clock = { nowMs }, wallMs = { nowSecs * 1000 }).also { service = it }

    fun buttons() = RaidButtons(service, scanner, scanGw, roles, tr)

    /** [n] joins [gapMs] apart of long established accounts (or [young] ones, made a day ago). */
    suspend fun joins(n: Int, gapMs: Long = 100, young: Boolean = false) {
        repeat(n) {
            nowMs += gapMs
            service.onJoin(G, nowMs - if (young) 86_400_000L else 400L * 86_400_000L, nowMs)
        }
    }

    fun startedMs() = raids.state(G)!!.startedAt

    fun cards(): List<Card> = scanGw.posted.map { it.second }
}
