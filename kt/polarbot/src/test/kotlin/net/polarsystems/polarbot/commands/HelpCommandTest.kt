package net.polarsystems.polarbot.commands

import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.visibility.alwaysVisible
import net.polarsystems.polarbot.visibility.requiredLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HelpCommandTest {
    private val tr = CommandDefs.translator
    private val levels = listOf(Level.USER, Level.MOD, Level.ADMIN, Level.OWNER)
    private val allLevels: List<Level?> = levels + listOf(null)

    private fun desc(e: MessageEmbed) = e.description.orEmpty()

    private fun checkLimits(e: MessageEmbed) {
        assertTrue(e.title.orEmpty().length <= MessageEmbed.TITLE_MAX_LENGTH)
        assertTrue(desc(e).length <= MessageEmbed.DESCRIPTION_MAX_LENGTH)
        assertTrue(e.fields.size <= 25)
        for (f in e.fields) {
            assertTrue(f.name!!.length <= 256, f.name)
            assertTrue(f.value!!.isNotEmpty() && f.value!!.length <= 1024)
        }
        assertTrue(e.length <= EMBED_TOTAL_MAX, "${e.length}")
    }

    private fun texts(e: MessageEmbed): String =
        listOf(e.title.orEmpty(), desc(e), e.footer?.text.orEmpty()).joinToString("\n") +
            e.fields.joinToString("") { "\n${it.name}\n${it.value}" }

    private fun mustExist(key: String) {
        assertTrue(tr.has(key), "missing help text $key (add it to help.ftl)")
        assertTrue(tr.t(Locale.EN, key).isNotBlank(), "$key is empty")
    }

    private fun find(name: String) = registry.first { it.name == name }

    /**
     * Every registered command has a group, a summary, an example, details, examples and an explanation for every
     * subcommand and option, so no command ships without help.
     */
    @Test
    fun everyCommandHasHelp() {
        assertTrue(registry.isNotEmpty())
        for (cmd in registry) {
            val name = cmd.name
            assertTrue(GROUPS.any { it.first == name }, "$name: add it to GROUPS")
            for (part in listOf("summary", "example", "details", "examples")) mustExist("help-$name-$part")
            val example = tr.t(Locale.EN, "help-$name-example")
            assertTrue(example.startsWith("/$name"), "$name: example $example must start with /$name")
            assertTrue('\n' !in example && '`' !in example, example)
            val subs = subcommands(cmd)
            if (subs.isEmpty()) {
                for (o in cmd.options) mustExist("help-$name-opt-${o.name}")
            } else {
                for (s in subs) {
                    mustExist("help-$name-sub-${s.key}")
                    for (o in s.options) mustExist("help-$name-sub-${s.key}-opt-${o.name}")
                }
            }
        }
        // No stale entries.
        assertEquals(GROUPS.map { it.first }.distinct(), GROUPS.map { it.first })
        val registered = registry.map { it.name }.toSet()
        for ((n, _) in GROUPS) assertTrue(n in registered, "help GROUPS lists unknown $n")
        for (topic in Topic.entries) {
            mustExist("help-topic-${topic.id}-title")
            mustExist("help-topic-${topic.id}-body")
        }
        for (g in Group.entries) mustExist(g.key)
    }

    @Test
    fun registryHasOnlySlashCommandsAndTheNewOnes() {
        val names = registry.map { it.name }
        assertTrue("Make GIF" !in names)
        for (n in listOf("help", "privacy", "about", "ban", "setup", "gif", "ping")) assertTrue(n in names, n)
        assertTrue("lookup" in names && "scanner" in names, "phase 3 commands: $names")
    }

    @Test
    fun levelsMatchTheCommandsOwnChecks() {
        for (cmd in registry) assertEquals(requiredLevel(cmd.name) ?: Level.USER, commandLevel(cmd), cmd.name)
        assertEquals(Level.ADMIN, levelFor("perms", "list"))
        assertEquals(Level.OWNER, levelFor("perms", "authorize"))
        assertEquals(Level.ADMIN, levelFor("config", "log-level"))
        assertEquals(Level.MOD, levelFor("ban", null))
        assertEquals(Level.USER, levelFor("help", null))
        assertEquals(Level.OWNER, levelFor("nope", null))
        assertEquals(Level.OWNER, levelFor("scanner", "nope"))
        assertEquals(Level.MOD, levelFor("scanner", "analyze"))
        assertEquals(Level.ADMIN, levelFor("scanner", "thresholds"))
        assertEquals(Level.MOD, levelFor("lookup", null))
    }

    @Test
    fun overviewFooterHasTheSupportAddress() {
        for (level in listOf(null, Level.USER, Level.OWNER)) {
            val footer = overviewEmbed(tr, Locale.EN, registry, level).footer!!.text!!
            assertTrue(CONTACT_EMAIL in footer, footer)
            assertTrue(footer.length <= 2048)
        }
    }

    @Test
    fun overviewListsOnlyRunnableCommands() {
        val byLevel = { l: Level? -> desc(overviewEmbed(tr, Locale.EN, registry, l)) }
        val user = byLevel(Level.USER)
        for (shown in listOf("`/help`", "`/about`", "`/privacy`", "`/gif`", "`/ping`")) assertTrue(shown in user, "$shown in $user")
        for (hidden in listOf("`/ban`", "`/scanner`", "`/lookup`", "`/perms`", "`/setup`", "`/modlog`")) assertFalse(hidden in user, "$hidden in $user")
        val mod = byLevel(Level.MOD)
        assertTrue("`/ban`" in mod && "`/modlog`" in mod, mod)
        // `/scanner analyze` is Mod, so `/scanner` shows for mods; `/config` doesn't.
        assertTrue("`/scanner`" in mod && "`/lookup`" in mod, mod)
        assertFalse("`/config`" in mod, mod)
        val admin = byLevel(Level.ADMIN)
        // `/perms list` is Admin, so `/perms` shows.
        for (shown in listOf("`/scanner`", "`/config`", "`/setup`", "`/perms`")) assertTrue(shown in admin, shown)
        val owner = byLevel(Level.OWNER)
        for (cmd in registry) assertTrue("`/${cmd.name}`" in owner, cmd.name)
        // Grouped: General first, Moderation before Configuration, Fun last.
        fun pos(s: String) = owner.indexOf(s).also { assertTrue(it >= 0, s) }
        assertTrue(pos("**General**") < pos("**Moderation**"))
        assertTrue(pos("**Moderation**") < pos("**Scanner**"))
        assertTrue(pos("**Scanner**") < pos("**Configuration**"))
        assertTrue(pos("**Configuration**") < pos("**Privacy**"))
        assertTrue(pos("**Privacy**") < pos("**Fun**"))
        assertTrue(pos("`/ban`") < pos("`/setup`"))
        // Examples are included.
        assertTrue("↳ `/ban user:" in owner, owner)
        assertTrue("your level: **Owner**" in owner, owner)

        // In a DM: only the DM commands.
        val dm = overviewEmbed(tr, Locale.EN, registry, null)
        for (cmd in registry) assertEquals(cmd.name in DM_COMMANDS, "`/${cmd.name}`" in desc(dm), cmd.name)
        assertTrue("in a server" in dm.footer!!.text!!)
    }

    /**
     * The longest overview (Owner) is not cut by Discord's limit: it has every command, the examples of the staff
     * commands, the Fun commands as one line and the closing "More:" line, with room to spare for the next features.
     */
    @Test
    fun theLongestOverviewIsNotTruncatedAndHasRoomToSpare() {
        for (level in listOf(Level.ADMIN, Level.OWNER)) {
            val d = desc(overviewEmbed(tr, Locale.EN, registry, level))
            assertTrue(d.length <= MessageEmbed.DESCRIPTION_MAX_LENGTH - 250, "overview has no room left: ${d.length}")
            assertTrue(d.endsWith(tr.t(Locale.EN, "help-topics")), "the closing line was cut off")
            assertTrue("↳ `/note add" in d && "↳ `/raid status`" in d && "↳ `/check text:" in d, "examples were dropped")
            for (cmd in registry) assertTrue("`/${cmd.name}`" in d, "${cmd.name} missing")
            // Fun: one line of names after the heading, no example lines.
            val funLine = d.substringAfter("**Fun**\n").substringBefore("\n\n")
            assertFalse('\n' in funLine, funLine)
            assertFalse("↳" in funLine, funLine)
            assertTrue("`/ping`" in funLine && "`/explode`" in funLine, funLine)
        }
    }

    @Test
    fun newCommandsAreGroupedAndLeveled() {
        for (n in listOf("purge", "slowmode", "lock", "unlock", "raid", "note")) {
            assertEquals(Group.MODERATION, groupOf(n), n)
            assertEquals(Level.MOD, commandLevel(find(n)), n)
            assertEquals(Level.MOD, requiredLevel(n), n)
        }
        assertEquals(Group.GENERAL, groupOf("check"))
        // /check is open to everyone (also in DMs): always visible, no level.
        assertEquals(Level.USER, commandLevel(find("check")))
        assertTrue(alwaysVisible("check"))
        assertEquals(null, requiredLevel("check"))
        assertEquals(Level.MOD, levelFor("raid", "status"))
        assertEquals(Level.ADMIN, levelFor("raid", "settings"))
        assertEquals(Level.ADMIN, levelFor("scanner", "phrase add"))
        assertEquals(Level.ADMIN, levelFor("scanner", "phrase list"))
        assertEquals(Level.ADMIN, levelFor("config", "weekly-report"))
        assertEquals(Level.ADMIN, levelFor("config", "log-everything"))
        // The overview shows them to the right people.
        val user = desc(overviewEmbed(tr, Locale.EN, registry, Level.USER))
        assertTrue("`/check`" in user)
        for (n in listOf("purge", "slowmode", "lock", "unlock", "raid", "note")) assertFalse("`/$n`" in user, n)
        val mod = desc(overviewEmbed(tr, Locale.EN, registry, Level.MOD))
        for (n in listOf("purge", "slowmode", "lock", "unlock", "raid", "note", "check")) assertTrue("`/$n`" in mod, n)
        // The levels topic names the new commands.
        val levels = tr.t(Locale.EN, "help-topic-levels-body")
        for (n in listOf("/check", "/purge", "/slowmode", "/lock", "/unlock", "/raid on", "/raid settings", "/note", "/lookup")) assertTrue(n in levels, n)
        // Details show the subcommands' own levels.
        val raid = detailEmbed(tr, Locale.EN, find("raid"), Level.OWNER)
        assertTrue("/raid settings · Admin" in raid.fields.map { it.name }, "${raid.fields.map { it.name }}")
        assertTrue("/raid on · Moderator" in raid.fields.map { it.name }, "${raid.fields.map { it.name }}")
    }

    @Test
    fun welcomeAndRolemenuAreAdminConfigurationCommands() {
        for (n in listOf("welcome", "rolemenu")) {
            assertEquals(Group.CONFIGURATION, groupOf(n), n)
            assertEquals(Level.ADMIN, commandLevel(find(n)), n)
            assertEquals(Level.ADMIN, requiredLevel(n), n)
            assertEquals(Level.ADMIN, levelFor(n, "set"), n)
        }
        val mod = desc(overviewEmbed(tr, Locale.EN, registry, Level.MOD))
        val admin = desc(overviewEmbed(tr, Locale.EN, registry, Level.ADMIN))
        for (n in listOf("welcome", "rolemenu")) {
            assertFalse("`/$n`" in mod, n)
            assertTrue("`/$n`" in admin, n)
        }
        val levels = tr.t(Locale.EN, "help-topic-levels-body")
        assertTrue("/welcome" in levels && "/rolemenu" in levels, levels)
        val details = detailEmbed(tr, Locale.EN, find("welcome"), Level.OWNER)
        assertEquals(listOf("/welcome set", "/welcome off", "/welcome test", "/welcome autorole", "/welcome autorole-off").map { "$it · Admin" }, details.fields.map { it.name })
        assertTrue("{user}" in details.description!! && "{server}" in details.description!! && "{count}" in details.description!!, details.description)
    }

    @Test
    fun ticketHasHelpWithPerSubcommandLevels() {
        assertEquals(Group.GENERAL, groupOf("ticket"))
        assertEquals(Level.USER, commandLevel(find("ticket")))
        assertEquals(Level.ADMIN, levelFor("ticket", "panel"))
        assertEquals(Level.MOD, levelFor("ticket", "add"))
        assertEquals(Level.USER, levelFor("ticket", "close"))
        // Everyone's overview lists it.
        for (level in levels) assertTrue("`/ticket`" in desc(overviewEmbed(tr, Locale.EN, registry, level)), "$level")
        val details = detailEmbed(tr, Locale.EN, find("ticket"), Level.OWNER)
        assertEquals(listOf("/ticket panel · Admin", "/ticket close · User", "/ticket add · Moderator"), details.fields.map { it.name })
        assertTrue("one open ticket per server" in details.description!!, details.description)
        val levels = tr.t(Locale.EN, "help-topic-levels-body")
        assertTrue("/ticket close" in levels && "/ticket panel" in levels && "/ticket add" in levels, levels)
        assertTrue("tickets" in tr.t(Locale.EN, "help-topic-privacy-body"))
    }

    @Test
    fun everyEmbedFitsDiscordLimits() {
        for (level in allLevels) {
            val e = overviewEmbed(tr, Locale.EN, registry, level)
            checkLimits(e)
            assertFalse("help-" in texts(e), "untranslated: ${texts(e)}")
            for (cmd in registry) {
                val d = detailEmbed(tr, Locale.EN, cmd, level)
                checkLimits(d)
                val t = texts(d)
                assertFalse("help-" in t, "${cmd.name}: untranslated: $t")
                // `/welcome` documents its own placeholders literally.
                assertFalse('{' in t.replace("{user}", "").replace("{server}", "").replace("{count}", ""), "${cmd.name}: unfilled placeable: $t")
                // Nothing was dropped to fit.
                val subs = subcommands(cmd).size
                val want = if (subs > 0) subs else if (cmd.options.isNotEmpty()) 1 else 0
                assertEquals(want, d.fields.size, cmd.name)
            }
            for (topic in Topic.entries) {
                val e2 = topicEmbed(tr, Locale.EN, topic, level)
                checkLimits(e2)
                assertFalse("help-topic" in texts(e2))
            }
        }
    }

    @Test
    fun detailShowsLevelsOptionsAndExamples() {
        val perms = detailEmbed(tr, Locale.EN, find("perms"), Level.ADMIN)
        val d = desc(perms)
        assertTrue("Admin or higher, depending on the subcommand" in d, d)
        assertTrue("/perms authorize" in d, d)
        val names = perms.fields.map { it.name }
        assertTrue("/perms list · Admin" in names, "$names")
        assertTrue("/perms authorize · Owner" in names, "$names")
        assertTrue("Admin" in perms.footer!!.text!!)

        val ban = detailEmbed(tr, Locale.EN, find("ban"), Level.USER)
        val bd = desc(ban)
        assertTrue("**Required level:** Moderator" in bd, bd)
        assertTrue("You can't run this here" in bd, bd)
        assertTrue("Only works in a server" in bd, bd)
        val options = ban.fields[0].value!!
        assertTrue("• `user` (required)" in options, options)
        assertTrue("• `delete_messages` (optional)" in options, options)

        val scanner = detailEmbed(tr, Locale.EN, find("scanner"), Level.ADMIN)
        val thresholds = scanner.fields.first { it.name!!.startsWith("/scanner thresholds") }
        assertTrue("60, 90 and 97" in thresholds.value!!, thresholds.value)
        assertTrue("• `punish` (optional)" in thresholds.value!!)
        assertFalse("You can't run this here" in desc(scanner))

        val config = detailEmbed(tr, Locale.EN, find("config"), null)
        val logLevel = config.fields.first { it.name!!.startsWith("/config log-level") }
        assertTrue("10: " in logLevel.value!!, logLevel.value)
        // An Admin can run /config: no "can't run this here".
        assertFalse("You can't run this here" in desc(detailEmbed(tr, Locale.EN, find("config"), Level.ADMIN)))

        val about = desc(detailEmbed(tr, Locale.EN, find("about"), null))
        assertTrue("Also works in a DM" in about, about)
        assertTrue("no options" in about, about)
    }

    private fun title(r: HelpReply): String = when (r) {
        is HelpReply.Embed -> r.embed.title.orEmpty()
        is HelpReply.Text -> r.text
    }

    private fun reply(command: String?, topic: Topic?, level: Level?) = helpReplyFor(tr, Locale.EN, command, topic, level)

    @Test
    fun replyPicksCommandThenTopicThenOverview() {
        assertEquals("/ban", title(reply("ban", null, null)))
        assertEquals("/ban", title(reply(" /Ban", null, null)))
        assertEquals("/ban", title(reply("ban", Topic.LEVELS, null)))
        assertEquals("Permission levels", title(reply(null, Topic.LEVELS, null)))
        assertEquals("PolarBot help", title(reply(null, null, null)))
        val unknown = title(reply("`@everyone`", null, Level.OWNER))
        assertTrue(unknown.startsWith("There is no command called `@everyone`"), unknown)
    }

    @Test
    fun suggestionsPreferPrefixMatches() {
        val all = registry.map { it.name }
        assertEquals("help", suggestions(all, "")[0])
        assertEquals(minOf(all.size, 25), suggestions(all, "").size)
        // "timeout" and "untimeout": the prefix match first.
        assertEquals(listOf("timeout", "untimeout"), suggestions(all, "time"))
        assertEquals(listOf("warn", "warnings"), suggestions(all, "/WARN"))
        assertTrue(suggestions(all, "zzz").isEmpty())
        val many = (0 until 40).map { "c$it" }
        assertEquals(25, suggestions(many, "c").size)
    }

    @Test
    fun suggestionsRankPrefixThenOverviewOrderThenSubstring() {
        // Prefix matches first (overview order inside each class), then the rest; unknown names last, by name.
        val names = listOf("zzz-time", "untimeout", "timeout", "aaa-time", "ping")
        assertEquals(listOf("timeout", "untimeout", "aaa-time", "zzz-time"), suggestions(names, " Time "))
        assertEquals(listOf("ping"), suggestions(names, "/pin"))
        // Overview order: General (help, about, ...) before Moderation before Fun.
        assertEquals(listOf("about", "ban", "ping"), suggestions(listOf("ping", "ban", "about"), ""))
    }

    @Test
    fun helpIsADmCommandWithBothOptions() {
        assertTrue("help" in DM_COMMANDS)
        assertTrue(alwaysVisible("help"))
        assertTrue(HelpCommand.acceptsDm("help"))
        val cmd = HelpCommand.data.single() as SlashCommandData
        assertEquals(
            listOf(Triple("command", true, false), Triple("topic", false, false)),
            cmd.options.map { Triple(it.name, it.isAutoComplete, it.isRequired) },
        )
        assertEquals(32, cmd.options[0].maxLength)
        assertEquals(listOf("scanner", "levels", "privacy"), cmd.options[1].choices.map { it.asString })
        assertNotNull(cmd.contexts)
    }
}
