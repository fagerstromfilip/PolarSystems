package net.polarsystems.web.http

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import net.polarsystems.i18n.Resources
import net.polarsystems.i18n.Translator
import net.polarsystems.web.Deps
import net.polarsystems.web.Keys
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.db.Store
import net.polarsystems.web.polarweb
import java.nio.file.Files

const val HOST = "account.example"

val testConfig = parseConfig(
    """
    [hosts]
    account = "account.example"
    dash = "dash.example"
    [mail]
    from_noreply = "a@example"
    from_security = "s@example"
    account_base_url = "https://account.example"
    """.trimIndent(),
)

/** Fixture app: a form page, a passkey page, a form POST, body-limit overrides, a 500 and a handler-ran flag. */
class Fixture(private val binding: CsrfBinding? = null) {
    @Volatile var handlerRan = false

    fun run(block: suspend ApplicationTestBuilder.() -> Unit) {
        val dir = Files.createTempDirectory("polarweb-test")
        val store = Store.open(dir.resolve("polarweb.db"))
        try {
            testApplication {
                application {
                    val deps = Deps(testConfig, { 0L }, Translator(Resources.NAMES + Resources.WEB_NAMES), store, Keys(ByteArray(32) { 7 }, ByteArray(32) { 8 }, ByteArray(32) { 9 }, ByteArray(32) { 4 }, ByteArray(32) { 5 }))
                    polarweb(deps, binding)
                    routing {
                        get("/form") { call.respondText(csrfToken(call)) }
                        route("/passkey") { passkeyPage(); get { call.respondText("pk") } }
                        post("/submit") {
                            handlerRan = true
                            val p = formParams(call, setOf("email", "name"), mapOf("email" to 20, "name" to 10))
                            call.respondText(p.toSortedMap().toString())
                        }
                        route("/api") {
                            bodyLimit(64 * 1024)
                            post { call.respondText(call.receiveText().length.toString()) }
                        }
                        route("/small") {
                            bodyLimit(10)
                            post { call.respondText(call.receiveText()) }
                        }
                        get("/limited") { call.respond(io.ktor.http.HttpStatusCode.TooManyRequests) }
                        get("/boom") { error("secret-value-in-message") }
                    }
                }
                block()
            }
        } finally {
            store.close()
        }
    }
}

fun HttpRequestBuilder.asHost(host: String = HOST) = header(HttpHeaders.Host, host)

/** Value of the named cookie from a response's Set-Cookie headers. */
fun HttpResponse.cookie(name: String): String? =
    headers.getAll(HttpHeaders.SetCookie)?.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")?.substringBefore(";")

suspend fun HttpClient.form(
    path: String,
    body: String,
    cookie: String? = null,
    origin: String? = "https://$HOST",
    extra: HttpRequestBuilder.() -> Unit = {},
): HttpResponse = post(path) {
    asHost()
    if (origin != null) header(HttpHeaders.Origin, origin)
    if (cookie != null) header(HttpHeaders.Cookie, cookie)
    contentType(ContentType.Application.FormUrlEncoded)
    setBody(body)
    extra()
}
