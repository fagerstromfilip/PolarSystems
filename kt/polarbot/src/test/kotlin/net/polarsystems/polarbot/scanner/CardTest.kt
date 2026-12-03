package net.polarsystems.polarbot.scanner

import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.moderation.EMBED_FIELD_MAX
import net.polarsystems.scan.Reason
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the tests of `scanner/card.rs`. */
class CardTest {
    private val tr = Translator()

    private fun input(action: ScanAction) = CardInput(
        guildId = 10, channelId = 20, messageId = 30, authorId = 40, score = 93, action = action,
        content = "free nitro at discord-gift.example",
        reasons = listOf(Reason("scan-reason-guild-blocked", listOf("domain" to "discord-gift.example"))),
        domains = listOf("discord-gift.example", "twitter.com"),
        riskyDomains = listOf("discord-gift.example"),
        extraMessages = 0, pingRoles = listOf(50L), actionError = null, undoable = false,
    )

    /** Discord's embed limits (title 256, 25 fields, name 256, value 1024, 6000 in all), in UTF-16 units as JDA counts. */
    private fun validateEmbed(e: CardEmbed) {
        val title = e.title?.length ?: 0
        var total = title
        assertTrue(title <= 256 && e.fields.size <= 25, "title $title, ${e.fields.size} fields")
        for (f in e.fields) {
            assertTrue(f.name.isNotEmpty() && f.name.length <= 256 && f.value.isNotEmpty() && f.value.length <= EMBED_FIELD_MAX, "field ${f.name}: ${f.value.length}")
            total += f.name.length + f.value.length
        }
        assertTrue(total <= 6000, "total $total")
    }

    private fun field(e: CardEmbed, key: String) = cardField(tr, Locale.EN, e, key)

    @Test
    fun cardEscapesBackticksAndTruncates() {
        val i = input(ScanAction.DELETE).copy(
            content = "```\n@everyone <@1> ``` escape ${"x".repeat(3000)}",
            reasons = (0 until 20).map { n ->
                Reason("scan-reason-masked-link", listOf("shown" to "`$n` @everyone ${"y".repeat(500)}", "domain" to "evil.example"))
            },
            domains = (0 until 40).map { n -> "d$n-${"z".repeat(60)}.example" },
            extraMessages = 4,
        )
        val i2 = i.copy(riskyDomains = listOf(i.domains[39]))
        val e = buildCard(tr, Locale.EN, i2).embed
        validateEmbed(e)

        val content = field(e, "scan-card-field-content")!!
        assertTrue(content.startsWith("```\n") && content.endsWith("\n```"))
        val body = content.substring(4, content.length - 4)
        assertFalse("``" in body, "backtick run left in $body")
        assertFalse("@everyone" in body)
        assertTrue(body.endsWith('…'))

        val reasons = field(e, "scan-card-field-reasons")!!
        assertEquals(MAX_REASONS, reasons.lines().size)
        assertFalse("`0`" in reasons, "user backticks kept: $reasons")

        // Read back: unescaped content (truncated) and whole domain lines only.
        val data = readCard(tr, Locale.EN, e)!!
        assertTrue(data.content.startsWith("```\n@everyone <@1> ``` escape xxx"))
        assertTrue(data.domains.isNotEmpty() && data.domains.size < 40)
        assertTrue(data.domains.all { it.endsWith(".example") })
        // The risky domain comes first, so it survives the truncation.
        assertEquals(i.domains[39], data.domains[0])
        assertEquals(listOf(i.domains[39]), data.riskyDomains)
        assertTrue('4' in field(e, "scan-card-field-action")!!)
    }

    @Test
    fun astralTextStaysWithinJdaLimits() {
        val i = input(ScanAction.DELETE).copy(
            content = "😀".repeat(2000),
            reasons = (0 until 10).map { Reason("scan-reason-masked-link", listOf("shown" to "😀".repeat(300), "domain" to "e.example")) },
            actionError = "😀".repeat(2000),
        )
        validateEmbed(buildCard(tr, Locale.EN, i).embed)
    }

    @Test
    fun cardRoundtrip() {
        val i = input(ScanAction.LOG)
        val card = buildCard(tr, Locale.EN, i)
        assertEquals(CardData(10, 20, 30, i.content, i.domains, i.riskyDomains), readCard(tr, Locale.EN, card.embed))
        // No jump link once the message is gone.
        val gone = buildCard(tr, Locale.EN, i.copy(messageId = null))
        assertNull(readCard(tr, Locale.EN, gone.embed)!!.messageId)
        // Not a card.
        assertNull(readCard(tr, Locale.EN, CardEmbed()))
    }

