package net.polarsystems.polarbot.commands

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.RAID_JOINS_RANGE
import net.polarsystems.polarbot.db.RAID_WINDOW_RANGE
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.RaidSettings
import net.polarsystems.polarbot.moderation.LockReport
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.moderation.lockReply
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.raid.RaidActor
import net.polarsystems.polarbot.raid.RaidService
import net.polarsystems.polarbot.raid.RaidStartReport
import net.polarsystems.polarbot.raid.endOutcome

// /raid on|off|status|settings (0.5.0, D4; no Rust counterpart). on, off and status need Mod, settings needs Admin.
// `/raid on` is a manual switch: it locks the server whatever `auto-lock` says (that setting only governs detected waves).

/** Smallest `joins` the command accepts (the database allows 2; a wave of two joins is not a wave). */
const val RAID_COMMAND_MIN_JOINS = 3

val RAID_SUBCOMMANDS: List<String> = listOf("on", "off", "status", "settings")

/** The level a `/raid` subcommand needs; Owner for anything unknown (fail closed). */
fun raidRequiredLevel(sub: String?): Level = when (sub) {
    "on", "off", "status" -> Level.MOD
    "settings" -> Level.ADMIN
    else -> Level.OWNER
}

/** `/raid settings` limits: joins from [RAID_COMMAND_MIN_JOINS], window within [RAID_WINDOW_RANGE]; `err-raid-settings-range` otherwise. */
fun checkRaidSettings(joins: Long?, window: Long?) {
    if (joins != null && joins !in RAID_COMMAND_MIN_JOINS.toLong()..RAID_JOINS_RANGE.last.toLong()) throw ModException("err-raid-settings-range")
    if (window != null && window !in RAID_WINDOW_RANGE.first.toLong()..RAID_WINDOW_RANGE.last.toLong()) throw ModException("err-raid-settings-range")
}

internal class RaidDeps(val raid: RaidService, val raids: RaidRepo, val tr: Translator)

private fun lockText(tr: Translator, loc: Locale, r: RaidStartReport): String? = when {
    r.lock != null -> r.lock.let { lockReply(tr, loc, LockReport(true, null, it.locked, it.alreadyLocked, it.noPermission, it.failed, it.skippedRoles)) }
    r.lockAttempted && r.started -> tr.t(loc, "raid-card-lock-failed")
    else -> null
}

internal fun settingsLine(tr: Translator, loc: Locale, s: RaidSettings): String =
    tr.t(
        loc, "raid-settings-line",
        mapOf("joins" to s.joins.toLong(), "window" to s.windowSecs.toLong(), "auto" to tr.t(loc, if (s.autoLock) "raid-on-word" else "raid-off-word")),
    )

/** Runs one `/raid` subcommand (the level was checked by the caller); returns the reply text. */
internal suspend fun runRaidSub(d: RaidDeps, guild: Long, user: Long, userName: String, loc: Locale, sub: String, o: ScannerOptions): String {
    val tr = d.tr
    when (sub) {
        "on" -> {
            val r = d.raid.startManual(guild, RaidActor(user, userName))
            val lock = lockText(tr, loc, r)
            val head = tr.t(loc, if (r.started) "raid-on-done" else "raid-on-already", mapOf("since" to "<t:${r.startedAt / 1000}:R>"))
            val tail = if (r.started && !r.cardPosted) tr.t(loc, "raid-on-no-card") else if (r.started) tr.t(loc, "raid-on-end-hint") else null
            return listOfNotNull(head, lock, tail).joinToString("\n")
        }
        "off" -> {
            val r = d.raid.end(guild, RaidActor(user, userName))
            return if (r.ended) endOutcome(tr, loc, r) else tr.t(loc, "raid-off-not-on")
        }
        "status" -> {
            val s = d.raid.status(guild)
            val state = s.state
            val first = if (state == null) {
                tr.t(loc, "raid-status-off")
            } else {
                tr.t(loc, if (s.serverLocked) "raid-status-on-locked" else "raid-status-on", mapOf("since" to "<t:${state.startedAt / 1000}:R>"))
            }
            return listOf(
                first,
                settingsLine(tr, loc, s.settings),
                tr.t(loc, "raid-status-detections", mapOf("day" to s.detectionsDay, "week" to s.detectionsWeek)),
            ).joinToString("\n")
        }
        "settings" -> {
            val joins = o.long("joins")
            val window = o.long("window")
            val auto = o.boolean("auto-lock")
            checkRaidSettings(joins, window)
            if (joins == null && window == null && auto == null) return settingsLine(tr, loc, d.raid.settings(guild))
            try {
                dbIo { d.raids.updateSettings(guild, joins?.toInt(), window?.toInt(), auto) }
            } catch (e: IllegalArgumentException) {
                throw ModException("err-raid-settings-range")
            }
            d.raid.invalidate(guild)
            return tr.t(loc, "raid-settings-saved") + "\n" + settingsLine(tr, loc, d.raid.settings(guild))
        }
        else -> throw ModException.Discord("unknown /raid subcommand `$sub`")
    }
}

object RaidCommand : GuildCommand {
    private fun sub(name: String, vararg options: OptionData) =
        SubcommandData(name, CommandDefs.desc("cmd-raid-$name-desc")).addOptions(*options)

    override val data: List<CommandData> = listOf(
        Jda.slash("raid", CommandDefs.desc("cmd-raid-desc"))
            .setContexts(InteractionContextType.GUILD)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
            .addSubcommands(
                sub("on"),
                sub("off"),
                sub("status"),
                sub(
                    "settings",
                    OptionData(OptionType.INTEGER, "joins", CommandDefs.desc("cmd-raid-settings-opt-joins-desc"), false)
                        .setRequiredRange(RAID_COMMAND_MIN_JOINS.toLong(), RAID_JOINS_RANGE.last.toLong()),
                    OptionData(OptionType.INTEGER, "window", CommandDefs.desc("cmd-raid-settings-opt-window-desc"), false)
                        .setRequiredRange(RAID_WINDOW_RANGE.first.toLong(), RAID_WINDOW_RANGE.last.toLong()),
                    OptionData(OptionType.BOOLEAN, "auto-lock", CommandDefs.desc("cmd-raid-settings-opt-auto-lock-desc"), false),
                ),
            ),
    )

    override fun handles(name: String): Boolean = name == "raid"

    override suspend fun handle(app: App, cx: GuildCx) {
        val e = cx.event
        val sub = e.subcommandName ?: throw ModException.Discord("no subcommand")
        requireLevel(app, cx, raidRequiredLevel(sub))
        val options = object : ScannerOptions {
            override fun string(name: String) = e.getOption(name)?.asString
            override fun long(name: String) = e.getOption(name)?.asLong
            override fun boolean(name: String) = e.getOption(name)?.asBoolean
        }
        val text = runRaidSub(RaidDeps(app.raid, app.raidRepo, app.tr), cx.guildId, e.user.idLong, cx.member.user.name, cx.locale, sub, options)
        e.hook.editOriginal(text).setAllowedMentions(emptyList()).submit().await()
    }
}
