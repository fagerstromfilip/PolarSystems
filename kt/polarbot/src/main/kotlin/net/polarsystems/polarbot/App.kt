package net.polarsystems.polarbot

import kotlinx.coroutines.CoroutineScope
import net.dv8tion.jda.api.JDA
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.LocksRepo
import net.polarsystems.polarbot.db.NotesRepo
import net.polarsystems.polarbot.db.RaidRepo
import net.polarsystems.polarbot.db.RoleMenusRepo
import net.polarsystems.polarbot.db.TicketsRepo
import net.polarsystems.polarbot.db.WelcomeRepo
import net.polarsystems.polarbot.community.CommunityGateway
import net.polarsystems.polarbot.community.JdaCommunityGateway
import net.polarsystems.polarbot.community.RoleMenuService
import net.polarsystems.polarbot.community.WelcomeService
import net.polarsystems.polarbot.tickets.JdaTicketGateway
import net.polarsystems.polarbot.tickets.TicketService
import net.polarsystems.polarbot.commands.download
import net.polarsystems.polarbot.moderation.JdaLockGateway
import net.polarsystems.polarbot.ocr.ImageTextReader
import net.polarsystems.polarbot.ocr.Ocr
import net.polarsystems.polarbot.raid.RaidButtons
import net.polarsystems.polarbot.raid.RaidService
import net.polarsystems.polarbot.report.JdaReportSink
import net.polarsystems.polarbot.report.WeeklyReportService
import net.polarsystems.polarbot.db.MetaRepo
import net.polarsystems.polarbot.db.ModLogRepo
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.PrivacyRepo
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.logging.LogDispatcher
import net.polarsystems.polarbot.moderation.LockService
import net.polarsystems.polarbot.logging.scanScoreLog
import net.polarsystems.polarbot.logging.LogSettingsCache
import net.polarsystems.polarbot.scanner.ActionDeps
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.permissions.PingRoles
import net.polarsystems.polarbot.scanner.CardButtonDeps
import net.polarsystems.polarbot.scanner.CardButtons
import net.polarsystems.polarbot.scanner.CardDispatcher
import net.polarsystems.polarbot.scanner.JdaScanGateway
import net.polarsystems.polarbot.scanner.ScanGateway
import net.polarsystems.polarbot.scanner.ScanPipeline
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.polarbot.visibility.VisibilityService

/** Shared state handed to every command handler. Later phases add fields (scanner, logger, ...). */
class App(
    val jda: JDA,
    val db: Db,
    val tr: Translator,
    val config: Config,
    /** Fire-and-forget work that outlives the interaction handler (modlog posts); cancelled at shutdown. */
    val background: CoroutineScope,
    /** The live scanner's state (settings cache, behaviour tracker); `/scanner` calls [ScannerService.invalidate] after a change. */
    val scanner: ScannerService,
    /** The per-guild queue that posts the scanner's modlog cards. */
    val cards: CardDispatcher,
    /** Per-guild log level and channel, cached; `/config log-level`, `/config log-channel` and `/setup` call [LogSettingsCache.invalidate]. */
    val logSettings: LogSettingsCache,
    /** The per-guild queue that posts the activity log. */
    val logger: LogDispatcher,
    /** OAuth configuration and the per-guild command visibility sync; `/perms` requests syncs and hands out the link. */
    val visibility: VisibilityService,
    scanGateway: ScanGateway = JdaScanGateway(jda),
    /** tesseract, looked up once at startup; without it image text is simply skipped. */
    val ocr: Ocr = Ocr.detect(),
    /** The game-server features (`/server`, the game channels); `null` without `[manager]` in the config. */
    val game: net.polarsystems.polarbot.game.GameService? = null,
    /** Pairing with PolarManagers (`/link polarmanager`, `/server unlink`); `null` without `[links] listen`. */
    val links: net.polarsystems.polarbot.link.LinkService? = null,
) {
    val guilds: GuildsRepo = GuildsRepo(db)
    val roles: RolesRepo = RolesRepo(db)
    val meta: MetaRepo = MetaRepo(db)
    val modLog: ModLogRepo = ModLogRepo(db)
    val privacy: PrivacyRepo = PrivacyRepo(db)
    val scanRepo: ScanRepo = ScanRepo(db)
    val scanStats: ScanStatsRepo = ScanStatsRepo(db)
    val customPhrases: CustomPhrasesRepo = CustomPhrasesRepo(db)
    val oauth: OAuthRepo = OAuthRepo(db)
    val locks: LocksRepo = LocksRepo(db)

    /** Reads the text of images (CDN download, then [ocr]) for `/check` and `/scanner analyze`; never for live scanning. */
    val imageText: ImageTextReader = ImageTextReader(ocr, ::download)

    /** Channel and server locks (`/lock`, `/unlock`; raid mode locks the server through it). */
    val lockService: LockService = LockService(locks, roles)

    /** Who tickets, raid alerts and scanner cards ping: `/scanner mod-role`, else the `/perms` Mod and Admin roles. */
    val pingRoles: PingRoles = PingRoles(roles, scanRepo) { g, r -> jda.getRoleById(r)?.guild?.idLong == g }

    val raidRepo: RaidRepo = RaidRepo(db)
    val notes: NotesRepo = NotesRepo(db)

    /** Raid mode: the join-wave detector, the alert card and ending raid mode (restoring the server lock). */
    val raid: RaidService = RaidService(
        raidRepo, guilds, pingRoles, lockService, { g -> jda.getGuildById(g)?.let { JdaLockGateway(jda, it) } }, scanGateway, tr,
    )

    /** Welcome message and role menu data; tickets (0.6.0) share the gateway and database. */
    val welcomeRepo: WelcomeRepo = WelcomeRepo(db)
    val roleMenuRepo: RoleMenusRepo = RoleMenusRepo(db)
    val tickets: TicketsRepo = TicketsRepo(db)

    /** The Discord calls of the welcome message, role menus and tickets. */
    val community: CommunityGateway = JdaCommunityGateway(jda, tr)

    /** Welcome message and auto-role on member join (skipped while raid mode is on). */
    val welcome: WelcomeService = WelcomeService(welcomeRepo, community, tr, { g -> raid.state(g) != null })

    /** `/rolemenu` and the role buttons. */
    val roleMenus: RoleMenuService = RoleMenuService(roleMenuRepo, community, tr)

    /** `/ticket`, the panel button and the ticket threads (modlog entries on open and close). */
    val ticketService: TicketService = TicketService(tickets, guilds, pingRoles, JdaTicketGateway(jda), tr)

    /** The Monday weekly report; the bot starts its scheduler in [background]. */
    val weeklyReport: WeeklyReportService = WeeklyReportService(guilds, scanStats, modLog, notes, raidRepo, JdaReportSink(jda), tr, { jda.selfUser.idLong })

    /** Guild messages => scan => action => card. */
    val scanPipeline: ScanPipeline = ScanPipeline(scanner, scanGateway, ActionDeps(scanGateway, modLog, scanner), scanStats, cards, tr, scoreLog = scanScoreLog(logger), pingRoles = pingRoles)

    /** `scan:` modlog card buttons. */
    val cardButtons: CardButtons = CardButtons(CardButtonDeps(scanGateway, scanner, roles, modLog, scanRepo, tr))

    /** `raid:` alert card buttons. */
    val raidButtons: RaidButtons = RaidButtons(raid, scanner, scanGateway, roles, tr)
}
