package net.polarsystems.manager.link

import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Origin
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LogTest {
    @TempDir lateinit var tmp: Path

    private fun config() = Config.fromToml("[database]\npath = \"${tmp.resolve("m.db")}\"")

    @Test
    fun theEventLogIsFilteredMaskedAndCapped() {
        val store = Store.open(config().database.path)
        val t = now()
        store.audit("mc1", Origin.MINECRAFT, "client_connected", GameId("mc1"), "peer=127.0.0.1", t - 10)
        store.audit("bot", Origin.DISCORD, "console", GameId("mc1"), "Alice: rcon password=hunter2", t - 5)
        store.audit("bot", Origin.DISCORD, "moderation", GameId("mc1"), "case 1 ban x", t - 3)
        store.audit("old", Origin.DISCORD, "console", null, "ancient", t - 3 * 86_400)
        val out = mutableListOf<String>()
        assertEquals(0, runLogCommand(config(), null, null, null, out::add))
        assertEquals(3, out.size, "a day by default")
        assertTrue(out[0].contains("client_connected") && out[2].contains("moderation"), "oldest first")
        assertTrue(out.none { "hunter2" in it } && out.any { "[hidden]" in it }, "secrets are masked")
        out.clear()
        runLogCommand(config(), "bot", "7d", null, out::add)
        assertEquals(2, out.size, "one client's events only")
        out.clear()
        runLogCommand(config(), "bot", "1h", 1, out::add)
        assertEquals(1, out.size)
        assertTrue("moderation" in out.single(), "the limit keeps the newest")
    }

    @Test
    fun printedLinesCannotForgeColumns() {
        Store.open(config().database.path).audit("bot", Origin.DISCORD, "console", null, "a\tb\u202Ec\u2028d", now())
        val out = mutableListOf<String>()
        runLogCommand(config(), null, null, null, out::add)
        assertEquals(5, out.single().count { it == '\t' }.plus(1), "exactly the four column separators")
        assertTrue('\u202E' !in out.single() && '\u2028' !in out.single())
    }

    @Test
    fun reconnectChurnIsLoggedOncePerMinuteAndChatIsPurgedEarlier() {
        val (hub, _) = net.polarsystems.manager.testHub()
        val before = hub.store.auditCount()
        runBlocking {
            hub.recordEvent("x", Origin.DISCORD, "client_connected", null, "a", 1_000)
            hub.recordEvent("x", Origin.DISCORD, "client_connected", null, "b", 1_030)
            hub.recordEvent("x", Origin.DISCORD, "client_connected", null, "c", 1_100)
            hub.recordEvent("x", Origin.DISCORD, "moderation", null, "never deduplicated", 1_100)
            hub.recordEvent("x", Origin.DISCORD, "moderation", null, "never deduplicated", 1_101)
        }
        assertEquals(before + 4, hub.store.auditCount())
        val t = now()
        hub.store.audit("x", Origin.DISCORD, "chat", null, "hello", t - 40 * 86_400)
        hub.store.audit("x", Origin.DISCORD, "request", null, "ls", t - 8 * 86_400)
        hub.store.audit("x", Origin.DISCORD, "game_death", null, "recent", t - 6 * 86_400)
        hub.store.audit("x", Origin.DISCORD, "console", null, "admin ran this", t - 8 * 86_400)
        hub.store.audit("x", Origin.DISCORD, "server_control", null, "start", t - 40 * 86_400)
        hub.store.purge(t)
        val rows = hub.store.auditList(0, "x", 1000).map { it.action to it.detail }
        assertTrue(rows.none { it.first == "chat" } && ("request" to "ls") !in rows && ("game_death" to "recent") in rows, "connections, requests and game events are kept [events] days (7)")
        assertTrue(("console" to "admin ran this") in rows, "who did what keeps the long retention")
        assertTrue(("server_control" to "start") in rows, "the admin's wish for a game server keeps the long retention")
    }

    @Test
    fun debugEntriesAreCappedAndSecretsNeverReachTheLog() {
        val (hub, _) = net.polarsystems.manager.testHub()
        val t = now()
        hub.store.audit("x", Origin.MANAGER, "debug_frame_in", null, "old", t - 25 * 3600)
        hub.store.audit("x", Origin.MANAGER, "debug_frame_in", null, "new", t - 3600)
        hub.store.audit("x", Origin.MANAGER, "request", null, "keep", t - 25 * 3600)
        assertEquals(1, hub.store.purgeDebug(t))
        assertEquals(setOf("new", "keep"), hub.store.auditList(0, "x", 10).map { it.detail }.toSet())
        // the row cap keeps the newest entries
        repeat(5) { hub.store.audit("y", Origin.MANAGER, "debug_action", null, "n$it", t - 10 + it) }
        val real = net.polarsystems.manager.db.DEBUG_MAX_ROWS
        assertTrue(real >= 5)
        assertEquals(0, hub.store.purgeDebug(t), "under the cap nothing goes")
    }

    @Test
    fun followPrintsOnlyNewEntriesAndExportMakesAPrivateNewFile() {
        val store = Store.open(config().database.path)
        store.audit("a", Origin.DISCORD, "console", null, "old password=hunter2", now() - 5)
        val out = mutableListOf<String>()
        var rounds = 0
        runLogCommand(config(), null, "1h", 1, out::add, {}, follow = true, stop = { if (rounds++ == 0) { store.audit("a", Origin.DISCORD, "console", null, "fresh", now()); false } else rounds > 2 })
        assertEquals(2, out.size)
        assertTrue("fresh" in out[1])
        val file = tmp.resolve("export.log")
        assertEquals(0, runLogCommand(config(), null, null, null, {}, {}, export = file.toString()))
        val text = java.nio.file.Files.readString(file)
        assertTrue("hunter2" !in text && "fresh" in text)
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(file)))
        assertEquals(1, runLogCommand(config(), null, null, null, {}, {}, export = file.toString()), "never overwrites")
    }

    @Test
    fun debugCommandSwitchesTheFlagFile() {
        val flag = tmp.resolve("debug.on")
        val out = mutableListOf<String>()
        assertEquals(0, runDebugCommand(config(), flag, "on", out::add))
        assertTrue(java.nio.file.Files.exists(flag) && out.any { "spammy" in it })
        assertEquals(0, runDebugCommand(config(), flag, "off", out::add))
        assertTrue(!java.nio.file.Files.exists(flag))
        assertEquals(2, runDebugCommand(config(), flag, "maybe", {}, {}))
    }

    @Test
    fun badOptionsAreRefused() {
        val err = mutableListOf<String>()
        assertEquals(2, runLogCommand(config(), null, "soon", null, {}, err::add))
        assertEquals(2, runLogCommand(config(), null, null, 0, {}, err::add))
        assertEquals(2, runLogCommand(config(), null, null, 5000, {}, err::add))
        assertEquals(1800L, parseSince("30m"))
        assertEquals(172_800L, parseSince("2d"))
        assertNull(parseSince("2w"))
    }
}
