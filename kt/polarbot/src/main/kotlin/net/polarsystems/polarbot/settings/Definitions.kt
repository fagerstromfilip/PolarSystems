package net.polarsystems.polarbot.settings

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import net.polarsystems.polarbot.commands.checkRaidSettings
import net.polarsystems.polarbot.commands.checkTimeoutSecs
import net.polarsystems.polarbot.commands.configRequiredLevel
import net.polarsystems.polarbot.commands.levelFromChoice
import net.polarsystems.polarbot.commands.mergeThresholds
import net.polarsystems.polarbot.commands.parseLogLevel
import net.polarsystems.polarbot.commands.raidRequiredLevel
import net.polarsystems.polarbot.commands.rolemenuRequiredLevel
import net.polarsystems.polarbot.commands.scannerRequiredLevel
import net.polarsystems.polarbot.commands.setupRequiredLevel
import net.polarsystems.polarbot.commands.validatePermsRole
import net.polarsystems.polarbot.commands.validateScannerRole
import net.polarsystems.polarbot.commands.welcomeRequiredLevel
import net.polarsystems.polarbot.commands.checkRoleInGuild
import net.polarsystems.polarbot.db.ChannelMode
import net.polarsystems.polarbot.db.CustomPhrase
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.HackedAction
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.PunishAction
import net.polarsystems.polarbot.db.RAID_JOINS_RANGE
import net.polarsystems.polarbot.db.RAID_WINDOW_RANGE
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.RaidSettings
import net.polarsystems.polarbot.db.RoleMenu
import net.polarsystems.polarbot.db.RoleMenusRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.TIMEOUT_SECS_RANGE
import net.polarsystems.polarbot.db.WelcomeRepo
import net.polarsystems.polarbot.db.WelcomeSettings
import net.polarsystems.polarbot.db.checkedWelcomeMessage
import net.polarsystems.polarbot.logging.LOG_LEVEL_RANGE
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.fitUtf16
import net.polarsystems.polarbot.permissions.Level
import java.sql.Connection

// Every setting the dashboard knows. The level comes from the slash command's own function and the check from its own validator.

internal class Repos(db: Db) {
    val guilds = GuildsRepo(db)
    val roles = RolesRepo(db)
    val scan = ScanRepo(db)
    val raid = RaidRepo(db)
    val welcome = WelcomeRepo(db)
    val menus = RoleMenusRepo(db)
    val phrases = CustomPhrasesRepo(db)
}

/** The stored settings the registry can change. */
internal data class State(
    val cfg: GuildSettings,
    val scan: ScanSettings,
    val raid: RaidSettings,
    val welcome: WelcomeSettings,
    val roleLevels: Map<Long, Level>,
)

