package net.polarsystems.web.support

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.Keys
import net.polarsystems.web.account.FactorKind
import net.polarsystems.web.account.SecondStepVerifier
import net.polarsystems.web.account.awaitMails
import net.polarsystems.web.account.stepForm
import net.polarsystems.web.auth.PasswordHasher
import net.polarsystems.web.auth.PasswordPolicy
import net.polarsystems.web.auth.PwnedCheck
import net.polarsystems.web.db.Store
import net.polarsystems.web.http.HOST
import net.polarsystems.web.http.hostRoute
import net.polarsystems.web.http.testConfig
import net.polarsystems.web.mail.Mail
import net.polarsystems.web.mail.MailKind
import net.polarsystems.web.mail.Mailer
import net.polarsystems.web.polarweb
import net.polarsystems.webui.Site
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** A mail "server" that keeps what was sent. */
open class RecordingMailer : Mailer {
    val sent = CopyOnWriteArrayList<Mail>()
    override fun send(msg: Mail) {
        sent += msg
    }
}

/** A typed second factor for tests: accepts exactly [code] from `accounts`. */
class FakeFactor(override val kind: FactorKind, private val code: String = "123456") : SecondStepVerifier {
    val accounts = CopyOnWriteArrayList<List<Byte>>()
    fun enable(id: ByteArray) { accounts += id.toList() }
    override fun enabledFor(accountId: ByteArray) = accountId.toList() in accounts
    override suspend fun verify(accountId: ByteArray, call: ApplicationCall) = stepForm(call)[kind.field!!] == code
}

