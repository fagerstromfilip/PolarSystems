package net.polarsystems.polarbot.config

import net.polarsystems.polarbot.commands.CHECK_PER_WINDOW
import net.polarsystems.polarbot.commands.NEW_ACCOUNT_DAYS
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TuningTest {
    @AfterTest fun reset() = BOT_TUNING.reset()

    @Test fun `defaults are the old constants`() {
        Config.fromToml("")
        assertEquals(5, CHECK_PER_WINDOW)
        assertEquals(7L, NEW_ACCOUNT_DAYS)
    }

    @Test fun `a setting takes effect and a later parse restores defaults`() {
        Config.fromToml("[lookup]\nnew_account_days = 14\n[log]\nlevel = \"debug\"\n")
        assertEquals(14L, NEW_ACCOUNT_DAYS)
        Config.fromToml("")
        assertEquals(7L, NEW_ACCOUNT_DAYS)
    }

    @Test fun `out of range, wrong type and unknown keys fail`() {
        for (bad in listOf("[check]\nper_window = 21", "[check]\nper_window = 0", "[check]\nwindow_secs = 59", "[gif]\ncooldown_secs = 0",
            "[runtime]\nshutdown_timeout_secs = 13", "[ocr]\nmax_images = \"3\"", "[gif]\nnope = 1")) {
            assertFailsWith<ConfigException>(bad) { Config.fromToml(bad) }
        }
    }

    @Test fun `reference page is current`() {
        val page = BOT_TUNING.markdown("PolarBot")
        val file = Path.of("../../docs/config-polarbot.md")
        if (System.getenv("REGEN_DOCS") != null) Files.writeString(file, page)
        assertEquals(page, Files.readString(file))
    }
}