/** A server's settings being read or changed; [cur] starts as [orig]. */
internal class Draft(
    val guild: Long,
    val info: GuildInfo,
    val orig: State,
    val channelRules: Map<Long, String>,
    val exemptRoles: List<Long>,
    val allowDomains: Set<String>,
    val blockDomains: Set<String>,
    val phrases: List<CustomPhrase>,
    val menus: List<RoleMenu>,
) {
    var cur: State = orig
    val touched = HashSet<String>()
    var pendingLog: Long? = null
    var pendingDelete: Long? = null
    var pendingPunish: Long? = null

    fun cfg(f: GuildSettings.() -> GuildSettings) { cur = cur.copy(cfg = cur.cfg.f()) }
    fun scan(f: ScanSettings.() -> ScanSettings) { cur = cur.copy(scan = cur.scan.f()) }
    fun raid(f: RaidSettings.() -> RaidSettings) { cur = cur.copy(raid = cur.raid.f()) }
    fun welcome(f: WelcomeSettings.() -> WelcomeSettings) { cur = cur.copy(welcome = cur.welcome.f()) }

    /** Checks that need the whole batch (thresholds in order, a welcome message that has a channel); the errors by key. */
    fun finish(): Map<String, String> {
        val errors = LinkedHashMap<String, String>()
        val thresholdKeys = touched.filter { it.startsWith("scanner.threshold-") }
        if (thresholdKeys.isNotEmpty()) {
            try {
                val s = cur.scan
                val (l, dl, p) = mergeThresholds(Triple(s.logThreshold, s.deleteThreshold, s.punishThreshold), pendingLog, pendingDelete, pendingPunish)
                scan { copy(logThreshold = l, deleteThreshold = dl, punishThreshold = p) }
            } catch (e: ModException) {
                thresholdKeys.forEach { errors[it] = e.key }
            }
        }
        if ("welcome.enabled" in touched && cur.welcome.enabled) {
            val ch = cur.welcome.channelId
            if (ch == null || !info.canPost(guild, ch)) errors["welcome.enabled"] = "err-welcome-channel-no-access"
            else if (cur.welcome.message == null) errors["welcome.enabled"] = "err-welcome-message-missing"
        }
        return errors
    }

    /** Writes what differs from [orig] in the caller's transaction. */
    fun persist(r: Repos, c: Connection) {
        val o = orig
        val n = cur
        if (n.cfg.logChannelId != o.cfg.logChannelId) r.guilds.setLogChannel(c, guild, n.cfg.logChannelId)
        if (n.cfg.logLevel != o.cfg.logLevel) r.guilds.setLogLevel(c, guild, n.cfg.logLevel)
        if (n.cfg.announcementsChannelId != o.cfg.announcementsChannelId) r.guilds.setAnnouncementsChannel(c, guild, n.cfg.announcementsChannelId)
        if (n.cfg.weeklyReport != o.cfg.weeklyReport) r.guilds.setWeeklyReport(c, guild, n.cfg.weeklyReport)
        if (n.cfg.logEverything != o.cfg.logEverything) r.guilds.setLogEverything(c, guild, n.cfg.logEverything)
        if (n.scan != o.scan) r.scan.updateScanSettings(c, n.scan)
        if (n.raid != o.raid) {
            r.raid.updateSettings(
                c, guild, n.raid.joins.takeIf { it != o.raid.joins }, n.raid.windowSecs.takeIf { it != o.raid.windowSecs },
                n.raid.autoLock.takeIf { it != o.raid.autoLock },
            )
        }
        if (n.welcome != o.welcome) r.welcome.write(c, guild, n.welcome)
        for ((role, level) in n.roleLevels) if (o.roleLevels[role] != level) r.roles.setRoleLevel(c, guild, role, level)
        for (role in o.roleLevels.keys - n.roleLevels.keys) r.roles.setRoleLevel(c, guild, role, null)
    }

    companion object {
        fun load(r: Repos, guild: Long, info: GuildInfo): Draft {
            val (allow, block) = r.scan.domains(guild)
            return Draft(
                guild, info,
                State(r.guilds.settings(guild), r.scan.scanSettings(guild), r.raid.settings(guild), r.welcome.settings(guild), r.roles.roleLevels(guild).toMap()),
                r.scan.channelRules(guild).associate { it.first to it.second.wire },
                r.scan.exemptRoles(guild), allow, block, r.phrases.list(guild), r.menus.menus(guild),
            )
        }
    }
}

internal class Setting(
    val key: String,
    val type: SettingType,
    val level: Level,
    val allowed: JsonElement?,
    val read: (Draft) -> JsonElement,
    /** `null`: the dashboard only shows it. */
    val write: ((Draft, JsonElement) -> Unit)?,
) {
    val group: String get() = key.substringBefore('.')
}

// ---- JSON in and out ----

private fun bad(): Nothing = throw ModException(ERR_BAD_VALUE)

