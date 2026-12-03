package net.polarsystems.web.link

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import net.polarsystems.web.config.DiscordConfig
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

const val CANARY_TOKEN = "canary-discord-access-token-Qw8zX"
const val CLIENT_SECRET = "test-client-secret-0123456789"

/** A Discord on a local port: `POST /oauth2/token` and `GET /users/@me`. Keeps the token forms it was sent. */
class FakeDiscord(var userId: String = "4242") : AutoCloseable {
    val tokenForms = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile var refuse = false

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/oauth2/token") { ex ->
            val form = ex.requestBody.readAllBytes().toString(Charsets.UTF_8).split('&').filter { it.isNotEmpty() }
                .associate { it.substringBefore('=').let(::decode) to it.substringAfter('=', "").let(::decode) }
            tokenForms += form
            if (refuse) reply(ex, 400, """{"error":"invalid_grant"}""")
            else reply(ex, 200, """{"access_token":"$CANARY_TOKEN","token_type":"Bearer","expires_in":604800,"scope":"identify"}""")
        }
        createContext("/users/@me") { ex ->
            if (ex.requestHeaders.getFirst("Authorization") != "Bearer $CANARY_TOKEN") reply(ex, 401, "{}")
            else reply(ex, 200, """{"id":"$userId","username":"someone","global_name":"Someone","email":"x@y.example"}""")
        }
        start()
    }

    val base get() = "http://127.0.0.1:${server.address.port}"

    fun config() = DiscordConfig("client-1", "https://account.example/link/discord/callback", apiBase = base)

    fun oauth() = DiscordOAuth(config(), CLIENT_SECRET.toByteArray())

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)

    private fun reply(ex: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    override fun close() = server.stop(0)
}
