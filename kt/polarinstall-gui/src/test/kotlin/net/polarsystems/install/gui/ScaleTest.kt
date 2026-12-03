package net.polarsystems.install.gui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScaleTest {
    private fun env(vararg p: Pair<String, String>): (String) -> String? = p.toMap()::get
    private val none: (List<String>) -> String? = { null }

    @Test fun gdkScale() = assertEquals(2.0, uiScale(env("GDK_SCALE" to "2"), none))
    @Test fun gdkTimesDpiScale() = assertEquals(3.0, uiScale(env("GDK_SCALE" to "2", "GDK_DPI_SCALE" to "1.5"), none))
    @Test fun xftDpi() = assertEquals(1.5, uiScale(env()) { if (it[0] == "xrdb") "Xft.antialias:\t1\nXft.dpi:\t144\n" else null })
    @Test fun gsettings() = assertEquals(1.25, uiScale(env()) { if (it[0] == "gsettings") "1.25\n" else null })
    @Test fun nothing() = assertNull(uiScale(env(), none))
    @Test fun garbage() = assertNull(uiScale(env("GDK_SCALE" to "x", "GDK_DPI_SCALE" to "-1")) { if (it[0] == "xrdb") "Xft.dpi: abc" else "zzz" })

    @Test fun wineByPrefix() = assertTrue(isWine(env("WINEPREFIX" to "/x"), none))
    @Test fun wineByRegistry() = assertTrue(isWine(env()) { "HKEY_CURRENT_USER\\Software\\Wine" })
    @Test fun notWine() = assertFalse(isWine(env(), none))
    @Test fun blankPrefixIsNotWine() = assertFalse(isWine(env("WINEPREFIX" to " "), none))
}
