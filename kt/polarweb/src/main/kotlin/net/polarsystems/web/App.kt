package net.polarsystems.web

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import net.polarsystems.i18n.Translator
import net.polarsystems.web.account.PasswordVerifier
import net.polarsystems.web.account.PendingSignins
import net.polarsystems.web.account.SecondSteps
import net.polarsystems.web.account.accountRoutes
import net.polarsystems.web.account.installTermsGate
import net.polarsystems.web.account.installPageChrome
import net.polarsystems.web.audit.AuditLog
import net.polarsystems.web.config.WebConfig
import net.polarsystems.web.db.Accounts
import net.polarsystems.web.auth.CommonList
import net.polarsystems.web.auth.EmailCodes
import net.polarsystems.web.auth.Handoff
import net.polarsystems.web.auth.HibpPwned
import net.polarsystems.web.auth.PasswordHasher
import net.polarsystems.web.auth.PasswordPolicy
import net.polarsystems.web.auth.RecoveryCodes
import net.polarsystems.web.auth.SecretBox
import net.polarsystems.web.auth.SessionService
import net.polarsystems.web.auth.handoffRoutes
import net.polarsystems.web.auth.sessionCsrfBinding
import net.polarsystems.web.db.Codes
import net.polarsystems.web.db.Factors
import net.polarsystems.web.db.Sessions
import net.polarsystems.web.dash.BotGateway
import net.polarsystems.web.dash.LevelCache
import net.polarsystems.web.dash.dashRoutes
import net.polarsystems.web.dash.ownerRoutes
import net.polarsystems.web.docs.DocsSearch
import net.polarsystems.web.docs.searchRoutes
import net.polarsystems.web.dash.gameRoutes
import net.polarsystems.web.manager.ManagerClient
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.BodyLimit
import net.polarsystems.web.http.CsrfBinding
import net.polarsystems.web.http.CsrfProtection
import net.polarsystems.web.http.ErrorPages
import net.polarsystems.web.http.SecurityHeaders
import net.polarsystems.web.http.installHostRouting
import net.polarsystems.web.limit.Buckets
import net.polarsystems.web.link.DiscordLinks
import net.polarsystems.web.link.DiscordOAuth
import net.polarsystems.web.limit.SigninGuard
import net.polarsystems.web.mail.Mailer
import net.polarsystems.web.mail.SmtpMailer
import net.polarsystems.web.metrics.Metrics
import net.polarsystems.web.metrics.requestMetrics
import io.ktor.server.application.ApplicationStopping
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.http.HttpClient

/** Secret key material read from systemd credentials; later tasks add keys. Never printed. */
class Keys(val session: ByteArray, val device: ByteArray, val audit: ByteArray, val pepper: ByteArray, val totp: ByteArray) {
    override fun toString() = "Keys(redacted)"
}

/** Everything the routes need; later tasks add fields (clients). */
data class Deps(
    val config: WebConfig,
    val clock: () -> Long,
    val tr: Translator,
    val db: Store,
    val keys: Keys,
    val buckets: Buckets = Buckets(clock),
    val signinGuard: SigninGuard = SigninGuard(db, clock, keys.device),
    val sessions: SessionService = SessionService(Sessions(db), clock),
    val handoff: Handoff = Handoff(Sessions(db), clock),
    val passwordPolicy: PasswordPolicy = PasswordPolicy(HibpPwned(HttpClient.newHttpClient(), CommonList())),
    val hasher: PasswordHasher = PasswordHasher(keys.pepper),
    val mailer: Mailer = SmtpMailer(config.mail),
    val emailCodes: EmailCodes = EmailCodes(Codes(db), keys.session, clock),
    val audit: AuditLog = AuditLog(db, clock, keys.audit),
    val accounts: Accounts = Accounts(db),
    val pending: PendingSignins = PendingSignins(clock),
    val factors: Factors = Factors(db),
    val secretBox: SecretBox = SecretBox(keys.totp),
    val recovery: RecoveryCodes = RecoveryCodes(factors, keys.session, clock),
    val secondSteps: SecondSteps = SecondSteps().apply { register(PasswordVerifier(accounts, hasher)) },
    /** Linking a Discord account; null without a `[discord]` table, and then the link routes do not exist. */
    val discord: DiscordOAuth? = null,
    val discordLinks: DiscordLinks = DiscordLinks(db),
    /** PolarBot's internal API; null without a `[bot]` table, and then the dashboard routes do not exist. */
    val botApi: BotGateway? = null,
    val levelCache: LevelCache = LevelCache(clock),
    /** PolarManager (game servers); null without a `[manager]` table, and then the game routes do not exist. */
    val manager: ManagerClient? = null,
    /** The TCP peer of a call; tests replace it, because the test engine's peer is not an IP literal. */
    /** The docs search; null without `[hosts] docs` and `[server] docs_index`, and then `/search` does not exist. */
    val docsSearch: DocsSearch? = null,
    val peerAddress: (ApplicationCall) -> String = { it.request.local.remoteAddress },
    /** Anonymous per-hour request aggregates, flushed to the database every minute and on shutdown. */
    val metrics: Metrics = Metrics(db, clock),
)

fun Application.polarweb(deps: Deps, csrfBinding: CsrfBinding? = sessionCsrfBinding(deps.sessions, deps.config.hosts)) {
    install(RequestLog)
    launch { while (true) { delay(60_000); runCatching { deps.metrics.flush() } } }
    monitor.subscribe(ApplicationStopping) { runCatching { deps.metrics.flush() } }
    install(SecurityHeaders)
    install(ErrorPages) {
        tr = deps.tr
        hosts = deps.config.hosts
    }
    install(requestMetrics(deps.metrics, deps.config.hosts)) // after ErrorPages, so it sees a failure before the error page answers it
    installHostRouting(deps.config.hosts)
    installPageChrome(deps.config.hosts)
    install(BodyLimit)
    install(CsrfProtection) {
        keys = deps.keys
        binding = csrfBinding
    }
    installTermsGate(deps)
    routing {
        get("/healthz") { call.respondText("ok") }
    }
    routing { gameRoutes(deps) }
    routing { ownerRoutes(deps) }
    routing { searchRoutes(deps) }
    routing { dashRoutes(deps) } // before the handoff routes: its `GET /` on the dash host replaces theirs
    routing { handoffRoutes(deps.sessions, deps.handoff, deps.config.hosts) }
    routing { accountRoutes(deps) }
}
