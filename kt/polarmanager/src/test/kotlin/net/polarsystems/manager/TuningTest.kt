package net.polarsystems.manager

import net.polarsystems.manager.config.Config
import net.polarsystems.manager.config.ConfigException
import net.polarsystems.manager.config.MANAGER_TUNING
import net.polarsystems.manager.db.LINK_CODE_TTL_SECS
import net.polarsystems.manager.shim.MAX_EVENTS
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TuningTest {
    @AfterTest fun reset() = MANAGER_TUNING.reset()

    @Test fun `defaults are the old constants`() {
        Config.fromToml("")
        assertEquals(300L, LINK_CODE_TTL_SECS)
        assertEquals(32, MAX_EVENTS)
    }

    @Test fun `a setting takes effect, also next to existing scan keys, and a later parse restores defaults`() {
        Config.fromToml("[links]\ncode_ttl_secs = 120\n[scan]\nblock_threshold = 50\nmax_list_bytes = 2000000\n")
        assertEquals(120L, LINK_CODE_TTL_SECS)
        assertEquals(2_000_000L, MANAGER_TUNING["scan.max_list_bytes"])
        Config.fromToml("")
        assertEquals(300L, LINK_CODE_TTL_SECS)
    }

    @Test fun `out of range, wrong type and unknown keys fail`() {
        for (bad in listOf("[links]\ncode_ttl_secs = 901", "[links]\nfails_per_user = 11", "[links]\nfail_window_secs = 599",
            "[limits]\nauth_fail_delay_ms = 100", "[limits]\nmax_events = 0", "[limits]\nmax_events = \"x\"", "[limits]\nnope = 1",
            "[scan]\nmax_list_bytes = 10")) {
            assertFailsWith<ConfigException>(bad) { Config.fromToml(bad) }
        }
    }

    @Test fun `reference page is current`() {
        val page = MANAGER_TUNING.markdown("polarmanager")
        val file = Path.of("../../docs/config-polarmanager.md")
        if (System.getenv("REGEN_DOCS") != null) Files.writeString(file, page)
        assertEquals(page, Files.readString(file))
    }
}
