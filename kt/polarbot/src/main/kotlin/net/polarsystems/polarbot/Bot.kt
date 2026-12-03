package net.polarsystems.polarbot

import net.polarsystems.polarbot.config.BOT_TUNING
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.events.RawGatewayEvent
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent
import net.dv8tion.jda.api.events.guild.GuildLeaveEvent
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.message.MessageUpdateEvent
import net.dv8tion.jda.api.events.role.RoleDeleteEvent
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.events.session.ShutdownEvent
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.ChunkingFilter
import net.dv8tion.jda.api.utils.MemberCachePolicy
import net.dv8tion.jda.api.utils.cache.CacheFlag
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.Commands
import net.polarsystems.polarbot.commands.HelpCommand
import net.polarsystems.polarbot.commands.RegistrationPlan
import net.polarsystems.polarbot.commands.dispatch
import net.polarsystems.polarbot.commands.planRegistration
import net.polarsystems.polarbot.visibility.prepareCommands
import net.polarsystems.polarbot.visibility.JdaSyncGateway
import net.polarsystems.polarbot.visibility.OAuthSecrets
import net.polarsystems.polarbot.visibility.VisibilityService
import net.polarsystems.polarbot.visibility.VisibilitySyncer
import net.polarsystems.polarbot.visibility.requestStartupSyncs
import net.polarsystems.polarbot.web.CallbackHandler
import net.polarsystems.polarbot.web.StatusSnapshot
import net.polarsystems.polarbot.web.WebServer
import net.polarsystems.polarbot.web.webServerWanted
import net.polarsystems.polarbot.db.OAuthRepo
import net.polarsystems.polarbot.db.nowUnix
import net.polarsystems.polarbot.db.RolesRepo
import net.polarsystems.polarbot.db.GameChannelsRepo
import net.polarsystems.polarbot.game.GameService
import net.polarsystems.polarbot.game.Incoming
import net.polarsystems.polarbot.game.JdaGameGateway
import net.polarsystems.polarbot.game.ManagerClient
import net.polarsystems.polarbot.db.ManagerLinksRepo
import net.polarsystems.polarbot.link.LinkService
import net.polarsystems.polarbot.link.Pairings
import net.polarsystems.polarbot.link.startLinkServer
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.permissions.effectivePermissions
import net.polarsystems.polarbot.platform.readSecret
import java.net.InetSocketAddress
import net.polarsystems.polarbot.dnshealth.JdaDnsNotifier
import net.polarsystems.polarbot.dnshealth.startDnsHealth
import net.polarsystems.polarbot.commands.shutdownGifWorkers
import net.polarsystems.polarbot.config.Config
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.Lifecycle
import net.polarsystems.polarbot.logging.GatewayLogHandler
import net.polarsystems.polarbot.logging.GatewayLogListener
import net.polarsystems.polarbot.logging.GatewayState
import net.polarsystems.polarbot.logging.InviteTracker
import net.polarsystems.polarbot.logging.JdaInviteSource
import net.polarsystems.polarbot.logging.JdaLogGateway
import net.polarsystems.polarbot.logging.LogDispatcher
import net.polarsystems.polarbot.logging.LogSettingsCache
import net.polarsystems.polarbot.logging.MessageCache
import net.polarsystems.polarbot.scanner.CardDispatcher
import net.polarsystems.polarbot.scanner.GatewayCardSink
import net.polarsystems.polarbot.scanner.JdaButtonPress
import net.polarsystems.polarbot.scanner.JdaScanGateway
import net.polarsystems.polarbot.scanner.ScanGateway
import net.polarsystems.polarbot.scanner.CUSTOM_ID_PREFIX
import net.polarsystems.polarbot.raid.RAID_ID_PREFIX
import net.polarsystems.polarbot.community.JdaPress
import net.polarsystems.polarbot.community.ROLE_MENU_ID_PREFIX
import net.polarsystems.polarbot.tickets.TICKET_ID_PREFIX
import net.polarsystems.polarbot.scanner.ScanMessage
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.polarbot.scanner.MessagePairing
import net.polarsystems.polarbot.scanner.PairResult
import net.polarsystems.polarbot.scanner.PairedMessage
import net.polarsystems.polarbot.scanner.rawMessageData
import net.polarsystems.polarbot.scanner.scanMessageOf
import net.polarsystems.polarbot.platform.defaultDataDir
import net.polarsystems.polarbot.threatlists.ThreatLists
import net.polarsystems.polarbot.release.announceUpdate
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** `EX_CONFIG` (sysexits.h): a failure a restart cannot fix. The systemd unit has `RestartPreventExitStatus=78`. */
const val EXIT_CONFIG = 78

