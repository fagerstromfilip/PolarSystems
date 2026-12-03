package net.polarsystems.proto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LinkFramesTest {
    private val token = "ab".repeat(32)

    @Test
    fun everyFrameRoundTrips() {
        val frames = listOf(
            LinkFrame.PairBegin("my-server", listOf(Capability.CHAT, Capability.SERVER_READ), "polarmanager 0.8"),
            LinkFrame.PairCode("ABCDEFGHJKLM", 600), LinkFrame.PairOffer("123456789012345678", "Polar \"Bears\"", "42"),
            LinkFrame.PairAccept(token), LinkFrame.PairReject, LinkFrame.PairDone("0123456789abcdef"), LinkFrame.PairError("nope"),
            LinkFrame.LinkHello("0123456789abcdef", token), LinkFrame.LinkWelcome("1"), LinkFrame.LinkDenied, LinkFrame.LinkRevoked,
        )
        for (f in frames) assertEquals(f, decodeLinkFrame(f.encode()), f.toString())
    }

    @Test
    fun strictDecoding() {
        for (bad in listOf(
            "", "[]", "{}", """{"t":"nope"}""", """{"t":"pair_reject","x":1}""", """{"t":"pair_code","code":"abcdefghijkl","expires_secs":1}""",
            """{"t":"pair_code","code":"ABCDEFGHJKL0","expires_secs":1}""", """{"t":"link_hello","link_id":"zz","token":"$token"}""",
            """{"t":"pair_accept","token":"short"}""", """{"t":"pair_begin","manager_name":"Bad Name","grant":[],"software":"x"}""",
            """{"t":"pair_begin","manager_name":"ok","grant":["root"],"software":"x"}""", """{"t":"pair_offer","guild_id":"12a","guild_name":"x","user_id":"1"}""", """{"t":"pair_offer","guild_id":"1","guild_name":"x"}""",
            """{"t":"pair_error","reason":"a\u0000b"}""", """{"t":"pair_error","reason":"${"x".repeat(5000)}"}""",
        )) assertFailsWith<LinkFrameException>(bad.take(60)) { decodeLinkFrame(bad) }
    }

    @Test
    fun codeAlphabetHasNoLookAlikes() {
        assertTrue(linkCodeAlphabet().none { it in "01OI" } && linkCodeAlphabet().length == 32)
        assertTrue(isLinkCode("ABCDEFGHJKLM") && !isLinkCode("ABCDEFGHJKL") && !isLinkCode("abcdefghjklm"))
    }
}
