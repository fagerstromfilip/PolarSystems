package net.polarsystems.polarbot.db

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetaTest {
    @TempDir
    lateinit var tmp: Path

    @Test
    fun swapMetaIsCompareAndSwap() {
        val meta = MetaRepo(openTempDb(tmp))
        assertNull(meta.get("k"))
        assertTrue(meta.swap("k", null, "1"))
        assertFalse(meta.swap("k", null, "2"), "already set: an insert-if-missing loses")
        assertEquals("1", meta.get("k"))
        assertFalse(meta.swap("k", "0", "2"), "wrong expectation loses")
        assertTrue(meta.swap("k", "1", "2"), "the right one wins once")
        assertFalse(meta.swap("k", "1", "3"))
        assertEquals("2", meta.get("k"))
        assertNull(meta.get("other"))
    }
}
