package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LogSettingsTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun effectiveLevelNeedsAChannel() {
        assertEquals(0, LogTarget(9, null).effectiveLevel)
        assertEquals(9, LogTarget(9, 20).effectiveLevel)
        assertEquals(0, LogTarget.OFF.effectiveLevel)
    }

    @Test
    fun settingsCacheHitUntilInvalidated() = runBlocking {
        // Port of settings_cache_hit_until_invalidated.
        val guilds = GuildsRepo(openTempDb(tmp))
        val cache = LogSettingsCache(guilds)
        assertNull(cache.peek(10))
        val first = cache.get(10)
        assertEquals(0, first.effectiveLevel, "no log channel => nothing logged")
        assertEquals(first, cache.peek(10))

        guilds.setLogChannel(10, 20)
        guilds.setLogLevel(10, 9)
        // Still the cached value: no DB read per event.
        assertEquals(first, cache.get(10))
        cache.invalidate(10)
        assertNull(cache.peek(10))
        val fresh = cache.get(10)
        assertEquals(LogTarget(9, 20), fresh)
        assertEquals(9, fresh.effectiveLevel)
        // Other guilds are unaffected.
        assertEquals(0, cache.get(11).effectiveLevel)
    }

    private fun settings(level: Int, channel: Long?) = GuildSettings(1, Locale.EN, channel, level, null)

    @Test
    fun entriesExpireAfterTheTtl() = runBlocking {
        var now = 0L
        val loads = AtomicInteger()
        val cache = LogSettingsCache({ loads.incrementAndGet(); settings(5, 7) }, { now })
        cache.get(1)
        cache.get(1)
        assertEquals(1, loads.get())
        now = LOG_SETTINGS_TTL_MS - 1
        assertEquals(LogTarget(5, 7), cache.peek(1))
        now = LOG_SETTINGS_TTL_MS
        assertNull(cache.peek(1))
        cache.get(1)
        assertEquals(2, loads.get())
    }

    @Test
    fun aLoadThatStartedBeforeAnInvalidationIsNotCached() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var level = 1
        val cache = LogSettingsCache({
            val seen = level
            started.complete(Unit)
            gate.await()
            settings(seen, 7)
        })
        val stale = async { cache.get(1) }
        started.await()
        level = 9 // the database changed while the load was running...
        cache.invalidate(1) // ...and the command invalidated
        gate.complete(Unit)
        assertEquals(LogTarget(1, 7), stale.await()) // the caller of the old load still gets what it read
        assertNull(cache.peek(1)) // but it is not cached
    }

    @Test
    fun aDatabaseErrorLogsNothingAndIsNotCached() = runBlocking {
        val cache = LogSettingsCache({ throw IllegalStateException("db down") })
        assertEquals(LogTarget.OFF, cache.get(1))
        assertNull(cache.peek(1))
    }
}