const val DOCS_HOST = "docs.example"
const val GOOD_PASSWORD = "Vx8#kQ2!mZr7@bTn4"
const val GOOD_PASSWORD_2 = "Hd5\$wN3&yLp9!cFa6"
private const val TEST_UA = "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0"
private val CSRF_INPUT = Regex("""name="_csrf" value="[^"]*"""")

/** The page body with the CSRF token blanked, for comparing pages. */
fun String.withoutCsrf() = replace(CSRF_INPUT, "name=\"_csrf\" value=\"\"")

/** A cookie-keeping client that posts forms the way a browser does (host, origin, CSRF token). */
class Browser(
    private val client: HttpClient,
    private val ip: String? = null,
    private val waitForMail: Boolean = true,
    private val host: String = HOST,
    val cookies: LinkedHashMap<String, String> = LinkedHashMap(),
) {
    /** The same browser (cookies and all) on another host, e.g. the dash. */
    fun on(otherHost: String) = Browser(client, ip, waitForMail, otherHost, cookies)

    private fun HttpRequestBuilder.common() {
        header(HttpHeaders.Host, host)
        header(HttpHeaders.UserAgent, TEST_UA)
        ip?.let { header("X-Real-IP", it) }
        if (cookies.isNotEmpty()) header(HttpHeaders.Cookie, cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
    }

    private fun absorb(r: HttpResponse): HttpResponse {
        if (waitForMail) runBlocking { awaitMails() } // mails go out in the background; tests look at them right after a response
        for (line in r.headers.getAll(HttpHeaders.SetCookie).orEmpty()) {
            val name = line.substringBefore("=")
            val value = line.substringAfter("=").substringBefore(";")
            if (line.contains("Max-Age=0", ignoreCase = true)) cookies.remove(name) else cookies[name] = value
        }
        return r
    }

    suspend fun get(path: String): HttpResponse = absorb(client.get(path) { common() })

    suspend fun csrf(page: String): String =
        Regex("""name="_csrf" value="([^"]*)"""").find(get(page).bodyAsText())?.groupValues?.get(1) ?: error("no CSRF field on $page")

    suspend fun postWith(path: String, token: String, fields: List<Pair<String, String>>): HttpResponse = absorb(
        client.post(path) {
            common()
            header(HttpHeaders.Origin, "https://$host")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody((listOf("_csrf" to token) + fields).joinToString("&") { "${it.first.encodeURLParameter()}=${it.second.encodeURLParameter()}" })
        },
    )

    /** Fetches [from] for a token, then posts. */
    suspend fun post(path: String, vararg fields: Pair<String, String>, from: String = path): HttpResponse =
        postWith(path, csrf(from), fields.toList())

    fun has(name: String) = name in cookies
}

class AccountEnv(
    val deps: Deps, val mailer: RecordingMailer, private val clock: AtomicLong, private val builder: ApplicationTestBuilder,
    /** Where the database lives, for tests that look through it. */
    val dbDir: java.nio.file.Path,
) {
    var now: Long
        get() = clock.get()
        set(v) = clock.set(v)

    fun browser(ip: String? = null, waitForMail: Boolean = true) = Browser(builder.createClient { followRedirects = false }, ip, waitForMail)

    /** Inserts an account directly (verified unless [verified] is false); returns its id. */
    fun createAccount(email: String, name: String = "Tester", password: String = GOOD_PASSWORD, verified: Boolean = true): ByteArray {
        val id = ByteArray(16).also(java.security.SecureRandom()::nextBytes)
        val hash = runBlocking { deps.hasher.hash(password) }
        deps.accounts.insert(id, email.lowercase(), email, name, now, hash)
        if (verified) deps.accounts.markVerified(id, now)
        deps.accounts.acceptTerms(id, net.polarsystems.web.account.TERMS_VERSION, now)
        return id
    }

    fun kinds(): List<MailKind> = mailer.sent.map { m -> MailKind.entries.first { deps.tr.t(Locale.EN, "web-mail-${it.key}-subject") == m.subject } }

    fun codeOf(mail: Mail) = Regex("""\b(\d{8})\b""").find(mail.text)!!.groupValues[1]

    fun tokenOf(mail: Mail) = Regex("""token=([A-Za-z0-9_-]+)""").find(mail.text)!!.groupValues[1]
}

/** Runs [block] against the whole app with a fake mailer, a movable clock, a fast hasher and no network. */
fun accountApp(
    probes: Route.() -> Unit = {},
    mailer: RecordingMailer = RecordingMailer(),
    discord: net.polarsystems.web.link.DiscordOAuth? = null,
    botApi: net.polarsystems.web.dash.BotGateway? = null,
    manager: net.polarsystems.web.manager.FakeManager? = null,
    canControl: Boolean = true,
    controlTimeoutMs: Long = 20_000,
    /** The docs search index; with it the docs host `docs.example` exists. */
    docsIndex: java.nio.file.Path? = null,
    block: suspend AccountEnv.() -> Unit,
) {
    val dir = Files.createTempDirectory("polarweb-account")
    val store = Store.open(dir.resolve("polarweb.db"))
    val clock = AtomicLong(1_700_000_000_000L)
    val keys = Keys(ByteArray(32) { 7 }, ByteArray(32) { 8 }, ByteArray(32) { 9 }, ByteArray(32) { 4 }, ByteArray(32) { 5 })
    val managerConfig = net.polarsystems.web.config.ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", canControl)
    val managerClient = manager?.let {
        net.polarsystems.web.manager.ManagerClient(managerConfig, net.polarsystems.web.manager.TEST_TOKEN.toByteArray(), { clock.get() }, it, controlTimeoutMs)
    }
    val baseConfig = if (docsIndex == null) testConfig else testConfig.copy(hosts = testConfig.hosts.copy(docs = DOCS_HOST), docsIndex = docsIndex)
    val deps = Deps(
        if (manager == null) baseConfig else baseConfig.copy(manager = managerConfig), { clock.get() }, Translator(Resources.NAMES + Resources.WEB_NAMES), store, keys,
        passwordPolicy = PasswordPolicy(object : PwnedCheck { override suspend fun isPwned(password: String) = false }),
        hasher = PasswordHasher(keys.pepper, memoryKib = 8192),
        mailer = mailer,
        peerAddress = { "127.0.0.1" },
        discord = discord,
        botApi = botApi,
        manager = managerClient,
        docsSearch = docsIndex?.let { net.polarsystems.web.docs.DocsSearch(it, { clock.get() }) },
    )
    try {
        testApplication {
            application {
                polarweb(deps)
                routing { hostRoute(Site.ACCOUNT) { probes() } }
            }
            AccountEnv(deps, mailer, clock, this, dir).block()
        }
    } finally {
        managerClient?.close()
        store.close()
    }
}
