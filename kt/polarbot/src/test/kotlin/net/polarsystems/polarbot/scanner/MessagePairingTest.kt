package net.polarsystems.polarbot.scanner

import net.dv8tion.jda.api.utils.data.DataObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessagePairingTest {
    private fun parsedMsg(id: Long = 1) = baseMessage(id = id).copy(memberRoles = listOf(5), mentionCount = 0, roleMentionCount = 0, rolesComplete = false)
    private val digest = EditTracker.hash(parsedMsg().content)
    private val raw = RawMessageData(listOf(7, 8), mentions = 3, roleMentions = 2, complete = true, editedAt = null, digest = digest)

    @Test
    fun parsedFirstWaitsForTheRawPayloadThenMerges() {
        val p = MessagePairing()
        val first = p.parsed(false, parsedMsg())
        assertTrue(first.ready.isEmpty())
        assertTrue(first.parked)
        val ready = p.raw(false, 1, raw).single()
        assertFalse(ready.isEdit)
        assertEquals(listOf(7L, 8L), ready.message.memberRoles)
        assertEquals(3, ready.message.mentionCount)
        assertEquals(2, ready.message.roleMentionCount)
        assertTrue(ready.message.rolesComplete)
        assertEquals(0, p.parkedCount())
        assertEquals(0, p.rawCount())
    }

    @Test
    fun rawFirstEventReplayIsScannedAtOnce() {
        val p = MessagePairing()
        assertTrue(p.raw(false, 1, raw).isEmpty())
        assertEquals(1, p.rawCount())
        val result = p.parsed(false, parsedMsg())
        assertFalse(result.parked)
        assertEquals(listOf(7L, 8L), result.ready.single().message.memberRoles)
        assertTrue(result.ready.single().message.rolesComplete)
        assertEquals(0, p.rawCount())
    }

    @Test
    fun aMissingRawPayloadIsReleasedUnmergedAndIncomplete() {
        val p = MessagePairing()
        val token = p.parsed(true, parsedMsg()).token
        val out = p.expire(true, 1, token)!!
        assertTrue(out.isEdit)
        assertFalse(out.message.rolesComplete)
        assertEquals(listOf(5L), out.message.memberRoles)
        assertNull(p.expire(true, 1, token)) // released once
        // A raw payload that shows up after the release is only stashed.
        assertTrue(p.raw(true, 1, raw).isEmpty())
    }

    @Test
    fun anExpiryAfterTheMergeDoesNothing() {
        val p = MessagePairing()
        val token = p.parsed(false, parsedMsg()).token
        p.raw(false, 1, raw)
        assertNull(p.expire(false, 1, token))
    }

    @Test
    fun createAndUpdateAreKeyedApart() {
        val p = MessagePairing()
        p.parsed(false, parsedMsg())
        // The update's payload must not complete the create, and the create's must not complete the update.
        val updateRaw = raw.copy(roles = listOf(99), mentions = 50)
        assertTrue(p.raw(true, 1, updateRaw).isEmpty())
        val create = p.raw(false, 1, raw).single()
        assertEquals(listOf(7L, 8L), create.message.memberRoles)
        assertEquals(3, create.message.mentionCount)
        val edit = p.parsed(true, parsedMsg()).ready.single()
        assertTrue(edit.isEdit)
        assertEquals(listOf(99L), edit.message.memberRoles)
        assertEquals(50, edit.message.mentionCount)
    }

    @Test
    fun aPayloadWithoutAMemberIsIncompleteAndKeepsTheJdaRoles() {
        val p = MessagePairing()
        p.parsed(false, parsedMsg())
        val ready = p.raw(false, 1, RawMessageData(emptyList(), 4, 1, complete = false, editedAt = null, digest = digest)).single()
        assertFalse(ready.message.rolesComplete)
        assertEquals(listOf(5L), ready.message.memberRoles)
        assertEquals(4, ready.message.mentionCount) // the counts are still the payload's
    }

    @Test
    fun rawMessageDataReadsTheGatewayPayload() {
        val full = DataObject.fromJson(
            """{"id":"1","guild_id":"10","member":{"roles":["7","8"]},"mentions":[{"id":"1"},{"id":"2"}],"mention_roles":["7"]}""",
        )
        val parsedFull = rawMessageData(full)!!
        assertEquals(RawMessageData(listOf(7, 8), 2, 1, complete = true, editedAt = null, digest = EditTracker.hash("")), parsedFull)
        val edited = rawMessageData(
            DataObject.fromJson("""{"id":"1","guild_id":"10","content":"hi","edited_timestamp":"2026-10-21T10:01:00.000000+00:00"}"""),
        )!!
        assertEquals(1_792_576_860L, edited.editedAt)
        assertEquals(EditTracker.hash("hi"), edited.digest)
        val noMember = DataObject.fromJson("""{"id":"1","guild_id":"10","mentions":[],"mention_roles":[]}""")
        assertEquals(RawMessageData(emptyList(), 0, 0, complete = false, editedAt = null, digest = EditTracker.hash("")), rawMessageData(noMember))
        val noRoles = DataObject.fromJson("""{"id":"1","guild_id":"10","member":{}}""")
        assertFalse(rawMessageData(noRoles)!!.complete)
        assertNull(rawMessageData(DataObject.fromJson("""{"id":"1","member":{"roles":[]}}""")))
        assertNull(rawMessageData(DataObject.fromJson("""{"id":"1","guild_id":null}""")))
    }

    @Test
    fun bothMapsAreBoundedAndAParkedMessageIsNeverDropped() {
        val p = MessagePairing(maxParked = 3, maxRaw = 3)
        val released = ArrayList<PairedMessage>()
        for (id in 1L..5L) released += p.parsed(false, parsedMsg(id)).ready
        // The two oldest were pushed out and released unmerged.
        assertEquals(listOf(1L, 2L), released.map { it.message.id })
        assertTrue(released.none { it.message.rolesComplete })
        assertEquals(3, p.parkedCount())
        for (id in 10L..15L) p.raw(false, id, raw)
        assertEquals(3, p.rawCount())
    }

    private fun edit(content: String, at: Long) = parsedMsg().copy(content = content, editedAt = at)
    private fun rawFor(content: String, at: Long?, roles: List<Long>, mentions: Long) =
        RawMessageData(roles, mentions, 0, complete = true, editedAt = at, digest = EditTracker.hash(content))

    @Test
    fun anOrphanPartialUpdateIsNotMergedIntoTheNextRealEdit() {
        val p = MessagePairing()
        // An unfurl: JDA fired no parsed event, only the raw one (old content, old edit time).
        assertTrue(p.raw(true, 1, rawFor("hello", 1_000, listOf(1), mentions = 9)).isEmpty())
        // The real edit: parked, not merged with the orphan.
        val result = p.parsed(true, edit("hello v2", 2_000))
        assertTrue(result.parked)
        assertEquals(0, p.rawCount())
        val ready = p.raw(true, 1, rawFor("hello v2", 2_000, listOf(7, 8), mentions = 2)).single()
        assertEquals(listOf(7L, 8L), ready.message.memberRoles)
        assertEquals(2, ready.message.mentionCount)
        assertTrue(ready.message.rolesComplete)
    }

    @Test
    fun aRawFirstReplayWithMatchingTimestampAndContentStillMerges() {
        val p = MessagePairing()
        assertTrue(p.raw(true, 1, rawFor("hello v2", 2_000, listOf(7, 8), mentions = 2)).isEmpty())
        val result = p.parsed(true, edit("hello v2", 2_000))
        assertFalse(result.parked)
        assertEquals(listOf(7L, 8L), result.ready.single().message.memberRoles)
        assertTrue(result.ready.single().message.rolesComplete)
    }

    @Test
    fun aMismatchDiscardsTheStashedEntryAndParks() {
        val p = MessagePairing()
        p.raw(true, 1, rawFor("hello v2", 2_000, listOf(7), mentions = 1))
        // Same text, other edit time: not the same update.
        assertTrue(p.parsed(true, edit("hello v2", 3_000)).parked)
        assertEquals(0, p.rawCount())
        p.raw(true, 2, rawFor("a", 2_000, listOf(7), mentions = 1))
        // Same edit time, other text.
        assertTrue(p.parsed(true, edit("b", 2_000).copy(id = 2)).parked)
        assertEquals(0, p.rawCount())
    }

    @Test
    fun aMismatchingRawPayloadDoesNotReleaseAParkedMessage() {
        val p = MessagePairing()
        p.parsed(true, edit("v2", 2_000))
        assertTrue(p.raw(true, 1, rawFor("v1", 1_000, listOf(1), mentions = 9)).isEmpty())
        assertEquals(1, p.parkedCount())
        assertEquals(1, p.rawCount())
        assertEquals(listOf(7L), p.raw(true, 1, rawFor("v2", 2_000, listOf(7), mentions = 1)).single().message.memberRoles)
    }

    @Test
    fun rawEntriesExpireAndAnOlderTimerCannotReleaseANewerPark() {
        var now = 0L
        val p = MessagePairing(rawTtlMs = 1_000, clock = { now })
        p.raw(false, 1, raw)
        now = 1_000
        p.raw(false, 2, raw) // purges the expired entry
        assertEquals(1, p.rawCount())

        val first = p.parsed(true, edit("a", 1)).token
        val released = p.expire(true, 1, first)!!
        assertEquals(1L, released.message.id)
        val second = p.parsed(true, edit("b", 2)).token
        assertNull(p.expire(true, 1, first)) // the old timer
        assertEquals(1, p.parkedCount())
        assertEquals("b", p.expire(true, 1, second)!!.message.content)
    }
}
