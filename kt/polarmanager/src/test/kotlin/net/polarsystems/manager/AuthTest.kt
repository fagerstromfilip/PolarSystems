package net.polarsystems.manager

import net.polarsystems.manager.auth.AuthSetupException
import net.polarsystems.manager.auth.Clients
import net.polarsystems.manager.config.ClientConfig
import net.polarsystems.manager.platform.SecretException
import net.polarsystems.manager.ratelimit.RateLimits
import net.polarsystems.manager.ratelimit.TokenBucket
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ClientKind
import net.polarsystems.proto.ClientName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

fun tokenFor(name: String) = "$name-token-0123456789abcdefghijklmnopqrstuvwxyz"

/** Every credential `<client>_token` resolves to [tokenFor]`(<client>)`. */
fun fakeSecret(cred: String) = tokenFor(cred.removeSuffix("_token"))

/** Ports of the tests in `auth.rs` and `ratelimit.rs`. */
class AuthTest {
    private fun cfg(name: String, kind: ClientKind) =
        ClientConfig(ClientName(name), kind, listOf(Capability.CHAT, Capability.CHAT), "${name}_token", null, 1, 1)

    @Test
    fun verifiesTokens() {
        val clients = Clients.load(listOf(cfg("bot", ClientKind.BOT), cfg("ps", ClientKind.POLARSCRIPT)), ::fakeSecret)
        val bot = ClientName("bot")
        assertNotNull(clients.verify(bot, tokenFor("bot")))
        assertEquals(listOf(Capability.CHAT), clients.verify(bot, tokenFor("bot"))!!.capabilities)
        assertNull(clients.verify(bot, tokenFor("ps")))
        assertNull(clients.verify(bot, ""))
        assertNull(clients.verify(ClientName("nobody"), tokenFor("nobody")))
        assertEquals("ps", clients.verifyAny(ClientKind.POLARSCRIPT, tokenFor("ps"))?.name?.value)
        // The bot's token is not a PolarScript token.
        assertNull(clients.verifyAny(ClientKind.POLARSCRIPT, tokenFor("bot")))
    }

    @Test
    fun rejectsMissingAndWeakTokens() {
        assertFailsWith<AuthSetupException> { Clients.load(listOf(cfg("bot", ClientKind.BOT))) { throw SecretException("missing $it") } }
        val e = assertFailsWith<AuthSetupException> { Clients.load(listOf(cfg("bot", ClientKind.BOT))) { "short" } }.message!!
        assertTrue("printable ASCII" in e && "short" !in e, e)
    }

    @Test
    fun bucketAllowsBurstThenRefills() {
        val t0 = 0L
        val b = TokenBucket(2, 3, t0)
        repeat(3) { assertTrue(b.tryTake(1, t0)) }
        assertFalse(b.tryTake(1, t0))
        // 2 tokens per second: after half a second one more.
        assertTrue(b.tryTake(1, t0 + 500_000_000))
        assertFalse(b.tryTake(1, t0 + 500_000_000))
        // Never more than the burst.
        assertTrue(b.tryTake(3, t0 + 100_000_000_000))
        assertFalse(b.tryTake(1, t0 + 100_000_000_000))
        assertFalse(b.tryTake(4, t0 + 200_000_000_000))
    }

    @Test
    fun limitsArePerClient() {
        val limits = RateLimits()
        val a = ClientName("a")
        val b = ClientName("b")
        assertTrue(limits.check(a, 1, 1, 1, 0))
        assertFalse(limits.check(a, 1, 1, 1, 0))
        assertTrue(limits.check(b, 1, 1, 1, 0))
    }
}
