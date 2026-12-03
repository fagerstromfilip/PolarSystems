package net.polarsystems.polarbot.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.moderation.ModException
import org.slf4j.event.Level as LogLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeResponder(val log: MutableList<String>, private val deferOk: Boolean = true) : Responder {
    override suspend fun deferEphemeral(): Boolean { log += "defer"; return deferOk }
    override suspend fun editReply(text: String) { log += "edit:$text" }
    override suspend fun replyNow(text: String) { log += "reply:$text" }
}

private class Cmd(override val data: List<CommandData>) : GuildCommand {
    override fun handles(name: String) = data.any { it.name == name }
    override suspend fun handle(app: App, cx: GuildCx) = Unit
}

class GuildRouteTest {
    private val tr = CommandDefs.translator
    private val settings = GuildSettings(7L, Locale.EN, 99L, 5, null)

    private fun text(key: String, args: Map<String, Any> = emptyMap()) = tr.t(Locale.EN, key, args)

    private suspend fun run(
        log: MutableList<String>,
        deferOk: Boolean = true,
        load: suspend (Long) -> GuildSettings = { log += "load:$it"; settings },
        handler: suspend (GuildSettings) -> Unit,
    ) = runGuildCommand("ban", 7L, Locale.EN, FakeResponder(log, deferOk), tr, load, handler)

    @Test
    fun guildCommandsAreRefusedInDms() {
        assertEquals(Route.GuildOnly, routeFor(isOpen = false, inGuild = false))
        assertEquals(Route.GuildOnly, routeFor(isOpen = false, inGuild = false, dmCapable = false))
        assertEquals(Route.Guild, routeFor(isOpen = false, inGuild = true, dmCapable = true))
        assertEquals(Route.Open, routeFor(isOpen = true, inGuild = false, dmCapable = true))
        val log = mutableListOf<String>()
        runBlocking { refuseOutsideGuild(FakeResponder(log), tr, Locale.EN) }
        assertEquals(listOf("reply:" + text("err-guild-only")), log)
        assertTrue(text("err-guild-only").isNotBlank() && !text("err-guild-only").startsWith("err-"))
    }

    @Test
    fun dmCapabilityIsDerivedFromContexts() {
        val guildOnly = Jda.slash("ban", "d").setContexts(InteractionContextType.GUILD)
        val dm = Jda.slash("privacy", "d").setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
            .setIntegrationTypes(IntegrationType.GUILD_INSTALL)
        val cmd = Cmd(listOf(guildOnly, dm))
        assertFalse(cmd.acceptsDm("ban"))
        assertTrue(cmd.acceptsDm("privacy"))
        assertFalse(cmd.acceptsDm("nope"))
        assertEquals(Route.Dm, routeFor(isOpen = false, inGuild = false, dmCapable = true))
    }

    @Test
    fun settingsAreLoadedBeforeTheHandler() {
        val log = mutableListOf<String>()
        var seen: GuildSettings? = null
        runBlocking { run(log) { seen = it; log += "handler" } }
        assertEquals(listOf("defer", "load:7", "handler"), log)
        assertEquals(settings, seen)
    }

    @Test
    fun deferFailureStopsEverything() {
        val log = mutableListOf<String>()
        runBlocking { run(log, deferOk = false) { log += "handler" } }
        assertEquals(listOf("defer"), log)
    }

    @Test
    fun settingsFailureAnswersInternalErrorWithoutRunningTheHandler() {
        val log = mutableListOf<String>()
        runBlocking { run(log, load = { throw IllegalStateException("db down") }) { log += "handler" } }
        assertEquals(listOf("defer", "edit:" + text("err-internal")), log)
    }

    @Test
    fun modExceptionBecomesTranslatedEphemeralError() {
        val log = mutableListOf<String>()
        runBlocking { run(log) { throw ModException("err-insufficient-level", mapOf("required" to "mod")) } }
        val expected = text("err-insufficient-level", mapOf("required" to "mod"))
        assertTrue(expected.contains("Moderator"), expected)
        assertEquals(listOf("defer", "load:7", "edit:$expected"), log)
    }

    @Test
    fun unexpectedFailuresBecomeInternalErrorButCancellationPropagates() {
        val log = mutableListOf<String>()
        runBlocking { run(log) { throw IllegalStateException("boom") } }
        assertEquals("edit:" + text("err-internal"), log.last())
        assertFailsWith<CancellationException> { runBlocking { run(mutableListOf()) { throw CancellationException("x") } } }
    }

    @Test
    fun dmPathDefersAndMapsErrorsTheSame() {
        val log = mutableListOf<String>()
        runBlocking { runDmCommand("privacy", Locale.EN, FakeResponder(log), tr) { log += "dm" } }
        assertEquals(listOf("defer", "dm"), log)
        val log2 = mutableListOf<String>()
        runBlocking { runDmCommand("privacy", Locale.EN, FakeResponder(log2), tr) { throw ModException("err-internal") } }
        assertEquals(listOf("defer", "edit:" + text("err-internal")), log2)
    }

    @Test
    fun logSeverityFollowsRust() {
        assertEquals(LogLevel.ERROR, ModException("err-internal").logLevel)
        assertEquals(LogLevel.INFO, ModException("err-insufficient-level").logLevel)
        assertEquals(LogLevel.DEBUG, ModException("err-self-target").logLevel)
        assertEquals(emptyMap(), ModException("k").args)
    }

    @Test
    fun registryLookupFindsGuildCommandsByName() {
        val a = Cmd(listOf(Jda.slash("ban", "d")))
        val b = Cmd(listOf(Jda.slash("warn", "d")))
        assertEquals(b, findGuildCommand(listOf(a, b), "warn"))
        assertEquals(null, findGuildCommand(listOf(a, b), "x"))
    }
}
