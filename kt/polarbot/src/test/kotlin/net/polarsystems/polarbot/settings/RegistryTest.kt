package net.polarsystems.polarbot.settings

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.commands.ConfigCommand
import net.polarsystems.polarbot.commands.PermsCommand
import net.polarsystems.polarbot.commands.RaidCommand
import net.polarsystems.polarbot.commands.RoleMenuCommand
import net.polarsystems.polarbot.commands.ScannerCommands
import net.polarsystems.polarbot.commands.WelcomeCommand
import net.polarsystems.polarbot.commands.configRequiredLevel
import net.polarsystems.polarbot.commands.parseLogLevel
import net.polarsystems.polarbot.commands.raidRequiredLevel
import net.polarsystems.polarbot.commands.rolemenuRequiredLevel
import net.polarsystems.polarbot.commands.scannerRequiredLevel
import net.polarsystems.polarbot.commands.setupRequiredLevel
import net.polarsystems.polarbot.commands.welcomeRequiredLevel
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RegistryTest {
    private val guild = 100L
    private val db = Db.open(Files.createTempDirectory("settings-registry").resolve("bot.db"))
    private val fake = object : GuildInfo {
        val channels = setOf(11L, 12L, 13L)
        val mutableUnpostable = mutableSetOf(13L) // exist, but the bot cannot post there
        var asked = 0
        var onAsk: () -> Unit = {}
        private fun ask() { asked++; onAsk() }
        override fun channelExists(guild: Long, id: Long) = id in channels.also { ask() }
        override fun canPost(guild: Long, id: Long) = (id in channels && id !in mutableUnpostable).also { ask() }
        val roles = setOf(21L, 22L, guild)
        override fun roleExists(guild: Long, id: Long) = (id in roles).also { ask() }
        override fun channels(guild: Long) = channels.map { it to "c$it" }
        override fun roles(guild: Long) = roles.map { it to "r$it" }
    }
    private val changed = mutableListOf<Set<String>>()
    private val registry = SettingsRegistry(db, fake) { _, keys -> changed += keys }

    @AfterTest
    fun close() = db.close()

    private fun value(key: String) = registry.view(guild).first { it.key == key }.value
    private fun change(key: String, v: kotlinx.serialization.json.JsonElement) = Change(key, v)
    private fun n(v: Number) = JsonPrimitive(v)

    // The subcommands that change nothing a setting holds (views, tests, links, the manual raid switch).
    private val readOnlySubcommands = setOf(
        "config view", "perms list", "perms authorize", "scanner status", "scanner analyze", "scanner phrase list",
        "welcome test", "raid on", "raid off", "raid status",
    )

    private fun subcommands(data: Any): List<String> {
        val cmd = data as SlashCommandData
        return cmd.subcommands.map { "${cmd.name} ${it.name}" } +
            cmd.subcommandGroups.flatMap { g -> g.subcommands.map { "${cmd.name} ${g.name} ${it.name}" } }
    }

    private val allSubcommands: List<String> =
        listOf(ConfigCommand, PermsCommand, ScannerCommands, WelcomeCommand, RaidCommand, RoleMenuCommand)
            .flatMap { c -> c.data.filterIsInstance<SlashCommandData>().flatMap(::subcommands) }

    @Test
    fun everyStateChangingSubcommandHasAKey() {
        val keys = DEFINITIONS.map { it.key }.toSet()
        assertTrue(allSubcommands.size > 30, "the command definitions were read: $allSubcommands")
        for (sub in allSubcommands - readOnlySubcommands) {
            val covered = SLASH_SUBCOMMAND_KEYS[sub] ?: error("/$sub changes state but has no registry key")
            assertTrue(keys.containsAll(covered), "/$sub: $covered")
        }
        assertTrue(keys.containsAll(SLASH_SUBCOMMAND_KEYS.values.flatten()), "a mapped key with no definition")
        assertEquals(keys, SLASH_SUBCOMMAND_KEYS.values.flatten().toSet(), "a key nothing in /config, /scanner... can change")
        assertTrue(SLASH_SUBCOMMAND_KEYS.keys.all { it in allSubcommands }, "a covered subcommand that does not exist")
        assertTrue(CommandDefs.translator.t(net.polarsystems.i18n.Locale.EN, "cmd-config-desc").isNotEmpty())
    }

    @Test
    fun requiredLevelIsTheSlashCommands() {
        val views = registry.view(guild).associateBy { it.key }
        for ((sub, keys) in SLASH_SUBCOMMAND_KEYS) {
            val (cmd, name) = sub.split(" ", limit = 2)
            val expected = when (cmd) {
                "config" -> configRequiredLevel(name)
                "perms" -> setupRequiredLevel("perms", name)
                "scanner" -> scannerRequiredLevel(name)
                "welcome" -> welcomeRequiredLevel(name)
                "raid" -> raidRequiredLevel(name)
                "rolemenu" -> rolemenuRequiredLevel(name)
                else -> error(cmd)
            }
            for (k in keys) assertEquals(expected, views.getValue(k).requiredLevel, "$k via /$sub")
        }
        assertEquals(Level.OWNER, views.getValue("perms.role-levels").requiredLevel)
    }

    @Test
    fun viewShowsDefaultsAndTypes() {
        val views = registry.view(guild).associateBy { it.key }
        assertEquals(JsonPrimitive(2), views.getValue("config.log-level").value)
        assertEquals(JsonNull, views.getValue("config.log-channel").value)
        assertEquals(SettingType.READ_ONLY, views.getValue("rolemenus").type)
        assertEquals("dash-setting-raid.joins", views.getValue("raid.joins").labelKey)
        assertEquals(JsonArray(listOf("none", "timeout", "kick", "ban").map(::JsonPrimitive)), views.getValue("scanner.punish-action").allowed)
    }

    @Test
    fun logLevelErrorMatchesTheSlashCommand() {
        val slash = assertFailsWith<ModException> { parseLogLevel(11) }.key
        val r = registry.apply(guild, Level.ADMIN, listOf(change("config.log-level", n(11))))
        assertEquals(ApplyResult.Rejected(mapOf("config.log-level" to slash)), r)
        val ok = registry.apply(guild, Level.ADMIN, listOf(change("config.log-level", n(9))))
        assertEquals(listOf(Diff("config.log-level", "2", "9")), assertIs<ApplyResult.Applied>(ok).diff)
        assertEquals(JsonPrimitive(9), value("config.log-level"))
        assertEquals(listOf(setOf("config.log-level")), changed)
    }

    @Test
    fun oneInvalidChangeAppliesNothing() {
        val r = registry.apply(
            guild, Level.OWNER,
            listOf(
                change("config.weekly-report", JsonPrimitive(false)),
                change("config.log-channel", JsonPrimitive("12")),
                change("raid.joins", n(2)),
                change("config.log-everything", JsonPrimitive("yes")),
                change("nope", JsonPrimitive(true)),
            ),
        )
        assertEquals(
            mapOf("raid.joins" to "err-raid-settings-range", "config.log-everything" to "err-internal", "nope" to "err-internal"),
            assertIs<ApplyResult.Rejected>(r).errors,
        )
        assertEquals(JsonPrimitive(true), value("config.weekly-report"))
        assertEquals(JsonNull, value("config.log-channel"))
        assertTrue(changed.isEmpty())
    }

    @Test
    fun adminCannotChangeAnOwnerKey() {
        val roles = change("perms.role-levels", JsonObject(mapOf("21" to JsonPrimitive("mod"))))
        val denied = registry.apply(guild, Level.ADMIN, listOf(roles, change("config.log-level", n(4))))
        assertEquals(mapOf("perms.role-levels" to "err-insufficient-level"), assertIs<ApplyResult.Rejected>(denied).errors)
        assertEquals(JsonPrimitive(2), value("config.log-level"))
        val ok = registry.apply(guild, Level.OWNER, listOf(roles))
        assertEquals(listOf(Diff("perms.role-levels", "{}", """{"21":"mod"}""")), assertIs<ApplyResult.Applied>(ok).diff)
    }

    @Test
    fun roleLevelsFollowPermsRules() {
        fun set(vararg e: Pair<String, String>) =
            registry.apply(guild, Level.OWNER, listOf(change("perms.role-levels", JsonObject(e.associate { it.first to JsonPrimitive(it.second) }))))
        assertEquals("err-perms-everyone", assertIs<ApplyResult.Rejected>(set("100" to "admin")).errors["perms.role-levels"])
        assertEquals("err-perms-unknown-role", assertIs<ApplyResult.Rejected>(set("99" to "admin")).errors["perms.role-levels"])
        assertEquals("err-internal", assertIs<ApplyResult.Rejected>(set("21" to "god")).errors["perms.role-levels"])
        assertIs<ApplyResult.Applied>(set("21" to "admin", "22" to "user"))
        assertIs<ApplyResult.Applied>(set("21" to "owner"))
        assertEquals(JsonObject(mapOf("21" to JsonPrimitive("owner"))), value("perms.role-levels"))
    }

    @Test
    fun thresholdsAreCheckedTogether() {
        // Raising log above the stored delete only works because delete moves in the same batch.
        val ok = registry.apply(
            guild, Level.ADMIN,
            listOf(change("scanner.threshold-log", n(95)), change("scanner.threshold-delete", n(96)), change("scanner.threshold-punish", n(99))),
        )
        assertEquals(3, assertIs<ApplyResult.Applied>(ok).diff.size)
        val bad = registry.apply(guild, Level.ADMIN, listOf(change("scanner.threshold-log", n(98))))
        assertEquals("err-scanner-thresholds-order", assertIs<ApplyResult.Rejected>(bad).errors["scanner.threshold-log"])
        val range = registry.apply(guild, Level.ADMIN, listOf(change("scanner.threshold-log", n(0))))
        assertEquals("err-scanner-threshold-range", assertIs<ApplyResult.Rejected>(range).errors["scanner.threshold-log"])
    }

    @Test
    fun scannerAndRaidSettingsRoundTrip() {
        val r = registry.apply(
            guild, Level.ADMIN,
            listOf(
                change("scanner.punish-action", JsonPrimitive("kick")),
                change("scanner.punish-timeout-secs", n(7200)),
                change("scanner.mod-role", JsonPrimitive("21")),
                change("scanner.channel-mode", JsonPrimitive("selected")),
                change("raid.joins", n(20)),
                change("raid.auto-lock", JsonPrimitive(true)),
            ),
        )
        assertEquals(6, assertIs<ApplyResult.Applied>(r).diff.size)
        assertEquals(JsonPrimitive("kick"), value("scanner.punish-action"))
        assertEquals(JsonPrimitive("21"), value("scanner.mod-role"))
        assertEquals(JsonPrimitive(20), value("raid.joins"))
        assertEquals(JsonPrimitive(60), value("raid.window-secs"))
        val short = registry.apply(guild, Level.ADMIN, listOf(change("scanner.punish-timeout-secs", n(30))))
        assertEquals("err-scanner-timeout-too-short", assertIs<ApplyResult.Rejected>(short).errors["scanner.punish-timeout-secs"])
        val unknown = registry.apply(guild, Level.ADMIN, listOf(change("scanner.mod-role", JsonPrimitive("77"))))
        assertEquals("err-scanner-unknown-role", assertIs<ApplyResult.Rejected>(unknown).errors["scanner.mod-role"])
    }

    @Test
    fun welcomeCannotBeOnWithoutChannelAndMessage() {
        val early = registry.apply(guild, Level.ADMIN, listOf(change("welcome.enabled", JsonPrimitive(true))))
        assertEquals("err-welcome-channel-no-access", assertIs<ApplyResult.Rejected>(early).errors["welcome.enabled"])
        val ok = registry.apply(
            guild, Level.ADMIN,
            listOf(change("welcome.enabled", JsonPrimitive(true)), change("welcome.channel", JsonPrimitive("11")), change("welcome.message", JsonPrimitive("  Hi {user}  "))),
        )
        assertEquals(3, assertIs<ApplyResult.Applied>(ok).diff.size)
        assertEquals(JsonPrimitive("Hi {user}"), value("welcome.message"))
        val long = registry.apply(guild, Level.ADMIN, listOf(change("welcome.message", JsonPrimitive("x".repeat(1001)))))
        assertEquals("err-welcome-message-length", assertIs<ApplyResult.Rejected>(long).errors["welcome.message"])
        val readOnly = registry.apply(guild, Level.OWNER, listOf(change("rolemenus", JsonArray(emptyList()))))
        assertEquals("err-internal", assertIs<ApplyResult.Rejected>(readOnly).errors["rolemenus"])
    }

    @Test
    fun channelsMustBePostable() {
        for (key in listOf("config.log-channel", "config.announcements-channel")) {
            val r = registry.apply(guild, Level.ADMIN, listOf(change(key, JsonPrimitive("13"))))
            assertEquals("err-log-channel-no-access", assertIs<ApplyResult.Rejected>(r).errors[key], key)
            assertIs<ApplyResult.Applied>(registry.apply(guild, Level.ADMIN, listOf(change(key, JsonPrimitive("11")))))
        }
        val w = registry.apply(guild, Level.ADMIN, listOf(change("welcome.channel", JsonPrimitive("13"))))
        assertEquals("err-welcome-channel-no-access", assertIs<ApplyResult.Rejected>(w).errors["welcome.channel"])
    }

    @Test
    fun welcomeOnNeedsAPostableChannelAndAMessage() {
        // Channel set but no message: a missing message, not a length problem.
        val noMessage = registry.apply(
            guild, Level.ADMIN,
            listOf(change("welcome.channel", JsonPrimitive("11")), change("welcome.enabled", JsonPrimitive(true))),
        )
        assertEquals("err-welcome-message-missing", assertIs<ApplyResult.Rejected>(noMessage).errors["welcome.enabled"])
        assertIs<ApplyResult.Applied>(registry.apply(guild, Level.ADMIN, listOf(change("welcome.channel", JsonPrimitive("11")), change("welcome.message", JsonPrimitive("Hi")))))
        // The stored channel stops being postable: enabling is refused.
        fake.mutableUnpostable += 11L
        val lost = registry.apply(guild, Level.ADMIN, listOf(change("welcome.enabled", JsonPrimitive(true))))
        assertEquals("err-welcome-channel-no-access", assertIs<ApplyResult.Rejected>(lost).errors["welcome.enabled"])
    }

    @Test
    fun aKeyTwiceInOneBatchIsRejected() {
        val r = registry.apply(guild, Level.ADMIN, listOf(change("config.log-level", n(3)), change("config.log-level", n(4))))
        assertEquals(mapOf("config.log-level" to "err-internal"), assertIs<ApplyResult.Rejected>(r).errors)
        assertEquals(JsonPrimitive(2), value("config.log-level"))
    }

    @Test
    fun discordIsAskedBeforeTheTransactionAndNotDuringIt() {
        fake.onAsk = { db.tx { } } // a nested tx on this thread throws, so this fails if Discord is asked inside one
        assertIs<ApplyResult.Applied>(registry.apply(guild, Level.OWNER, listOf(
            change("config.log-channel", JsonPrimitive("11")), change("scanner.mod-role", JsonPrimitive("21")),
            change("perms.role-levels", JsonObject(mapOf("22" to JsonPrimitive("mod")))),
        )))
        assertTrue(fake.asked > 0)
    }

    @Test
    fun theActorsLevelIsReadFromTheStoredMapWhenApplying() {
        val asRole21: LevelOf = { m -> m[21L] ?: Level.USER }
        val setRole = { level: String? ->
            registry.apply(guild, Level.OWNER, listOf(change("perms.role-levels", JsonObject(if (level == null) emptyMap() else mapOf("21" to JsonPrimitive(level))))))
        }
        assertIs<ApplyResult.Applied>(setRole("admin"))
        assertIs<ApplyResult.Applied>(registry.apply(guild, asRole21, listOf(change("config.log-level", n(4)))))
        assertIs<ApplyResult.Applied>(setRole(null)) // a /perms remove that commits before the next apply
        val r = registry.apply(guild, asRole21, listOf(change("config.log-level", n(5))))
        assertEquals("err-insufficient-level", assertIs<ApplyResult.Rejected>(r).errors["config.log-level"])
    }

    @Test
    fun onlyTextAndAnnouncementChannelsCount() {
        fun <T> proxy(type: Class<T>, answer: (String, Array<Any?>?) -> Any?): T =
            type.cast(java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args -> answer(m.name, args) })
        val voice = proxy(net.dv8tion.jda.api.entities.channel.middleman.GuildChannel::class.java) { _, _ -> null }
        val self = proxy(net.dv8tion.jda.api.entities.SelfMember::class.java) { n, _ ->
            if (n == "getPermissions") java.util.EnumSet.of(net.dv8tion.jda.api.Permission.VIEW_CHANNEL, net.dv8tion.jda.api.Permission.MESSAGE_SEND, net.dv8tion.jda.api.Permission.MESSAGE_EMBED_LINKS) else null
        }
        lateinit var g: net.dv8tion.jda.api.entities.Guild
        val textWithGuild = proxy(net.dv8tion.jda.api.entities.channel.concrete.TextChannel::class.java) { n, _ -> if (n == "getGuild") g else null }
        g = proxy(net.dv8tion.jda.api.entities.Guild::class.java) { n, a ->
            val id = a?.getOrNull(0) as? Long
            when (n) {
                "getTextChannelById" -> if (id == 11L) textWithGuild else null
                "getGuildChannelById" -> voice // would accept any channel kind
                "getSelfMember" -> self
                else -> null
            }
        }
        val jda = proxy(net.dv8tion.jda.api.JDA::class.java) { n, _ -> if (n == "getGuildById") g else null }
        val info = net.polarsystems.polarbot.internalapi.JdaGuildInfo(jda)
        assertTrue(info.channelExists(guild, 11) && info.canPost(guild, 11))
        assertTrue(!info.channelExists(guild, 12) && !info.canPost(guild, 12), "a voice channel or thread is not a text channel")
    }
}