/** Autocomplete answers later than this are useless (Discord allows 3 s). */
val AUTOCOMPLETE_TIMEOUT_MS: Long get() = BOT_TUNING["runtime.autocomplete_timeout_ms"]

/** Most interaction handlers running at once. */
val MAX_CONCURRENT_INTERACTIONS: Int get() = BOT_TUNING["runtime.max_concurrent_interactions"].toInt()

/** Most scans running at once; their own pool, so a raid can't starve the acknowledgement of slash commands. */
val MAX_CONCURRENT_SCANS: Int get() = BOT_TUNING["runtime.max_concurrent_scans"].toInt()

/** How long a parsed message waits for its raw gateway payload before it is scanned without it. */
val RAW_EVENT_WAIT_MS: Long get() = BOT_TUNING["runtime.raw_event_wait_ms"]

/** Cache flags on top of `createLight`: member permission overwrites, so `/steal` sees a per-user deny. */
val CACHE_FLAGS: Set<CacheFlag> = setOf(CacheFlag.MEMBER_OVERRIDES)

/**
 * Every intent the level-10 log uses. GUILDS is implicit in JDA, and JDA has no
 * GUILD_INTEGRATIONS intent. GUILD_MEMBERS, GUILD_PRESENCES and MESSAGE_CONTENT are privileged
 * and must be enabled in the Developer Portal (else close code 4014).
 */
val INTENTS: Set<GatewayIntent> = setOf(
    GatewayIntent.GUILD_MEMBERS,
    GatewayIntent.GUILD_MODERATION,
    GatewayIntent.GUILD_EXPRESSIONS,
    GatewayIntent.GUILD_WEBHOOKS,
    GatewayIntent.GUILD_INVITES,
    GatewayIntent.GUILD_VOICE_STATES,
    GatewayIntent.GUILD_PRESENCES,
    GatewayIntent.GUILD_MESSAGES,
    GatewayIntent.GUILD_MESSAGE_REACTIONS,
    GatewayIntent.GUILD_MESSAGE_TYPING,
    GatewayIntent.MESSAGE_CONTENT,
    GatewayIntent.SCHEDULED_EVENTS,
    GatewayIntent.AUTO_MODERATION_EXECUTION,
)

/** Close codes after which Discord forbids reconnecting: bad token, bad shard/version/intents. */
fun isFatalCloseCode(code: Int): Boolean = code == 4004 || code in 4010..4014

/** The process exit status for a gateway that ended with [closeCode]: 78 if a restart cannot help, else 1. */
fun exitStatusFor(closeCode: Int?): Int = if (closeCode != null && isFatalCloseCode(closeCode)) EXIT_CONFIG else 1

const val DISALLOWED_INTENTS_ERROR: String = "Discord refused the gateway intents (close code 4014): enable the " +
    "privileged SERVER MEMBERS INTENT, PRESENCE INTENT and MESSAGE CONTENT INTENT under Bot > Privileged " +
    "Gateway Intents at https://discord.com/developers/applications, then restart polarbot"

fun fatalCloseMessage(code: Int): String =
    if (code == 4014) DISALLOWED_INTENTS_ERROR else "Discord closed the gateway with fatal close code $code"

