package net.polarsystems.manager

import net.polarsystems.manager.shim.ShimEvent
import net.polarsystems.manager.shim.ShimException
import net.polarsystems.manager.shim.parseEvent
import net.polarsystems.proto.GameId
import net.polarsystems.proto.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ShimGameEventTest {
    private val sw = GameId("stormworks")

    private fun event(r: String) = ((parseEvent(r, sw) as ShimEvent.Msg).message as Message.GameEventMsg).body

    @Test
    fun mapsGameEvent() {
        val e = event("t=game_event&kind=death&text=died&steam_id=76561198000000001&name=Sam")
        assertEquals("death", e.kind.value)
        assertEquals("76561198000000001", e.player?.steam?.value)
        assertEquals("Sam", e.name?.value)
        assertEquals("died", e.text.value)
        event("t=game_event&kind=server_start&text=loaded").let { assertNull(it.player); assertNull(it.name) }
        assertEquals("", event("t=game_event&kind=respawn").text.value)
    }

    @Test
    fun rejectsBadGameEvents() {
        for (bad in listOf("t=game_event&text=x", "t=game_event&kind=Bad%20Kind", "t=game_event&kind=${"a".repeat(33)}", "t=game_event&kind=x&text=${"a".repeat(257)}", "t=game_event&kind=x&steam_id=1")) {
            assertFailsWith<ShimException>(bad) { parseEvent(bad, sw) }
        }
    }
}
