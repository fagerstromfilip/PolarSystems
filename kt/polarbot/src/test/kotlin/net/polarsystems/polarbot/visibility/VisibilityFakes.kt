package net.polarsystems.polarbot.visibility

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.polarsystems.polarbot.config.WebConfig
import net.polarsystems.polarbot.web.OAuthException
import net.polarsystems.polarbot.web.OAuthHttp
import net.polarsystems.polarbot.web.SCOPE
import net.polarsystems.polarbot.web.TokenResponse
import java.util.concurrent.CopyOnWriteArrayList

val TEST_KEY: ByteArray = ByteArray(32) { 3 }

fun testSecrets() = OAuthSecrets("client-secret-value", TEST_KEY)

/** Discord's token endpoint, scripted: each call takes the next answer (a [TokenResponse] or an [OAuthException]). */
class FakeOAuthHttp(vararg answers: Any) : OAuthHttp {
    private val queue = ArrayDeque(answers.toList())
    val calls = CopyOnWriteArrayList<String>()

    private fun next(): TokenResponse = when (val a = queue.removeFirstOrNull() ?: error("no more scripted answers")) {
        is TokenResponse -> a
        is OAuthException -> throw a
        else -> error("bad answer $a")
    }

    override suspend fun exchangeCode(clientId: Long, clientSecret: String, publicUrl: String, code: String): TokenResponse {
        calls += "exchange:$code"
        return next()
    }

    override suspend fun refresh(clientId: Long, clientSecret: String, refreshToken: String): TokenResponse {
        calls += "refresh:$refreshToken"
        return next()
    }
}

fun tokens(refresh: String = "refresh-new", scope: String = SCOPE, access: String = "access-1") =
    TokenResponse(access, refresh, scope, 604_800)

fun testVisibility(
    secrets: OAuthSecrets? = testSecrets(),
    http: OAuthHttp = FakeOAuthHttp(),
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    minIntervalMs: Long = 20,
    runSync: suspend (Long) -> Boolean = { true },
) = VisibilityService(WebConfig(), secrets, scope, runSync, http, minIntervalMs)