/**
 * One run of the bot: logs in, registers the commands after the first `Ready`, dispatches
 * interactions, and returns the process exit status once it stopped (0 after SIGTERM/SIGINT,
 * 78 after a fatal gateway close, 1 otherwise). Owns [db]: closes it on the way out.
 */
class Bot(
    private val config: Config,
    private val token: String,
    private val db: Db,
    private val tr: Translator = Translator(),
) {
    private val log = LoggerFactory.getLogger(Bot::class.java)

    private val scope = HandlerScope(
        Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_INTERACTIONS) + CoroutineName("interactions"),
    )

    /** Message scans (Discord calls included) run here, apart from [scope]. */
    private val scanScope = HandlerScope(
        Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_SCANS) + CoroutineName("scanner"),
    )

    /** Pairs each parsed message event with its raw payload (roles and mentions JDA's entities filter by its caches). */
    private val pairing = MessagePairing()
    private val exit = CompletableDeferred<Int>()
    private val finalStatus = AtomicInteger(0)
    private val app = CompletableDeferred<App>()
    private val stopping = AtomicBoolean(false)
    private val firstReady = AtomicBoolean(false)

    /** Background jobs (the punishment purge); cancelled first thing in cleanup. */
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineName("background"))

    /** OAuth credentials (null: command visibility sync and the web server are off) and the per-guild sync scheduler. */
    private val visibility: VisibilityService = VisibilityService(config.web, loadOAuthSecrets(), background, { guild ->
        app.await()
        syncer.runLogged(guild)
    })
    private val syncer: VisibilitySyncer by lazy {
        val built = checkNotNull(jda) { "not connected" }
        val appId = built.selfUser.applicationIdLong
        VisibilitySyncer(visibility, OAuthRepo(db), RolesRepo(db), JdaSyncGateway({ built }, appId), appId)
    }

    /** Unix seconds this bot started (the status page's uptime). */
    private val startedAt: Long = nowUnix()

    /** The web server (OAuth callback, status page); started once connected, with OAuth credentials or a `[web]` section. */
    @Volatile
    private var webServer: WebServer? = null

    /** The dashboard's internal API (a Unix socket); null unless `[internal_api] socket` is set and the key is valid. */
    @Volatile
    private var internalApi: net.polarsystems.polarbot.internalapi.InternalApiServer? = null
    private val dataLifecycle = Lifecycle(db, visibility::requestSync)

    /** The threat and adult domain lists (loaded from the cache now, refreshed once connected); the scanner uses them. */
    val threatLists = ThreatLists(
        config.scanner,
        config.database.path.parent?.takeIf { it.toString().isNotEmpty() } ?: defaultDataDir(),
    )

    /** The live scanner (settings cache, behaviour tracker) and the queue that posts its cards. */
    private val scanner = ScannerService(db, threatLists.threat, threatLists.adult)
    private val cards = CardDispatcher(GuildsRepo(db), GatewayCardSink({ scanGateway }, tr), background)

    /** Log level and channel per guild (60 s cache); the event handlers and the log commands invalidate it. */
    private val logSettings = LogSettingsCache(GuildsRepo(db))

    /**
     * Gateway events => activity log (all levels): message cache (R4-1, memory only), invite counts, member, server-change and
     * voice snapshots. Its coroutines (settings reads, invite lists) run in [background], cancelled at shutdown.
     */
    private val gatewayLog = GatewayLogHandler(
        logSettings,
        MessageCache(),
        InviteTracker(JdaInviteSource { checkNotNull(jda) { "not connected" } }),
        GatewayState(),
        { guild, event -> logger?.submit(guild, event) },
        background,
        { jda?.selfUser?.idLong ?: -1L },
    )

    /** The activity log's queue; needs the bot's id, so it exists once connected. */
    @Volatile
    private var logger: LogDispatcher? = null

    /** Created once connected; cards and buttons are only used after that. */
    private val scanGateway: ScanGateway by lazy { JdaScanGateway(checkNotNull(jda) { "not connected" }) }

    @Volatile
    private var jda: JDA? = null

    private val cleanup = lazy { doCleanup() }

    fun run(): Int {
        val plan = try {
            planRegistration(prepareCommands(Commands.all()), config.discord.devGuildId)
        } catch (e: IllegalArgumentException) {
            log.error("fatal error: {}", e.message)
            cleanup.value
            return 1
        }
        // SIGTERM (systemd) must end in status 0, but the JVM exits 143 after the hooks; so the hook
        // cleans up and then halts with the status itself.
        Runtime.getRuntime().addShutdownHook(Thread({
            stopping.set(true)
            cleanup.value
            Runtime.getRuntime().halt(finalStatus.get())
        }, "polarbot-shutdown"))

        val status = try {
            val built = build(plan)
            jda = built
            val early = synchronized(lifecycle) { buildDone = true; earlyShutdown }
            if (early != null) onGatewayEnded(early)
            val logDispatcher = LogDispatcher(JdaLogGateway { built }, GuildsRepo(db), built.selfUser.idLong, background)
            logger = logDispatcher
            val ready = App(built, db, tr, config, background, scanner, cards, logSettings, logDispatcher, visibility, scanGateway, game = startGameService(built), links = linkService)
            startWebServer(ready)
            internalApi = net.polarsystems.polarbot.internalapi.startInternalApi(ready)
            app.complete(ready)
            runBlocking { exit.await() }
        } catch (e: InvalidTokenException) {
            log.error("fatal error: {}", fatalCloseMessage(4004))
            EXIT_CONFIG
        } catch (e: Exception) {
            log.error("fatal error: {}", e.toString(), e)
            1
        }
        finish(status)
        cleanup.value
        return status
    }

    private val lifecycle = Any()
    private var buildDone = false
    private var earlyShutdown: Int? = null

    /** JDA shut down: our doing (status 0), or Discord closed the gateway for good. */
    private fun onGatewayEnded(code: Int) {
        if (stopping.get()) {
            finish(0)
        } else if (isFatalCloseCode(code)) {
            log.error("fatal error: {}", fatalCloseMessage(code))
            finish(exitStatusFor(code))
        } else {
            log.error("all shards stopped on their own; shutting down (close code {})", code)
            finish(exitStatusFor(code))
        }
    }

    private fun finish(status: Int) {
        if (exit.complete(status)) finalStatus.set(status)
    }

    @Volatile private var linkService: LinkService? = null
    @Volatile private var linkServer: io.ktor.server.engine.EmbeddedServer<*, *>? = null

    /**
     * The game-server relay. Managers reach it by pairing (`[links] listen`: they dial in, see `LinkService`) or, the advanced way,
     * the bot dials one (`[manager] url` and the `polarmanager_token` credential). Neither configured: off.
     */
    private fun startGameService(built: JDA): GameService? {
        val url = config.manager.url
        val listen = config.links.listen
        if (url == null && listen == null) return null
        val service = GameService(GameChannelsRepo(db), JdaGameGateway(built) { m -> effectiveLevel(effectivePermissions(m), m.roles.map { it.idLong }, RolesRepo(db).roleLevels(m.guild.idLong)) }, tr, background, icons = net.polarsystems.polarbot.db.GameIconRepo(db))
        val linkRepo = ManagerLinksRepo(db)
        service.hasLink = { linkRepo.forGuild(it) != null }
        service.legacyGuilds = config.manager.guilds.toSet()
        val logRepo = net.polarsystems.polarbot.db.GameLogRepo(db)
        service.logEvents = { logRepo.events(it) }
        service.start()
        if (url != null) {
            val token = try { readSecret("polarmanager_token") } catch (e: java.io.IOException) { null }
            if (token == null) {
                log.error("[manager] is configured but the secret `polarmanager_token` is missing: that manager connection is off")
            } else {
                val client = ManagerClient(url, config.manager.name, token, { service.onEvent(it) }, { service.onConnected() }, { service.onDisconnected() })
                service.manager = client
                client.start(background)
            }
        }
        if (listen != null) {
            val links = LinkService(linkRepo, Pairings(), service, background, { built.getGuildById(it) != null })
            linkService = links
            linkServer = startLinkServer(listen.address.hostAddress, listen.port, links)
            log.info("pairing endpoint listening addr={}", listen)
        }
        return service
    }

    /** A message in a game channel: chat goes to the game, the console runs commands (Admin only, checked again in the service). */
    private fun relayGameMessage(event: MessageReceivedEvent) {
        val member = event.member ?: return
        val msg = Incoming(
            event.guild.idLong, event.channel.idLong, event.author.idLong, member.effectiveName, event.author.isBot || event.isWebhookMessage,
            event.message.contentRaw,
        ) { effectiveLevel(effectivePermissions(member), member.roles.map { it.idLong }, RolesRepo(db).roleLevels(event.guild.idLong)) >= Level.ADMIN }
        if (msg.bot) return
        scope.launch { app.await().game?.onMessage(msg) }
    }

    private fun launchScans(ready: List<PairedMessage>) {
        for (r in ready) scanScope.launch { app.await().scanPipeline.onMessage(r.message, r.isEdit) }
    }

    private fun handleParsed(isEdit: Boolean, message: ScanMessage) {
        val result: PairResult = pairing.parsed(isEdit, message)
        launchScans(result.ready)
        if (result.parked) {
            // Fallback: the raw event follows within microseconds. If it never comes (raw events off) the message is
            // still scanned, with rolesComplete = false (deleted but never punished), never silently dropped.
            scanScope.launch {
                delay(RAW_EVENT_WAIT_MS)
                pairing.expire(isEdit, message.id, result.token)?.let {
                    log.warn("no raw payload for a message; scanned without raw role ids message={}", message.id)
                    launchScans(listOf(it))
                }
            }
        }
    }

    private fun build(plan: RegistrationPlan): JDA {
        val listener = object : ListenerAdapter() {
            override fun onReady(event: ReadyEvent) {
                log.info("connected guilds={} bot={}", event.guildTotalCount, event.jda.selfUser.id)
                if (firstReady.compareAndSet(false, true)) {
                    scope.launch {
                        registerCommands(event.jda, plan)
                        requestStartupSyncs(visibility, OAuthRepo(db))
                    }
                    purgeJob = dataLifecycle.startPurgeJob(background)
                    listJobs = threatLists.startUpdaters(background) + scanner.startSweeper(background) +
                        listOfNotNull(
                            config.dnsHealth.takeIf { it.enabled }?.let { startDnsHealth(background, it, tr, JdaDnsNotifier(event.jda, it)) },
                        )
                    background.launch { announceUpdate(app.await()) }
                    background.launch { app.await().raid.restore() }
                    weeklyJob = background.launch { app.await().weeklyReport.loop() }
                }
            }

            // GuildLeaveEvent is the bot being removed; an outage is GuildUnavailableEvent (JDA's GuildDeleteHandler),
            // which is not handled, as Rust's `unavailable == Some(true)`.
            override fun onGuildLeave(event: GuildLeaveEvent) {
                if (stopping.get()) return
                scanner.invalidate(event.guild.idLong)
                logSettings.invalidate(event.guild.idLong)
                cards.forget(event.guild.idLong)
                logger?.forget(event.guild.idLong)
                scope.launch {
                    app.await().raid.forget(event.guild.idLong)
                    app.await().welcome.forget(event.guild.idLong)
                    dataLifecycle.onGuildLeave(event.guild.idLong)
                }
            }

            // Join-wave detection (raid mode), then the welcome message and auto-role (skipped while raid mode is on, so the detection
            // goes first). JDA's thread only hands the join over: both read settings from the database.
            // Any role change, or the member leaving: the games learn the member's staff ranks at once (only when they changed).
            private fun ranksMayHaveChanged(guild: Long, user: Long, isBot: Boolean) {
                if (stopping.get() || isBot) return
                scope.launch { app.await().game?.syncRanks(guild, user) }
            }
            override fun onGuildMemberRoleAdd(event: net.dv8tion.jda.api.events.guild.member.GuildMemberRoleAddEvent) = ranksMayHaveChanged(event.guild.idLong, event.user.idLong, event.user.isBot)
            override fun onGuildMemberRoleRemove(event: net.dv8tion.jda.api.events.guild.member.GuildMemberRoleRemoveEvent) = ranksMayHaveChanged(event.guild.idLong, event.user.idLong, event.user.isBot)
            override fun onGuildMemberRemove(event: net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent) = ranksMayHaveChanged(event.guild.idLong, event.user.idLong, event.user.isBot)

            override fun onGuildMemberJoin(event: GuildMemberJoinEvent) {
                if (stopping.get() || event.user.isBot) return
                val guild = event.guild.idLong
                val user = event.user.idLong
                val createdMs = event.user.timeCreated.toInstant().toEpochMilli()
                // A member still in Membership Screening gets the welcome message now and the auto-role once they pass it.
                val pending = event.member.isPending
                scope.launch {
                    val ready = app.await()
                    ready.raid.onJoin(guild, createdMs)
                    ready.welcome.onJoin(guild, user, isBot = false, pending = pending)
                }
            }

            override fun onChannelDelete(event: ChannelDeleteEvent) {
                if (stopping.get() || !event.isFromGuild) return
                val guild = event.guild.idLong
                // A deleted ticket thread closes its ticket (JDA reports threads here too); nothing else is tied to a thread.
                if (event.channelType.isThread) {
                    val thread = event.channel.idLong
                    scope.launch { app.await().ticketService.onThreadDeleted(guild, thread) }
                    return
                }
                // The caches name the log channel: invalidate only after the clear committed, else a load in between
                // would cache the deleted channel again.
                scope.launch {
                    dataLifecycle.onChannelDelete(guild, event.channel.idLong) {
                        scanner.invalidate(guild)
                        logSettings.invalidate(guild)
                    }
                }
            }

            override fun onRoleDelete(event: RoleDeleteEvent) {
                if (stopping.get()) return
                scope.launch {
                    dataLifecycle.onRoleDelete(event.guild.idLong, event.role.idLong)
                    // The scanner caches the guild's role-level mapping; a role that had one just lost it.
                    scanner.invalidate(event.guild.idLong)
                }
            }

            // JDA fires the parsed message event first and the raw one right after it (same thread); during an event
            // replay (guild still loading) the raw one is first. MessagePairing joins the two, whichever order.
            override fun onRawGateway(event: RawGatewayEvent) {
                if (event.type == "GUILD_MEMBER_UPDATE") {
                    // Membership Screening passed (the typed pending event needs a cached member, which we don't keep): give the held-back auto-role.
                    if (stopping.get()) return
                    val d = event.payload
                    val guild = d.getUnsignedLong("guild_id", 0L)
                    val user = if (d.hasKey("user")) d.getObject("user").getUnsignedLong("id", 0L) else 0L
                    if (guild == 0L || user == 0L || !d.hasKey("pending")) return
                    if (!app.isCompleted) return
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    val welcome = app.getCompleted().welcome
                    if (welcome.screeningPassedUpdate(guild, user, d.getBoolean("pending"))) {
                        scope.launch { welcome.onScreeningPassed(guild, user, isBot = false) }
                    }
                    return
                }
                val isEdit = when (event.type) {
                    "MESSAGE_CREATE" -> false
                    "MESSAGE_UPDATE" -> true
                    else -> return
                }
                if (stopping.get()) return
                val payload = event.payload
                val data = rawMessageData(payload) ?: return
                launchScans(pairing.raw(isEdit, payload.getUnsignedLong("id"), data))
            }

            // Guild messages are scanned (bots, webhooks, DMs, system messages and non-edits are skipped by the pipeline).
            override fun onMessageReceived(event: MessageReceivedEvent) {
                if (stopping.get() || !event.isFromGuild) return
                if (config.manager.url != null || config.links.listen != null) relayGameMessage(event)
                handleParsed(false, scanMessageOf(event.message))
            }

            override fun onMessageUpdate(event: MessageUpdateEvent) {
                if (stopping.get() || !event.isFromGuild) return
                handleParsed(true, scanMessageOf(event.message))
            }

            override fun onShutdown(event: ShutdownEvent) {
                val code = event.code
                // While build() is still running a failed login shuts JDA down (close code 1000) and
                // build() throws; that exception is the real error, so only remember the event.
                val handleNow = synchronized(lifecycle) {
                    if (!buildDone) earlyShutdown = code
                    buildDone
                }
                if (handleNow) onGatewayEnded(code)
            }

            override fun onGenericCommandInteraction(event: GenericCommandInteractionEvent) {
                // An interaction that races stopAccepting() is dropped on purpose: the bot is going down
                // and the handler scope refuses (or, once idle, cancels) anything launched this late.
                if (stopping.get()) return
                scope.launch { dispatch(app.await(), event) }
            }

            // Modlog card buttons (`scan:`), raid alert buttons (`raid:`), role menu buttons (`rolemenu:`) and the ticket panel
            // button (`ticket:`); the handlers acknowledge within 3 s themselves. Other components are not ours.
            override fun onButtonInteraction(event: ButtonInteractionEvent) {
                if (stopping.get()) return
                when {
                    event.componentId.startsWith(CUSTOM_ID_PREFIX) -> {
                        val press = JdaButtonPress(event)
                        scope.launch { app.await().cardButtons.handle(press) }
                    }
                    event.componentId.startsWith(RAID_ID_PREFIX) -> {
                        val press = JdaButtonPress(event)
                        scope.launch { app.await().raidButtons.handle(press) }
                    }
                    event.componentId.startsWith(ROLE_MENU_ID_PREFIX) -> {
                        val press = JdaPress(event)
                        scope.launch { app.await().roleMenus.handlePress(press) }
                    }
                    event.componentId.startsWith(net.polarsystems.polarbot.commands.SERVER_ACT_PREFIX) ->
                        scope.launch { net.polarsystems.polarbot.commands.handleServerPress(app.await(), event) }
                    event.componentId.startsWith(TICKET_ID_PREFIX) -> {
                        val press = JdaPress(event)
                        scope.launch { app.await().ticketService.handlePress(press) }
                    }
                }
            }

            // /help command: suggestions; Discord drops an autocomplete answer after 3 s, so give up before that.
            override fun onCommandAutoCompleteInteraction(event: CommandAutoCompleteInteractionEvent) {
                if (stopping.get()) return
                scope.launch { withTimeoutOrNull(AUTOCOMPLETE_TIMEOUT_MS) { HelpCommand.autocomplete(event) } }
            }
        }
        return JDABuilder.createLight(token, INTENTS)
            // /steal authorizes with member.getPermissions(channel), which needs per-user overwrites (MEMBER_OVERRIDES).
            .enableCache(CACHE_FLAGS)
            .setMemberCachePolicy(MemberCachePolicy.NONE)
            .setChunkingFilter(ChunkingFilter.NONE)
            .setRawEventsEnabled(true) // RawGatewayEvent: raw message payloads with the member's role ids (see onRawGateway)
            .setEnableShutdownHook(false)
            .addEventListeners(listener, GatewayLogListener(gatewayLog) { stopping.get() })
            .build()
    }

    private suspend fun registerCommands(jda: JDA, plan: RegistrationPlan) {
        if (plan.global.isEmpty() && plan.guild.isEmpty()) {
            log.warn("no commands to register; leaving the application's registered commands untouched")
            return
        }
        val guildId = plan.guildId
        if (guildId != null) {
            try {
                val guild = jda.getGuildById(guildId)
                    ?: throw IllegalStateException("dev guild $guildId not found; is the bot a member?")
                guild.updateCommands().addCommands(plan.guild).submit().await()
                log.info("registered guild commands count={} guild={}", plan.guild.size, guildId)
            } catch (e: Exception) {
                log.error("guild command registration failed; the previously registered guild commands stay", e)
            }
        }
        try {
            jda.updateCommands().addCommands(plan.global).submit().await()
            log.info("registered global commands count={}", plan.global.size)
        } catch (e: Exception) {
            log.error("command registration failed; the previously registered commands stay", e)
        }
    }

    /** A bind or serve failure is logged and only disables the web server; the bot keeps running (as Rust). */
    private fun startWebServer(app: App) {
        // Without OAuth credentials the server still runs when `[web]` is configured, for /status (the callback then answers 503).
        if (!webServerWanted(visibility.secrets != null, config.web)) return
        val bind = config.web.bind
        val jda = app.jda
        val status = { StatusSnapshot(BuildInfo.VERSION, BuildInfo.CHANNEL, startedAt, jda.guildCache.size().toInt(), jda.gatewayPing.takeIf { it >= 0 }) }
        val server = WebServer(CallbackHandler(visibility, app.oauth, tr, jda.selfUser.applicationIdLong), status = status)
        try {
            server.start(InetSocketAddress(bind.address, bind.port))
            webServer = server
        } catch (e: Exception) {
            log.error("web server failed; OAuth authorization and the status page are unavailable until restart error={}", e.toString())
        }
    }

    private fun loadOAuthSecrets(): OAuthSecrets? {
        val secrets = try {
            OAuthSecrets.load()
        } catch (e: IllegalArgumentException) {
            log.warn("OAuth credentials invalid; command visibility sync disabled error={}", e.message)
            null
        }
        if (secrets == null) log.info("OAuth credentials not configured; command visibility sync and the web server are disabled")
        return secrets
    }

    @Volatile private var purgeJob: Job? = null
    @Volatile private var listJobs: List<Job> = emptyList()
    @Volatile private var weeklyJob: Job? = null

    /**
     * After the handler drain: stops the periodic purge, gives fire-and-forget work launched during the
     * drain (modlog posts) up to [ms] to finish, then cancels whatever is left.
     */
    private fun stopBackground(ms: Long) {
        internalApi?.close()
        webServer?.stop() // no new authorizations while the bot goes down
        cards.close() // idle card workers would otherwise hold the join below for their whole idle time
        logger?.close() // likewise the log workers; queued log batches are flushed within the budget
        purgeJob?.cancel()
        runCatching { linkServer?.stop(0, 500) }
        weeklyJob?.cancel()
        listJobs.forEach { it.cancel() }
        val job = background.coroutineContext[Job]
        if (job != null) runBlocking { withTimeoutOrNull(ms) { job.children.toList().joinAll() } }
        background.cancel()
    }

    /** Runs once, never throws; see [runCleanup] for the order and the single deadline. */
    private fun doCleanup() {
        runCleanup(
            log,
            CleanupSteps(
                stopAccepting = { stopping.set(true); scope.stopAccepting(); scanScope.stopAccepting() },
                awaitHandlers = { ms ->
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms)
                    val first = scope.awaitIdle(ms)
                    scanScope.awaitIdle(maxOf(0L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))) && first
                },
                stopBackground = { ms -> stopBackground(ms) },
                shutdownJda = { jda?.shutdown() },
                awaitJda = { ms -> jda?.awaitShutdown(ms, TimeUnit.MILLISECONDS) ?: true },
                forceJda = { jda?.shutdownNow() },
                cancelHandlers = { scope.cancel(); scanScope.cancel() },
                stopWorkers = { ms -> shutdownGifWorkers(ms) },
                closeDb = { ms -> db.close(ms) },
                // Printed here, not by run(): on SIGTERM the hook halts the JVM right after cleanup.
                announceStopped = { if (finalStatus.get() == 0) log.info("stopped") },
            ),
        )
    }
}
