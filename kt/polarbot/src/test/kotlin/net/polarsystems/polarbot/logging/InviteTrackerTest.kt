package net.polarsystems.polarbot.logging

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InviteTrackerTest {
    private fun map(vararg v: Pair<String, Long>) = v.toMap()

    @Test
    fun inviteAttributionNeedsExactlyOneIncrease() {
        val old = map("a" to 1, "b" to 5)
        assertEquals("a", attributeInvite(old, map("a" to 2, "b" to 5)))
        // A new code counts from 0.
        assertEquals("c", attributeInvite(old, map("a" to 1, "b" to 5, "c" to 1)))
        assertNull(attributeInvite(old, old))
        assertNull(attributeInvite(old, map("a" to 2, "b" to 6)))
        // A one-use invite that was used up disappears: unknown.
        assertNull(attributeInvite(old, map("b" to 5)))
    }

    private class Fake(var next: InviteFetch) : InviteSource {
        var calls = 0
        override suspend fun fetch(guild: Long): InviteFetch {
            calls++
            return next
        }
    }

    @Test
    fun firstJoinOnlyLearnsTheCountsThenJoinsAreAttributed() = runBlocking {
        val src = Fake(InviteFetch.Ok(map("a" to 1)))
        val t = InviteTracker(src)
        assertNull(t.onJoin(10), "no baseline yet")
        src.next = InviteFetch.Ok(map("a" to 2))
        assertEquals("a", t.onJoin(10))
        src.next = InviteFetch.Ok(map("a" to 2))
        assertNull(t.onJoin(10), "no increase")
        assertEquals(3, src.calls)
    }

    @Test
    fun createdAndDeletedKeepTheBaselineInStep() = runBlocking {
        val src = Fake(InviteFetch.Ok(map("a" to 1)))
        val t = InviteTracker(src)
        t.created(10, "ignored") // no baseline: nothing to do
        t.onJoin(10)
        t.created(10, "new")
        src.next = InviteFetch.Ok(map("a" to 1, "new" to 1))
        assertEquals("new", t.onJoin(10), "a created invite starts at 0")
        t.deleted(10, "new")
        src.next = InviteFetch.Ok(map("a" to 1, "new" to 1))
        assertEquals("new", t.onJoin(10), "a deleted code that reappears counts from 0 again")
    }

    @Test
    fun failuresBackOffAndRecover() = runBlocking {
        var now = 0L
        val src = Fake(InviteFetch.Failed(1000))
        val t = InviteTracker(src) { now }
        assertNull(t.onJoin(10))
        now = 999
        assertNull(t.onJoin(10))
        assertEquals(1, src.calls, "no new request inside the back-off")
        now = 1000
        src.next = InviteFetch.Ok(map("a" to 1))
        assertNull(t.onJoin(10))
        assertEquals(2, src.calls)
        src.next = InviteFetch.Ok(map("a" to 2))
        assertEquals("a", t.onJoin(10))
    }

    @Test
    fun oneFetchAtATimePerGuild() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val t = InviteTracker(InviteSource { _ ->
            calls++
            gate.await()
            InviteFetch.Ok(map("a" to 1))
        })
        val first = async { t.onJoin(10) }
        yield()
        assertNull(t.onJoin(10), "a join during a fetch stays unattributed")
        assertEquals(1, calls)
        gate.complete(Unit)
        assertNull(first.await())
    }

    @Test
    fun aCancelledFetchDoesNotLeaveTheGuildBusy() = runBlocking {
        var fail = true
        val t = InviteTracker(InviteSource { _ ->
            if (fail) throw CancellationException("stop")
            InviteFetch.Ok(map("a" to 1))
        })
        try {
            t.onJoin(10)
        } catch (_: CancellationException) {
        }
        fail = false
        assertNull(t.onJoin(10)) // fetches again (not busy); baseline learned
        assertNull(t.onJoin(10))
    }

    @Test
    fun forgetDropsTheBaseline() = runBlocking {
        val src = Fake(InviteFetch.Ok(map("a" to 1)))
        val t = InviteTracker(src)
        t.onJoin(10)
        t.forget(10)
        src.next = InviteFetch.Ok(map("a" to 2))
        assertNull(t.onJoin(10), "a rejoined guild starts without a baseline")
    }

    @Test
    fun theBaselineIsBoundedPerGuild() = runBlocking {
        val many = (1..MAX_INVITES_PER_GUILD).associate { "c$it" to 0L }
        val src = Fake(InviteFetch.Ok(many))
        val t = InviteTracker(src)
        t.onJoin(10)
        t.created(10, "overflow") // not remembered
        src.next = InviteFetch.Ok(many + ("overflow" to 1L))
        // Not in the baseline either way, so it counts from 0: still attributed, the bound only limits memory.
        assertEquals("overflow", t.onJoin(10))
    }
}
