package net.polarsystems.web.manager

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.polarsystems.proto.Capability
import net.polarsystems.proto.ControlAction
import net.polarsystems.proto.GameState
import net.polarsystems.proto.LinkPlatform
import net.polarsystems.proto.Message
import net.polarsystems.web.config.ManagerConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManagerClientTest {
    private val steam = "76561198000000001"

    private fun with(canControl: Boolean = true, block: suspend kotlinx.coroutines.CoroutineScope.(ManagerClient, FakeManager) -> Unit) = FakeManager().use { fake ->
        fake.addGame("mc1")
        fake.addGame("mc2")
        val client = ManagerClient(ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", canControl), TEST_TOKEN.toByteArray(), connector = fake)
        try {
            runBlocking { block(client, fake) }
        } finally {
            client.close()
        }
    }

    @Test fun `the hello is kind web with the token and exactly the configured capabilities`() = with(canControl = false) { client, fake ->
        client.games()
        val hello = fake.hellos.single()
        assertEquals(setOf(Capability.SERVER_READ, Capability.LINK_CONFIRM, Capability.LINK_REMOVE), hello.capabilities.toSet())
        assertEquals(TEST_TOKEN, hello.token.expose())
        assertFalse(hello.toString().contains(TEST_TOKEN))
    }

    @Test fun `with can_control the hello also asks for server_control`() = with { client, fake ->
        client.games()
        assertTrue(Capability.SERVER_CONTROL in fake.hellos.single().capabilities)
    }

    @Test fun `control is refused locally when can_control is off`() = with(canControl = false) { client, fake ->
        assertFailsWith<IllegalStateException> { client.control("mc1", ControlAction.START) }
        assertTrue(fake.controls.isEmpty())
    }

    @Test fun `replies that arrive out of order go to the right callers`() = with { client, fake ->
        fake.validCodes += "1234567890"
        // The first request is answered last.
        fake.delayMs = { m -> if (m is Message.ServerControlMsg && m.body.action == ControlAction.START) 600 else if (m is Message.LinkConfirmMsg) 300 else 0 }
        val start = async { client.control("mc1", ControlAction.START) }
        val confirm = async { client.linkConfirm(1234L, "1234567890") }
        val status = async { client.status("mc2") }
        val bad = async { client.linkConfirm(1234L, "0987654321") }
        val (s, c, st, b) = listOf(start, confirm, status, bad).awaitAll()
        assertEquals("mc1", (s as net.polarsystems.proto.ServerStatus).game.value)
        assertEquals(GameState.STARTING, s.state)
        assertEquals(true, c)
        assertEquals("mc2", (st as net.polarsystems.proto.ServerStatus).game.value)
        assertEquals(GameState.STOPPED, st.state)
        assertEquals(false, b)
    }

    @Test fun `typed answers for games, log lines, my data, link and unlink`() = with { client, fake ->
        fake.logs["mc1"] = listOf("one", "two", "three")
        fake.link(77, LinkPlatform.STORMWORKS, steam)
        assertEquals(listOf("mc1", "mc2"), client.games().map { it.id.value })
        assertEquals(listOf("two", "three"), client.logTail("mc1", 2))
        assertEquals(steam, client.myData(77).links.single().account.value)
        assertFalse(client.linkRemove(77, LinkPlatform.MINECRAFT, "00000000-0000-0000-0000-000000000000"))
        assertTrue(client.linkRemove(77, LinkPlatform.STORMWORKS, steam))
        assertTrue(client.myData(77).links.isEmpty())
        assertFailsWith<ManagerNotFound> { client.status("nope") }
        assertFailsWith<ManagerNotFound> { client.logTail("nope", 10) }
        assertFailsWith<ManagerNotFound> { client.status("Not A Game!") } // not even a valid id
    }

    @Test fun `a reconnect follows when the manager drops the connection`() = with { client, fake ->
        client.games()
        assertEquals(1, fake.connects.get())
        fake.drop()
        // The first retry comes after 1 s.
        val deadline = System.nanoTime() + 3_000_000_000L
        while (fake.connects.get() < 2 && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(2, fake.connects.get())
        assertEquals(2, client.games().size)
    }

    @Test fun `no answer gives ManagerUnavailable within 3_5 seconds`() = with { client, fake ->
        client.games() // connected
        fake.silent = true
        val started = System.nanoTime()
        assertFailsWith<ManagerUnavailable> { client.status("mc1") }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(ms in 2_900..3_500, "took $ms ms")
    }

    @Test fun `no connection at all gives ManagerUnavailable within 3_5 seconds`() = FakeManager().use { fake ->
        val failing = ManagerConnector { _, _ -> throw java.io.IOException("refused") }
        val client = ManagerClient(ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", true), TEST_TOKEN.toByteArray(), connector = failing)
        try {
            val started = System.nanoTime()
            assertFailsWith<ManagerUnavailable> { runBlocking { client.games() } }
            assertTrue((System.nanoTime() - started) / 1_000_000 < 3_500)
        } finally {
            client.close()
        }
    }

    @Test fun `a wrong token is never welcomed`() = FakeManager().use { fake ->
        val client = ManagerClient(ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", true), "x".repeat(40).toByteArray(), connector = fake)
        try {
            assertFailsWith<ManagerUnavailable> { runBlocking { client.games() } }
        } finally {
            client.close()
        }
    }

    @Test fun `a late my_data answer is never given to the next caller`() = with { client, fake ->
        fake.link(1, LinkPlatform.STORMWORKS, steam)
        fake.link(2, LinkPlatform.STORMWORKS, "76561198000000002")
        client.games()
        // The answer for person 1 comes after the client gave up.
        fake.delayMs = { m -> if (m is Message.MyDataMsg) 3_300 else 0 }
        assertFailsWith<ManagerUnavailable> { client.myData(1) }
        fake.delayMs = { 0 }
        val second = client.myData(2)
        assertEquals("76561198000000002", second.links.single().account.value)
        Thread.sleep(700) // the stale frame arrives meanwhile, on a connection the client has already dropped
        assertEquals("76561198000000002", client.myData(2).links.single().account.value)
    }

    @Test fun `the token never reaches the log`() {
        val captured = net.polarsystems.web.support.SecretCanary.capture {
            with { client, _ -> client.games() }
            FakeManager().use { fake ->
                val client = ManagerClient(ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", true), "y".repeat(40).toByteArray(), connector = fake)
                try { assertFailsWith<ManagerUnavailable> { runBlocking { client.games() } } } finally { client.close() }
            }
        }
        assertTrue(captured.contains("event=manager-connected"), captured)
        assertFalse(captured.contains(TEST_TOKEN) || captured.contains("y".repeat(40)), captured)
    }

    @Test fun `a cancelled my_data request never leaks its late answer to the next caller`() = with { client, fake ->
        fake.link(1, LinkPlatform.STORMWORKS, steam)
        fake.link(2, LinkPlatform.STORMWORKS, "76561198000000002")
        client.games()
        fake.delayMs = { m -> if (m is Message.MyDataMsg) (if (m.body.discord.value == "1") 300L else 600L) else 0L }
        val first = async { client.myData(1) }
        kotlinx.coroutines.delay(100)
        first.cancel()
        // Sent at once on the same connection if it were kept: person 1's late answer would arrive first.
        assertEquals("76561198000000002", client.myData(2).links.single().account.value)
    }

    @Test fun `a connection lost between registering and sending cannot leak into the next caller`() = with { client, fake ->
        fake.link(1, LinkPlatform.STORMWORKS, steam)
        fake.link(2, LinkPlatform.STORMWORKS, "76561198000000002")
        client.games()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        fake.gate = gate
        val first = async { runCatching { client.myData(1) } }
        kotlinx.coroutines.delay(200) // the waiter is registered and the send is stuck on the first connection
        fake.drop()
        val deadline = System.nanoTime() + 3_000_000_000L
        while (fake.connects.get() < 2 && System.nanoTime() < deadline) Thread.sleep(50)
        fake.gate = null
        gate.complete(Unit)
        assertTrue(first.await().exceptionOrNull() is ManagerUnavailable)
        assertEquals("76561198000000002", client.myData(2).links.single().account.value)
    }

    @Test fun `an anonymous timeout does not make other control calls look unavailable, they are unknown`() = with { client, fake ->
        client.games()
        fake.delayMs = { m -> if (m is Message.ServerControlMsg && m.body.action == ControlAction.START) 8_000L else if (m is Message.MyDataMsg) 5_000L else 0L }
        val control = async { runCatching { client.control("mc1", ControlAction.START) } }
        kotlinx.coroutines.delay(200)
        assertFailsWith<ManagerUnavailable> { client.myData(1) } // times out after 3 s and drops the connection
        assertTrue(control.await().exceptionOrNull() is ManagerTimeout)
    }

    @Test fun `the reconnect loop survives a manager that never welcomes`() = FakeManager().use { fake ->
        fake.noWelcome = true
        val client = ManagerClient(ManagerConfig("ws://fake.invalid/v1/ws", "polarweb", true), TEST_TOKEN.toByteArray(), connector = fake, helloTimeoutMs = 300)
        try {
            val deadline = System.nanoTime() + 4_000_000_000L
            while (fake.connects.get() < 2 && System.nanoTime() < deadline) Thread.sleep(50)
            assertTrue(fake.connects.get() >= 2, "no second attempt")
            fake.noWelcome = false
            fake.addGame("mc1")
            val deadline2 = System.nanoTime() + 8_000_000_000L
            var games = emptyList<String>()
            while (games.isEmpty() && System.nanoTime() < deadline2) {
                games = try { runBlocking { client.games() }.map { it.id.value } } catch (_: ManagerUnavailable) { emptyList() }
            }
            assertEquals(listOf("mc1"), games)
        } finally {
            client.close()
        }
    }

    @Test fun `backoff doubles from 1 s up to 30 s`() {
        assertEquals(listOf(1_000L, 2_000, 4_000, 8_000, 16_000, 30_000, 30_000), generateSequence(1_000L, ::nextBackoff).take(7).toList())
    }
}