    @Test
    fun cardPingsOnlyModRole() {
        for (action in ScanAction.ALL) {
            val card = buildCard(tr, Locale.EN, input(action))
            if (action.isPunishment) {
                assertEquals("<@&50>", card.content, "$action")
                assertEquals(listOf(50L), card.mentionRoles)
            } else {
                assertNull(card.content, "$action")
                assertTrue(card.mentionRoles.isEmpty())
            }
            // No mod role: no ping at all.
            val none = buildCard(tr, Locale.EN, input(action).copy(pingRoles = emptyList()))
            assertNull(none.content)
            assertTrue(none.mentionRoles.isEmpty())
        }
    }

    @Test
    fun cardPingsEveryGivenRole() {
        val card = buildCard(tr, Locale.EN, input(ScanAction.TIMEOUT).copy(pingRoles = listOf(50L, 51L)))
        assertEquals("<@&50> <@&51>", card.content)
        assertEquals(listOf(50L, 51L), card.mentionRoles)
    }

    @Test
    fun buttonsAndUndo() {
        fun ids(c: Card) = c.rows[0].buttons.map { it.customId }
        val card = buildCard(tr, Locale.EN, input(ScanAction.DELETE))
        assertEquals(listOf("scan:yes:40:del:93", "scan:no:40:del:93"), ids(card))
        val card2 = buildCard(tr, Locale.EN, input(ScanAction.TIMEOUT).copy(undoable = true))
        assertEquals(listOf("scan:yes:40:to:93", "scan:no:40:to:93", "scan:undo:40:to:93"), ids(card2))
        assertFalse(isHandled(card2.rows))
    }

    @Test
    fun alreadyHandledCardRejected() {
        val card = buildCard(tr, Locale.EN, input(ScanAction.BAN))
        assertFalse(isHandled(card.rows))
        val (embed, rows) = markHandled(tr, Locale.EN, card.embed, card.rows, 77, "confirmed")
        assertTrue(isHandled(rows))
        val handled = field(embed, "scan-card-field-handled")!!
        assertTrue("<@77>" in handled && "confirmed" in handled, handled)
        validateEmbed(embed)
        // The read-back data is unchanged.
        assertEquals(readCard(tr, Locale.EN, card.embed), readCard(tr, Locale.EN, embed))
        // No buttons, or only foreign buttons, counts as handled too.
        assertTrue(isHandled(emptyList()))
        assertTrue(isHandled(listOf(ComponentRow(listOf(button("other:1", "x", ButtonStyle.PRIMARY))))))
    }

    @Test
    fun escapeRoundtripAndLinks() {
        for (s in listOf("", "a`b``c```", "@here @@ `@`", "plain", "zw​sp")) {
            val e = escapeUserText(s)
            assertTrue("``" !in e && "@h" !in e)
            assertEquals(s, unescapeUserText(e))
        }
        assertEquals(LinkIds(1, 2, null), parseLink(channelLink(1, 2)))
        assertEquals(LinkIds(1, 2, 3), parseLink(jumpLink(1, 2, 3)))
        for (bad in listOf(
            "https://discord.com/channels/1",
            "https://discord.com/channels/1/2/3/4",
            "https://discord.com/channels/0/2",
            "https://discord.com/channels/01/2",
            "https://discord.com/channels/1/+2",
            "https://discord.com/channels/1/2/",
            "https://evil.example/channels/1/2",
            "http://discord.com/channels/1/2",
        )) assertNull(parseLink(bad), bad)
    }

    @Test
    fun cardKeysExist() {
        for (a in ScanAction.ALL) assertTrue(tr.has(actionKey(a, false)) && tr.has(actionKey(a, true)), "$a")
        for (key in listOf(
            "scan-card-title", "scan-card-field-action", "scan-card-field-author", "scan-card-field-channel",
            "scan-card-field-message", "scan-card-field-content", "scan-card-field-reasons", "scan-card-field-domains",
            "scan-card-field-handled", "scan-card-no-reasons", "scan-card-action-failed", "scan-card-btn-yes",
            "scan-card-btn-no", "scan-card-btn-undo", "scan-card-handled", "scan-card-more-messages",
        )) assertTrue(tr.has(key), "missing $key")
    }

    @Test
    fun noReasonsAndAuthorAndChannelFields() {
        val e = buildCard(tr, Locale.EN, input(ScanAction.LOG).copy(reasons = emptyList(), domains = emptyList())).embed
        assertEquals(tr.t(Locale.EN, "scan-card-no-reasons"), field(e, "scan-card-field-reasons"))
        assertNull(field(e, "scan-card-field-domains"))
        assertEquals("<@40> (`40`)", field(e, "scan-card-field-author"))
        assertEquals("<#20>", field(e, "scan-card-field-channel"))
        assertEquals("https://discord.com/channels/10/20", e.url)
        assertNotNull(e.title)
    }
}
