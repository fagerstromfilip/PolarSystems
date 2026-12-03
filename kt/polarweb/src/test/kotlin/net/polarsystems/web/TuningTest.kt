package net.polarsystems.web

import net.polarsystems.web.auth.IDLE_MS
import net.polarsystems.web.config.ConfigException
import net.polarsystems.web.config.WEB_TUNING
import net.polarsystems.web.config.parseConfig
import net.polarsystems.web.db.DEVICE_FREE_FAILS
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TuningTest {
    private val base = """
        [hosts]
        account = "account.example"
        dash = "dash.example"
        [mail]
        from_noreply = "a@example"
        from_security = "s@example"
        account_base_url = "https://account.example"
    """.trimIndent()

    @AfterTest fun reset() = WEB_TUNING.reset()

    @Test fun `defaults are the old constants`() {
        parseConfig(base)
        assertEquals(12L * 3_600_000, IDLE_MS)
        assertEquals(10, DEVICE_FREE_FAILS)
        assertEquals(12, WEB_TUNING["password.min_length"])
    }

    @Test fun `a setting takes effect and a later parse restores defaults`() {
        parseConfig("$base\n[sessions]\nidle_hours = 2\n")
        assertEquals(2L * 3_600_000, IDLE_MS)
        parseConfig(base)
        assertEquals(12L * 3_600_000, IDLE_MS)
    }

    @Test fun `out of range, wrong type and unknown keys fail`() {
        for (bad in listOf("[password]\nmin_length = 11", "[signin]\ndevice_free_fails = 21", "[signin]\nuntrusted_free_fails = 0",
            "[retention]\naudit_days = 30", "[sessions]\nidle_hours = \"x\"", "[sessions]\nnope = 1", "[nosuch]\na = 1")) {
            assertFailsWith<ConfigException>(bad) { parseConfig("$base\n$bad\n") }
        }
    }

    @Test fun `reference page is current`() {
        val page = WEB_TUNING.markdown("polarweb")
        val file = Path.of("../../docs/config-polarweb.md")
        if (System.getenv("REGEN_DOCS") != null) Files.writeString(file, page)
        assertEquals(page, Files.readString(file))
        assertTrue(WEB_TUNING.specs.all { it.default in it.min..it.max })
    }
}