private fun JsonElement.bool(): Boolean = (this as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: bad()
private fun JsonElement.int(): Long = (this as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: bad()
private fun JsonElement.text(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: bad()
private fun JsonElement.id(): Long = (this as? JsonPrimitive)?.takeUnless { it === JsonNull }?.longOrNull?.takeIf { it > 0 } ?: bad()
private fun JsonElement.idOrNull(): Long? = if (this is JsonNull) null else id()

private fun id(v: Long?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v.toString())
private fun strings(v: Collection<String>) = JsonArray(v.sorted().map(::JsonPrimitive))
private fun levelName(l: Level) = l.name.lowercase()

/** A value as text for a log line. */
internal fun diffText(v: JsonElement): String =
    fitUtf16(if (v is JsonNull) "none" else if (v is JsonPrimitive) v.content else v.toString(), 200)

// ---- builders ----

private fun bool(key: String, level: Level, get: (Draft) -> Boolean, set: (Draft, Boolean) -> Unit) =
    Setting(key, SettingType.BOOL, level, null, { JsonPrimitive(get(it)) }) { d, v -> set(d, v.bool()) }

private fun intRange(key: String, level: Level, range: IntRange, get: (Draft) -> Int, set: (Draft, Long) -> Unit) =
    Setting(
        key, SettingType.INT_RANGE, level, buildJsonObject { put("min", range.first); put("max", range.last) },
        { JsonPrimitive(get(it)) },
    ) { d, v -> set(d, v.int()) }

private fun choice(key: String, level: Level, wires: List<String>, get: (Draft) -> String, set: (Draft, String) -> Unit) =
    Setting(key, SettingType.ENUM, level, JsonArray(wires.map(::JsonPrimitive)), { JsonPrimitive(get(it)) }) { d, v ->
        set(d, v.text().takeIf { it in wires } ?: bad())
    }

private fun channel(key: String, level: Level, get: (Draft) -> Long?, set: (Draft, Long?) -> Unit) =
    Setting(key, SettingType.CHANNEL, level, null, { id(get(it)) }) { d, v -> set(d, v.idOrNull()) }

private fun role(key: String, level: Level, get: (Draft) -> Long?, set: (Draft, Long?) -> Unit) =
    Setting(key, SettingType.ROLE, level, null, { id(get(it)) }) { d, v -> set(d, v.idOrNull()) }

private fun readOnly(key: String, level: Level, read: (Draft) -> JsonElement) =
    Setting(key, SettingType.READ_ONLY, level, null, read, null)

private fun logChannelCheck(d: Draft, channel: Long?) {
    if (channel != null && !d.info.canPost(d.guild, channel)) throw ModException("err-log-channel-no-access")
}

private val PERMS_LEVEL = setupRequiredLevel("perms", "set")

internal val DEFINITIONS: List<Setting> = listOf(
    // /config
    channel("config.log-channel", configRequiredLevel("log-channel"), { it.cur.cfg.logChannelId }) { d, id ->
        logChannelCheck(d, id)
        d.cfg { copy(logChannelId = id) }
    },
    intRange("config.log-level", configRequiredLevel("log-level"), LOG_LEVEL_RANGE, { it.cur.cfg.logLevel }) { d, v ->
        d.cfg { copy(logLevel = parseLogLevel(v)) }
    },
    channel("config.announcements-channel", configRequiredLevel("announcements-channel"), { it.cur.cfg.announcementsChannelId }) { d, id ->
        logChannelCheck(d, id)
        d.cfg { copy(announcementsChannelId = id) }
    },
    bool("config.weekly-report", configRequiredLevel("weekly-report"), { it.cur.cfg.weeklyReport }) { d, on -> d.cfg { copy(weeklyReport = on) } },
    bool("config.log-everything", configRequiredLevel("log-everything"), { it.cur.cfg.logEverything }) { d, on -> d.cfg { copy(logEverything = on) } },
    // /perms set|remove: the whole role to level map. A role that is new or changes level must exist and not be @everyone.
    Setting(
        "perms.role-levels", SettingType.ROLE_LEVEL_MAP, PERMS_LEVEL, JsonArray(Level.entries.map { JsonPrimitive(levelName(it)) }),
        { d -> JsonObject(d.cur.roleLevels.toSortedMap().entries.associate { it.key.toString() to JsonPrimitive(levelName(it.value)) }) },
    ) { d, v ->
        val map = (v as? JsonObject ?: bad()).entries.associate { (role, level) ->
            (role.toLongOrNull()?.takeIf { it > 0 } ?: bad()) to (levelFromChoice(level.text()) ?: bad())
        }
        for ((role, level) in map) {
            if (d.cur.roleLevels[role] == level) continue
            validatePermsRole(d.guild, role)
            checkRoleInGuild(d.info.roleExists(d.guild, role), d.guild, role)
        }
        d.cur = d.cur.copy(roleLevels = map)
    },
    // /scanner
    bool("scanner.enabled", scannerRequiredLevel("enable"), { it.cur.scan.enabled }) { d, on -> d.scan { copy(enabled = on) } },
    bool("scanner.actions-enabled", scannerRequiredLevel("actions"), { it.cur.scan.actionsEnabled }) { d, on -> d.scan { copy(actionsEnabled = on) } },
    intRange("scanner.threshold-log", scannerRequiredLevel("thresholds"), 1..100, { it.cur.scan.logThreshold }) { d, v -> d.pendingLog = v },
    intRange("scanner.threshold-delete", scannerRequiredLevel("thresholds"), 1..100, { it.cur.scan.deleteThreshold }) { d, v -> d.pendingDelete = v },
    intRange("scanner.threshold-punish", scannerRequiredLevel("thresholds"), 1..100, { it.cur.scan.punishThreshold }) { d, v -> d.pendingPunish = v },
    choice("scanner.punish-action", scannerRequiredLevel("punishment"), PunishAction.entries.map { it.wire }, { it.cur.scan.punishAction.wire }) { d, w ->
        d.scan { copy(punishAction = PunishAction.parse(w) ?: bad()) }
    },
    intRange("scanner.punish-timeout-secs", scannerRequiredLevel("punishment"), TIMEOUT_SECS_RANGE, { it.cur.scan.timeoutSecs }) { d, v ->
        d.scan { copy(timeoutSecs = checkTimeoutSecs(v)) }
    },
    choice("scanner.hacked-action", scannerRequiredLevel("hacked"), HackedAction.entries.map { it.wire }, { it.cur.scan.hackedAction.wire }) { d, w ->
        d.scan { copy(hackedAction = HackedAction.parse(w) ?: bad()) }
    },
    role("scanner.mod-role", scannerRequiredLevel("mod-role"), { it.cur.scan.modRoleId }) { d, id ->
        if (id != null) {
            validateScannerRole(d.guild, id)
            if (!d.info.roleExists(d.guild, id)) throw ModException("err-scanner-unknown-role")
        }
        d.scan { copy(modRoleId = id) }
    },
    bool("scanner.allow-invites", scannerRequiredLevel("invites"), { it.cur.scan.allowInvites }) { d, on -> d.scan { copy(allowInvites = on) } },
    choice("scanner.channel-mode", scannerRequiredLevel("channel-mode"), ChannelMode.entries.map { it.wire }, { it.cur.scan.channelMode.wire }) { d, w ->
        d.scan { copy(channelMode = ChannelMode.parse(w) ?: bad()) }
    },
    choice("scanner.nsfw-links", scannerRequiredLevel("nsfw-links"), NsfwAction.entries.map { it.wire }, { it.cur.scan.nsfwAction.wire }) { d, w ->
        d.scan { copy(nsfwAction = NsfwAction.parse(w) ?: bad()) }
    },
    // The scanner's lists are shown only: the setting types here have no list type.
    readOnly("scanner.channel-rules", scannerRequiredLevel("channel")) { d -> JsonObject(d.channelRules.mapKeys { it.key.toString() }.mapValues { JsonPrimitive(it.value) }) },
    readOnly("scanner.exempt-roles", scannerRequiredLevel("exempt-role")) { d -> strings(d.exemptRoles.map { it.toString() }) },
    readOnly("scanner.allow-domains", scannerRequiredLevel("allow")) { d -> strings(d.allowDomains) },
    readOnly("scanner.block-domains", scannerRequiredLevel("block")) { d -> strings(d.blockDomains) },
    readOnly("scanner.phrases", scannerRequiredLevel("phrase add")) { d ->
        JsonArray(d.phrases.map { buildJsonObject { put("id", it.id); put("text", it.text); put("weight", it.weight) } })
    },
    // /welcome
    channel("welcome.channel", welcomeRequiredLevel("set"), { it.cur.welcome.channelId }) { d, id ->
        if (id == null || !d.info.canPost(d.guild, id)) throw ModException("err-welcome-channel-no-access")
        d.welcome { copy(channelId = id) }
    },
    Setting("welcome.message", SettingType.TEXT, welcomeRequiredLevel("set"), null, { d -> d.cur.welcome.message?.let(::JsonPrimitive) ?: JsonNull }) { d, v ->
        val m = checkedWelcomeMessage(v.text()) ?: throw ModException("err-welcome-message-length")
        d.welcome { copy(message = m) }
    },
    bool("welcome.enabled", welcomeRequiredLevel("off"), { it.cur.welcome.enabled }) { d, on -> d.welcome { copy(enabled = on) } },
    // The auto-role stays read-only until the registry can check the actor's rank against the role (as /welcome autorole does).
    readOnly("welcome.autorole", welcomeRequiredLevel("autorole")) { d -> id(d.cur.welcome.autoroleId) },
    // /raid settings (not the manual switch)
    intRange("raid.joins", raidRequiredLevel("settings"), 3..RAID_JOINS_RANGE.last, { it.cur.raid.joins }) { d, v ->
        checkRaidSettings(v, null)
        d.raid { copy(joins = v.toInt()) }
    },
    intRange("raid.window-secs", raidRequiredLevel("settings"), RAID_WINDOW_RANGE, { it.cur.raid.windowSecs }) { d, v ->
        checkRaidSettings(null, v)
        d.raid { copy(windowSecs = v.toInt()) }
    },
    bool("raid.auto-lock", raidRequiredLevel("settings"), { it.cur.raid.autoLock }) { d, on -> d.raid { copy(autoLock = on) } },
    // /rolemenu
    readOnly("rolemenus", rolemenuRequiredLevel("create")) { d ->
        JsonArray(
            d.menus.map { m ->
                buildJsonObject {
                    put("message", m.message.toString())
                    put("channel", m.channel.toString())
                    put("title", m.title)
                    put("roles", strings(m.roles.map { it.role.toString() }))
                }
            },
        )
    },
)

/**
 * Which keys each state-changing slash subcommand (`"<command> <subcommand>"`, a group as `"scanner phrase add"`) is covered by.
 * The completeness test reads the command definitions, so a new subcommand missing here fails it.
 */
internal val SLASH_SUBCOMMAND_KEYS: Map<String, List<String>> = mapOf(
    "config log-channel" to listOf("config.log-channel"),
    "config log-level" to listOf("config.log-level"),
    "config announcements-channel" to listOf("config.announcements-channel"),
    "config weekly-report" to listOf("config.weekly-report"),
    "config log-everything" to listOf("config.log-everything"),
    "perms set" to listOf("perms.role-levels"),
    "perms remove" to listOf("perms.role-levels"),
    "scanner enable" to listOf("scanner.enabled"),
    "scanner disable" to listOf("scanner.enabled"),
    "scanner actions" to listOf("scanner.actions-enabled"),
    "scanner thresholds" to listOf("scanner.threshold-log", "scanner.threshold-delete", "scanner.threshold-punish"),
    "scanner punishment" to listOf("scanner.punish-action", "scanner.punish-timeout-secs"),
    "scanner hacked" to listOf("scanner.hacked-action"),
    "scanner mod-role" to listOf("scanner.mod-role"),
    "scanner invites" to listOf("scanner.allow-invites"),
    "scanner channel" to listOf("scanner.channel-rules"),
    "scanner channel-mode" to listOf("scanner.channel-mode"),
    "scanner exempt-role" to listOf("scanner.exempt-roles"),
    "scanner allow" to listOf("scanner.allow-domains"),
    "scanner block" to listOf("scanner.block-domains"),
    "scanner unlist" to listOf("scanner.allow-domains", "scanner.block-domains"),
    "scanner nsfw-links" to listOf("scanner.nsfw-links"),
    "scanner phrase add" to listOf("scanner.phrases"),
    "scanner phrase remove" to listOf("scanner.phrases"),
    "welcome set" to listOf("welcome.channel", "welcome.message", "welcome.enabled"),
    "welcome off" to listOf("welcome.enabled"),
    "welcome autorole" to listOf("welcome.autorole"),
    "welcome autorole-off" to listOf("welcome.autorole"),
    "raid settings" to listOf("raid.joins", "raid.window-secs", "raid.auto-lock"),
    "rolemenu create" to listOf("rolemenus"),
    "rolemenu add" to listOf("rolemenus"),
    "rolemenu remove" to listOf("rolemenus"),
)
