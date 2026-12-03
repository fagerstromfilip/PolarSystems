package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AboutTest {
    private val tr = Translator()
    private val loc = Locale.EN

    private val info = AboutInfo(
        version = "1.2.3", rev = "0123456789abcdef", date = "2026-10-26", channel = "stable",
        uptimeSeconds = 3 * 86_400L + 4 * 3_600L + 59, pingMs = 42, guilds = 17, usedMb = 128, maxMb = 512,
        javaVersion = "21.0.4",
        commandNames = listOf("about", "ping", "8ball", "fight", "gif", "Make GIF", "steal", "coinflip"),
    )

    private fun field(e: MessageEmbed, name: String) = assertNotNull(e.fields.singleOrNull { it.name == name }, "no field $name").value!!

    private fun plain(e: MessageEmbed): String = buildString {
        appendLine(e.title)
        appendLine(e.description)
        for (f in e.fields) {
            appendLine()
            appendLine("[${f.name}]")
            appendLine(f.value)
        }
        appendLine()
        appendLine(e.footer?.text)
    }

    @Test
    fun everyFieldHasTheRightValues() {
        val e = aboutEmbed(tr, loc, info) { 0 }
        assertEquals("PolarBot 1.2.3 🐻‍❄️", e.title)
        assertEquals(tr.t(loc, "about-tagline-1"), e.description)
        assertEquals(listOf("Build", "Status", "Try these", "Links"), e.fields.map { it.name })
        val build = field(e, "Build")
        for (n in listOf("1.2.3", "stable", "2026-10-26")) assertTrue(n in build, build)
        val status = field(e, "Status")
        for (n in listOf("3 d 4 h", "42 ms", "17", "128 / 512 MB", "Java 21.0.4", "Kotlin")) assertTrue(n in status, status)
        val links = field(e, "Links")
        for (n in listOf(DOCS_URL, PRIVACY_URL, SOURCE_URL, CONTACT_EMAIL)) assertTrue(n in links, links)
        assertEquals("AGPL-3.0-or-later · free software", e.footer?.text)
        assertTrue(SOURCE_URL in links, "AGPL source link must be visible")
        assertFalse('{' in plain(e), "unfilled placeable: ${plain(e)}")
    }

    @Test
    fun commitIsALinkOnlyWhenKnown() {
        val known = field(aboutEmbed(tr, loc, info) { 0 }, "Build")
        assertTrue("[`0123456`]($SOURCE_URL/commit/0123456789abcdef)" in known, known)
        val unknown = field(aboutEmbed(tr, loc, info.copy(rev = "unknown")) { 0 }, "Build")
        assertTrue("`unknown`" in unknown && "/commit/" !in unknown, unknown)
    }

    @Test
    fun uptimeFormatting() {
        fun f(s: Long) = formatUptime(tr, loc, s)
        assertEquals("0 s", f(0))
        assertEquals("59 s", f(59))
        assertEquals("12 min", f(12 * 60 + 5))
        assertEquals("3 h 7 min", f(3 * 3600 + 7 * 60))
        assertEquals("3 d 4 h", f(3 * 86_400 + 4 * 3_600 + 120))
        assertEquals("0 s", f(-5))
    }

    @Test
    fun unknownPingIsShownGracefully() {
        val status = field(aboutEmbed(tr, loc, info.copy(pingMs = -1)) { 0 }, "Status")
        assertTrue("not yet known" in status, status)
    }

    @Test
    fun everyTaglineExistsAndFits() {
        for (i in 1..ABOUT_TAGLINES) {
            val key = "about-tagline-$i"
            val text = tr.t(loc, key)
            assertTrue(text != key && text.isNotBlank() && text.length <= 200, "bad tagline $key: $text")
        }
        assertEquals("about-tagline-${ABOUT_TAGLINES + 1}", tr.t(loc, "about-tagline-${ABOUT_TAGLINES + 1}"), "more taglines than ABOUT_TAGLINES")
        // The random pick covers 1..N.
        val seen = (0 until ABOUT_TAGLINES).map { aboutEmbed(tr, loc, info) { _ -> it.toLong() }.description }.toSet()
        assertEquals(ABOUT_TAGLINES, seen.size)
    }

    @Test
    fun discordLimitsAreRespected() {
        val big = info.copy(
            version = "9".repeat(40), uptimeSeconds = Long.MAX_VALUE / 2, usedMb = Long.MAX_VALUE, maxMb = Long.MAX_VALUE,
            commandNames = (1..40).map { "cmd$it" } + MENU_NAME,
        )
        for (i in listOf(info, big)) for (t in 0 until ABOUT_TAGLINES) {
            val e = aboutEmbed(tr, loc, i) { t.toLong() }
            assertTrue(e.title!!.length <= 256)
            assertTrue(e.description!!.length <= 4096)
            assertTrue(e.fields.size <= 25)
            for (f in e.fields) assertTrue(f.name!!.length <= 256 && f.value!!.length in 1..1024, "${f.name}: ${f.value!!.length}")
            assertTrue(e.length <= 6000, "total ${e.length}")
        }
        for (b in aboutButtons(tr, loc, "123456789012345678")) {
            assertTrue(b.label.length in 1..80)
            assertTrue(b.url!!.startsWith("https://"))
        }
        assertTrue(aboutButtons(tr, loc, "1").size <= 5)
    }

    @Test
    fun buttonsCarryTheAppId() {
        val b = aboutButtons(tr, loc, "4242").associate { it.label to it.url }
        assertEquals(DOCS_URL, b["Docs"])
        assertEquals(SOURCE_URL, b["Source"])
        assertEquals("https://discord.com/oauth2/authorize?client_id=4242&integration_type=1&scope=applications.commands", b["Add to my apps"])
        assertEquals(
            "https://discord.com/oauth2/authorize?client_id=4242&scope=bot%20applications.commands&permissions=1099511721094",
            b["Invite to a server"],
        )
    }

    @Test
    fun tryTheseComesFromTheRegistry() {
        val names = registryCommandNames()
        assertTrue("gif" in names && MENU_NAME in names && "about" in names)
        val e = aboutEmbed(tr, loc, info.copy(commandNames = names)) { 0 }
        val tryField = field(e, "Try these")
        assertTrue("`/gif`" in tryField && "`/steal`" in tryField && "`/ping`" in tryField, tryField)
        assertTrue("Make GIF" in tryField && "Apps" in tryField, tryField)
        assertFalse("`/about`" in tryField)
        assertTrue(tryCommands(names).size <= ABOUT_MAX_TRY)
        // Every suggested command really is registered; with Make GIF absent, the hint disappears.
        assertTrue(tryCommands(names).all { it in names })
        val without = field(aboutEmbed(tr, loc, info.copy(commandNames = listOf("ping"))) { 0 }, "Try these")
        assertFalse("Make GIF" in without)
    }

    @Test
    fun aboutRunsInABotDmWithoutAnyLookup() {
        val about = Commands.open.single { it.handles("about") }
        assertTrue(about.data.all { InteractionContextType.BOT_DM in it.contexts })
        assertTrue(routeFor(isOpen = true, inGuild = false) == Route.Open)
    }

    @Test
    fun writeSample() {
        val out = System.getenv("ABOUT_SAMPLE_OUT") ?: return
        val e = aboutEmbed(tr, loc, info.copy(commandNames = registryCommandNames())) { 3 }
        val buttons = aboutButtons(tr, loc, "1234567890").joinToString("\n") { "[ ${it.label} ] ${it.url}" }
        java.io.File(out).writeText(plain(e) + "\nButtons:\n" + buttons + "\n")
    }
}
