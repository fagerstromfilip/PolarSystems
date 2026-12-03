package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.GuildSettings
import net.polarsystems.polarbot.logging.LOG_LEVEL_RANGE
import net.polarsystems.polarbot.logging.levelDescriptionKey
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.release.NoticeKind
import net.polarsystems.polarbot.release.NoticeTarget
import java.util.EnumSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SetupPermsConfigTest {
    private val tr = CommandDefs.translator
    private val all3 = EnumSet.of(Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)

    private fun slash(o: Any) = o as SlashCommandData

    // ---- ported from setup.rs ----

    @Test
    fun requiredLevelTable() {
        val table = listOf(
            Triple("setup", null, Level.ADMIN),
            // Removed subcommand => fail closed.
            Triple("config", "language", Level.OWNER),
            Triple("config", "log-channel", Level.ADMIN),
            Triple("config", "log-level", Level.ADMIN),
            Triple("config", "view", Level.ADMIN),
            Triple("perms", "set", Level.OWNER),
            Triple("perms", "remove", Level.OWNER),
            Triple("perms", "list", Level.ADMIN),
            // Unknown => fail closed.
            Triple("perms", null, Level.OWNER),
            Triple("perms", "nope", Level.OWNER),
            Triple("config", "nope", Level.OWNER),
            Triple("other", null, Level.OWNER),
        )
        for ((cmd, sub, want) in table) assertEquals(want, setupRequiredLevel(cmd, sub), "$cmd $sub")
    }

    @Test
    fun logChannelRequiresViewSendEmbed() {
        assertTrue(botCanPost(all3))
        assertTrue(botCanPost(all3 + Permission.MESSAGE_MANAGE))
        assertTrue(botCanPost(EnumSet.allOf(Permission::class.java)))
        assertFalse(botCanPost(emptySet()))
        assertFalse(botCanPost(all3 - Permission.VIEW_CHANNEL))
        assertFalse(botCanPost(all3 - Permission.MESSAGE_SEND))
        assertFalse(botCanPost(all3 - Permission.MESSAGE_EMBED_LINKS))
    }

    @Test
    fun logChannelDecisionRefusesOtherGuildsAndMissingPermissions() {
        checkLogChannel(1, 1, 10, all3)
        for ((channelGuild, perms) in listOf(2L to all3, 1L to (all3 - Permission.MESSAGE_EMBED_LINKS), 1L to emptySet())) {
            val e = assertFailsWith<ModException> { checkLogChannel(1, channelGuild, 10, perms) }
            assertEquals("err-log-channel-no-access", e.key)
        }
    }

    @Test
    fun adminCommandsAreHiddenByDefaultLikeRustPrepareCommands() {
        // Registered with default_member_permissions = 0 (R2-2: only Administrators see them until phase 4);
        // the in-bot level check is the authority.
        for (cmd in net.polarsystems.polarbot.visibility.prepareCommands(SetupCommand.data + PermsCommand.data + ConfigCommand.data)) {
            assertEquals(DefaultMemberPermissions.DISABLED, slash(cmd).defaultPermissions, cmd.name)
        }
    }

    @Test
    fun setupHasOnlyLogChannelOptionAndConfigHasItsFiveSubcommands() {
        val setup = slash(SetupCommand.data.single())
        assertEquals(listOf("log_channel"), setup.options.map { it.name })
        assertTrue(setup.options.single().isRequired)
        assertEquals(setOf(ChannelType.TEXT, ChannelType.NEWS), setup.options.single().channelTypes.toSet())
        val config = slash(ConfigCommand.data.single())
        assertEquals(listOf("log-channel", "log-level", "announcements-channel", "weekly-report", "log-everything", "view"), config.subcommands.map { it.name })
    }

    @Test
    fun weeklyReportRepliesSayWhatIsNeeded() {
        assertEquals(tr.t(Locale.EN, "config-weekly-report-off"), weeklyReportSetText(tr, Locale.EN, false, canPost = false))
        assertEquals(tr.t(Locale.EN, "config-weekly-report-on"), weeklyReportSetText(tr, Locale.EN, true, canPost = true))
        val needs = weeklyReportSetText(tr, Locale.EN, true, canPost = false)
        assertTrue(needs.startsWith(tr.t(Locale.EN, "config-weekly-report-on")) && needs.endsWith(tr.t(Locale.EN, "config-weekly-report-needs-log")))
        assertEquals(Level.ADMIN, configRequiredLevel("weekly-report"))
        // log-everything: Admin, with the volume and privacy warning only when turning it on.
        assertEquals(Level.ADMIN, configRequiredLevel("log-everything"))
        assertEquals(tr.t(Locale.EN, "config-log-everything-off"), logEverythingSetText(tr, Locale.EN, false, hasLogChannel = true))
        val on = logEverythingSetText(tr, Locale.EN, true, hasLogChannel = true)
        assertTrue(on.contains(tr.t(Locale.EN, "config-log-everything-warning")) && !on.contains(tr.t(Locale.EN, "config-log-everything-needs-log")))
        assertTrue("privacy" in on && "copies every member" in on)
        assertTrue(logEverythingSetText(tr, Locale.EN, true, hasLogChannel = false).endsWith(tr.t(Locale.EN, "config-log-everything-needs-log")))
    }

    @Test
    fun setupKeysExist() {
        for (key in listOf(
            "setup-done", "config-log-channel-set", "config-log-channel-cleared", "config-view-title", "config-view-log-channel",
            "config-view-log-channel-none", "config-view-roles", "config-view-roles-empty", "perms-set", "perms-removed", "perms-list",
            "perms-list-empty", "err-log-channel-no-access", "err-perms-everyone", "err-perms-unknown-role", "mod-done-not-logged",
            "level-user", "level-mod", "level-admin", "level-owner",
        )) assertTrue(tr.has(key), "missing $key")
        assertEquals(
            "PolarBot is set up. Moderation actions will be logged in <#5>.",
            setupDoneText(tr, Locale.EN, 5),
        )
    }

    @Test
    fun roleLevelLinesFitLimit() {
        val mapped = (1L..200L).map { (100_000_000_000_000_000L + it) to Level.MOD }
        val s = roleLevelLines(tr, Locale.EN, mapped, 1024)
        assertTrue(s.codePointCount(0, s.length) <= 1024, "${s.length}")
        assertTrue(s.endsWith("…"))
        val short = roleLevelLines(tr, Locale.EN, mapped.take(2), 1024)
        assertEquals("<@&100000000000000001>: Moderator\n<@&100000000000000002>: Moderator", short)
        assertEquals("", roleLevelLines(tr, Locale.EN, emptyList(), 1024))
    }

    @Test
    fun levelCheckComparesAgainstTheRequirement() {
        checkRequiredLevel(Level.ADMIN, Level.ADMIN)
        checkRequiredLevel(Level.OWNER, Level.ADMIN)
        val e = assertFailsWith<ModException.InsufficientLevel> { checkRequiredLevel(Level.MOD, Level.ADMIN) }
        assertEquals("err-insufficient-level", e.key)
        assertEquals(mapOf("required" to "admin"), e.args)
    }

    // ---- ported from perms.rs ----

    @Test
    fun everyoneRoleRefused() {
        val e = assertFailsWith<ModException> { validatePermsRole(1_000, 1_000) }
        assertEquals("err-perms-everyone", e.key)
        validatePermsRole(1_000, 1_001)
        assertTrue(tr.has("err-perms-everyone"))
    }

    @Test
    fun levelChoiceMapsToLevel() {
        assertEquals(Level.USER, levelFromChoice("user"))
        assertEquals(Level.MOD, levelFromChoice("mod"))
        assertEquals(Level.ADMIN, levelFromChoice("admin"))
        assertEquals(Level.OWNER, levelFromChoice("owner"))
        assertNull(levelFromChoice("Owner"))
        assertNull(levelFromChoice(""))
        val choices = slash(PermsCommand.data.single()).getSubcommands().first { it.name == "set" }.options.first { it.name == "level" }.choices
        assertEquals(listOf("user", "mod", "admin", "owner"), choices.map { it.asString })
        assertEquals(listOf("User", "Moderator", "Admin", "Owner"), choices.map { it.name })
    }

    @Test
    fun authorizeIsRegisteredAndOwnerOnly() {
        val perms = slash(PermsCommand.data.single())
        assertTrue(perms.subcommands.any { it.name == "authorize" })
        assertEquals(Level.OWNER, setupRequiredLevel("perms", "authorize"))
        for (key in listOf("cmd-perms-authorize-desc", "visibility-authorize", "visibility-not-configured", "visibility-hint-authorize", "visibility-reauthorize")) {
            assertTrue(tr.has(key), key)
        }
    }

    @Test
    fun authorizeWithoutOAuthCredentialsAnswersLikeRust() {
        // No OAuth in phase 2 (R2-2): Rust's answer when no credentials are configured.
        val text = permsAuthorizeText(tr, Locale.EN)
        assertEquals("Command visibility isn't set up on this bot, so commands stay hidden from everyone but administrators.", text)
        assertEquals(tr.t(Locale.EN, "visibility-not-configured"), text)
    }

    @Test
    fun permsRepliesAndRoleChecks() {
        assertEquals("<@&7> now has the Moderator level.", permsSetText(tr, Locale.EN, 7, Level.MOD))
        assertEquals("<@&7> no longer has a permission level.", permsRemovedText(tr, Locale.EN, 7))
        assertEquals(tr.t(Locale.EN, "perms-list-empty"), permsListText(tr, Locale.EN, emptyList()))
        val listed = permsListText(tr, Locale.EN, listOf(7L to Level.ADMIN))
        assertEquals("Roles with a permission level:\n<@&7>: Admin", listed)
        val many = permsListText(tr, Locale.EN, (1L..500L).map { (100_000_000_000_000_000L + it) to Level.OWNER })
        assertTrue(many.length <= MESSAGE_MAX && many.endsWith("…"))
        // A stale mapping can always be removed; anything else must be a role of the guild.
        assertFalse(removeNeedsGuildRole(listOf(7L to Level.MOD), 7))
        assertTrue(removeNeedsGuildRole(listOf(7L to Level.MOD), 8))
        checkRoleInGuild(true, 1, 8)
        assertEquals("err-perms-unknown-role", assertFailsWith<ModException> { checkRoleInGuild(false, 1, 8) }.key)
    }

    @Test
    fun permsDefinitionIsSubcommandsWithRoleOptions() {
        val perms = slash(PermsCommand.data.single())
        assertEquals(listOf("set", "remove", "list", "authorize"), perms.subcommands.map { it.name })
        val set = perms.subcommands.first { it.name == "set" }
        assertEquals(listOf(OptionType.ROLE, OptionType.STRING), set.options.map { it.type })
        assertTrue(set.options.all { it.isRequired })
    }

    // ---- ported from config.rs ----

    @Test
    fun configLogLevelRequiresAdmin() {
        val config = slash(ConfigCommand.data.single())
        val subs = config.subcommands.map { it.name }
        // Every known subcommand needs Admin; unknown ones fail closed.
        for (sub in subs) assertEquals(Level.ADMIN, configRequiredLevel(sub), sub)
        assertEquals(Level.OWNER, configRequiredLevel(null))
        assertEquals(Level.OWNER, configRequiredLevel("language"))
        // Admin may set the level, Mod may not.
        val need = configRequiredLevel("log-level")
        val admin = listOf(5L to Level.ADMIN)
        val mod = listOf(5L to Level.MOD)
        assertTrue(effectiveLevel(emptySet(), listOf(5L), admin) >= need)
        assertTrue(effectiveLevel(emptySet(), listOf(5L), mod) < need)
        assertTrue(effectiveLevel(emptySet(), emptyList(), emptyList()) < need)
        assertTrue(effectiveLevel(setOf(Permission.ADMINISTRATOR), emptyList(), emptyList()) >= need)
        // The option is a required integer limited to 0..=10.
        val opt = config.subcommands.first { it.name == "log-level" }.options.single()
        assertEquals("level", opt.name)
        assertEquals(OptionType.INTEGER, opt.type)
        assertTrue(opt.isRequired)
        assertEquals(0L, opt.minValue?.toLong())
        assertEquals(10L, opt.maxValue?.toLong())
    }

    @Test
    fun announcementsKeysTranslatedAndChannelOptional() {
        for (key in listOf(
            "cmd-config-announcements-channel-desc", "cmd-config-announcements-channel-opt-channel-desc", "config-announcements-set",
            "config-announcements-cleared", "config-view-announcements", "config-view-announcements-configured",
            "config-view-announcements-detected", "config-view-announcements-log", "config-view-announcements-none",
        )) assertTrue(tr.has(key), "missing $key")
        val sub = slash(ConfigCommand.data.single()).subcommands.first { it.name == "announcements-channel" }
        assertFalse(sub.options.single().isRequired)
        val logChannel = slash(ConfigCommand.data.single()).subcommands.first { it.name == "log-channel" }
        assertFalse(logChannel.options.single().isRequired)
    }

    @Test
    fun logLevelRepliesTranslated() {
        for (key in listOf("cmd-config-log-level-desc", "cmd-config-log-level-opt-level-desc", "log-level-set", "log-level-set-no-channel", "config-view-log-level", "config-view-log-level-value")) {
            assertTrue(tr.has(key), "missing $key")
        }
        for (level in LOG_LEVEL_RANGE) assertTrue(tr.has(levelDescriptionKey(level)), "description of $level")
        val text = logLevelSetText(tr, Locale.EN, 7, hasLogChannel = true)
        assertEquals("The log level is now 7. ${tr.t(Locale.EN, "log-level-7")}", text)
        assertFalse(text.contains("log-level-set-no-channel"))
    }

    // ---- new tests of the pure decision helpers ----

    @Test
    fun logLevelRangeIsZeroToTenAndForgedValuesFail() {
        assertEquals(0, parseLogLevel(0))
        assertEquals(10, parseLogLevel(10))
        for (bad in listOf(-1L, 11L, Long.MAX_VALUE, Long.MIN_VALUE, 4_294_967_296L)) {
            assertEquals("err-internal", assertFailsWith<ModException> { parseLogLevel(bad) }.key, "$bad")
        }
    }

    @Test
    fun noLogChannelNoteOnlyAboveLevelZeroWithoutChannel() {
        val note = tr.t(Locale.EN, "log-level-set-no-channel")
        assertTrue(logLevelSetText(tr, Locale.EN, 3, hasLogChannel = false).endsWith("\n$note"))
        assertFalse(logLevelSetText(tr, Locale.EN, 0, hasLogChannel = false).contains(note))
        assertFalse(logLevelSetText(tr, Locale.EN, 3, hasLogChannel = true).contains(note))
    }

    @Test
    fun announcementsTextShowsWhereNoticesGo() {
        assertEquals(tr.t(Locale.EN, "config-view-announcements-none"), announcementsText(tr, Locale.EN, null))
        assertTrue(announcementsText(tr, Locale.EN, NoticeTarget(NoticeKind.LOG_CHANNEL, 3)).startsWith("<#3> (the modlog channel"))
    }

    @Test
    fun configViewEmbedShowsEverySetting() {
        val settings = GuildSettings(1, Locale.EN, 42, 3, null)
        val e = configViewEmbed(tr, Locale.EN, settings, "<#9>", listOf(7L to Level.MOD))
        assertEquals("PolarBot settings", e.title)
        assertEquals(0x4FA3D1, e.colorRaw and 0xFFFFFF)
        assertEquals(listOf("Modlog channel", "Log level", "Update notices", "Weekly report", "Role levels", "Log everything"), e.fields.map { it.name })
        assertEquals(
            listOf("<#42>", "3: ${tr.t(Locale.EN, "log-level-3")}", "<#9>", tr.t(Locale.EN, "config-view-weekly-report-on"), "<@&7>: Moderator", tr.t(Locale.EN, "config-view-log-everything-off")),
            e.fields.map { it.value },
        )
        assertEquals(listOf(true, false, false, false, false, false), e.fields.map { it.isInline })
        val bare = configViewEmbed(tr, Locale.EN, GuildSettings(1, Locale.EN, null, 0, null), "x", emptyList())
        assertEquals(tr.t(Locale.EN, "config-view-log-channel-none"), bare.fields[0].value)
        assertEquals(tr.t(Locale.EN, "config-view-weekly-report-needs-log"), bare.fields[3].value)
        assertEquals(tr.t(Locale.EN, "config-view-roles-empty"), bare.fields[4].value)
        assertEquals(tr.t(Locale.EN, "config-view-log-everything-on"), configViewEmbed(tr, Locale.EN, settings.copy(logEverything = true), "x", emptyList()).fields[5].value)
        assertEquals(tr.t(Locale.EN, "config-view-log-everything-needs-log"), configViewEmbed(tr, Locale.EN, GuildSettings(1, Locale.EN, null, 0, null, true, true), "x", emptyList()).fields[5].value)
        assertEquals(tr.t(Locale.EN, "config-view-weekly-report-off"), configViewEmbed(tr, Locale.EN, settings.copy(weeklyReport = false), "x", emptyList()).fields[3].value)
        // Many roles still fit the 1024-unit field.
        val many = configViewEmbed(tr, Locale.EN, settings, "x", (1L..200L).map { (100_000_000_000_000_000L + it) to Level.OWNER })
        assertTrue(many.fields[4].value!!.length <= 1024)
    }

    @Test
    fun newCommandsAreRegisteredAsGuildCommands() {
        for (name in listOf("setup", "perms", "config")) {
            assertTrue(Commands.guild.any { it.handles(name) }, name)
            assertFalse(Commands.isOpen(name))
        }
    }
}
