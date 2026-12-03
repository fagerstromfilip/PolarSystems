package net.polarsystems.polarbot.commands

import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.db.ChannelMode
import net.polarsystems.polarbot.db.ChannelRule
import net.polarsystems.polarbot.db.CustomPhrasesRepo
import net.polarsystems.polarbot.db.Db
import net.polarsystems.polarbot.db.HackedAction
import net.polarsystems.polarbot.db.NsfwAction
import net.polarsystems.polarbot.db.PunishAction
import net.polarsystems.polarbot.db.ScanCounts
import net.polarsystems.polarbot.db.ScanRepo
import net.polarsystems.polarbot.db.ScanSettings
import net.polarsystems.polarbot.db.ScanStats
import net.polarsystems.polarbot.db.ScanStatsRepo
import net.polarsystems.polarbot.db.openTempDb
import net.polarsystems.polarbot.moderation.ModException
import net.polarsystems.polarbot.permissions.Level
import net.polarsystems.polarbot.permissions.effectiveLevel
import net.polarsystems.polarbot.scanner.ScannerService
import net.polarsystems.scan.SharedThreatIndex
import net.polarsystems.scan.ThreatIndex
import net.dv8tion.jda.api.Permission
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the `#[test]`s of `commands/scanner.rs`, plus the handler core against a real database. */
class ScannerCommandTest {
    private val tr = CommandDefs.translator
    private val loc = Locale.EN

    private fun keyOf(block: () -> Unit): String = assertFailsWith<ModException> { block() }.key

    // ---- ported from scanner.rs ----

    @Test
    fun scannerSubcommandsRequireAdmin() {
        val cmd = ScannerCommands.data[0] as SlashCommandData
        val subs = cmd.subcommands.map { it.name }
        assertEquals(SCANNER_SUBCOMMANDS, subs, "SCANNER_SUBCOMMANDS must match the definition")
        assertTrue(subs.size <= 25)
        for (sub in SCANNER_SUBCOMMANDS) {
            assertEquals(if (sub == "analyze") Level.MOD else Level.ADMIN, scannerRequiredLevel(sub), sub)
        }
        assertTrue(MOD_SUBCOMMANDS.all { it in SCANNER_SUBCOMMANDS })
        // The phrase group: every subcommand is Admin, as its display name in /help and the command check say.
        val group = cmd.subcommandGroups.single()
        assertEquals("phrase", group.name)
        assertEquals(SCANNER_PHRASE_SUBCOMMANDS, group.subcommands.map { "phrase ${it.name}" })
        for (sub in SCANNER_PHRASE_SUBCOMMANDS) assertEquals(Level.ADMIN, scannerRequiredLevel(sub), sub)
        assertEquals(Level.OWNER, scannerRequiredLevel("phrase"))
        assertEquals(Level.OWNER, scannerRequiredLevel("phrase nope"))
        assertEquals(Level.OWNER, scannerRequiredLevel("add"))
        assertEquals(Level.MOD, MENU_LEVEL)
        // Unknown or missing subcommand => fail closed.
        assertEquals(Level.OWNER, scannerRequiredLevel(null))
        assertEquals(Level.OWNER, scannerRequiredLevel("nope"))
        // Admin may run them, Mod may not.
        val admin = listOf(5L to Level.ADMIN)
        val mod = listOf(5L to Level.MOD)
        val need = scannerRequiredLevel("block")
        assertTrue(effectiveLevel(emptySet(), listOf(5L), admin) >= need)
        assertTrue(effectiveLevel(emptySet(), listOf(5L), mod) < need)
        assertTrue(effectiveLevel(setOf(Permission.ADMINISTRATOR), emptyList(), emptyList()) >= need)
        // (Rust also asserts no default_member_permissions here; `prepareCommands` mutates the shared definitions, so the
        // golden test covers it instead.)
    }

    @Test
    fun domainInputNormalizedAndValidated() {
        val ok = listOf(
            "example.com" to "example.com",
            "  Example.COM  " to "example.com",
            "www.example.com" to "example.com",
            "https://sub.example.com/path?q=1#x" to "example.com",
            "http://example.com:8080/" to "example.com",
            "*.example.com" to "example.com",
            "example.com." to "example.com",
            "shop.example.co.uk" to "example.co.uk",
            "free-nitro.gift" to "free-nitro.gift",
            "HTTPS://WWW.Example.com/x" to "example.com",
            "exämple.com" to "xn--exmple-cua.com",
        )
        for ((input, want) in ok) assertEquals(want, normalizeDomain(input), input)
        // Unicode => punycode.
        val puny = normalizeDomain("dіscord.com") // cyrillic i
        assertTrue(puny.startsWith("xn--"), puny)
        assertTrue(puny.all { it.code < 128 })

        val bad = listOf(
            "", "   ", "com", "localhost", "exa mple.com", "user@example.com", "ftp://example.com",
            "javascript://example.com", "1.2.3.4", "http://[::1]/", "exa_mple.com", "-example.com", "example..com",
            "ex\\ample.com",
        )
        for (input in bad) assertFailsWith<ModException>("$input accepted") { normalizeDomain(input) }
        val long = "${"a.".repeat(130)}com"
        assertTrue(long.length > 253)
        assertEquals("err-scanner-bad-domain", keyOf { normalizeDomain(long) })
        assertEquals("err-scanner-public-suffix", keyOf { normalizeDomain("co.uk") })
        // Official domains normalize fine (the block handler refuses them separately).
        assertEquals("discord.com", normalizeDomain("cdn.discord.com"))
        assertTrue(net.polarsystems.scan.isOfficial("discord.com"))
    }

    @Test
    fun thresholdArgsValidation() {
        val cur = Triple(60, 90, 97)
        assertEquals("err-scanner-thresholds-none", keyOf { mergeThresholds(cur, null, null, null) })
        assertEquals(Triple(50, 90, 97), mergeThresholds(cur, 50, null, null))
        assertEquals(Triple(70, 80, 100), mergeThresholds(cur, 70, 80, 100))
        assertEquals(Triple(90, 90, 90), mergeThresholds(cur, 90, 90, 90))
        assertEquals("err-scanner-thresholds-order", keyOf { mergeThresholds(cur, 95, null, null) })
        assertEquals("err-scanner-thresholds-order", keyOf { mergeThresholds(cur, null, null, 80) })
        for (v in listOf(0L, -1L, 101L, Long.MAX_VALUE)) {
            assertEquals("err-scanner-threshold-range", keyOf { mergeThresholds(cur, v, null, null) }, "$v")
        }

        assertEquals(3600, timeoutSecsFrom("1h"))
        assertEquals(60, timeoutSecsFrom("1m"))
        assertEquals(2_419_200, timeoutSecsFrom("28d"))
        assertEquals("err-scanner-timeout-too-short", keyOf { timeoutSecsFrom("59s") })
        assertTrue(assertFailsWith<ModException.InvalidDuration> { timeoutSecsFrom("29d") }.key == "err-duration-too-long")
        assertFailsWith<ModException.InvalidDuration> { timeoutSecsFrom("soon") }
    }

    @Test
    fun choicesMapToDbEnums() {
        assertEquals(
            listOf(PunishAction.NONE, PunishAction.TIMEOUT, PunishAction.KICK, PunishAction.BAN),
            PUNISH_CHOICES.map { PunishAction.parse(it.second) },
        )
        assertEquals(
            listOf(HackedAction.NONE, HackedAction.DELETE, HackedAction.DELETE_TIMEOUT),
            HACKED_CHOICES.map { HackedAction.parse(it.second) },
        )
        assertEquals(ChannelRule.MONITOR, channelRuleOf("monitor"))
        assertEquals(ChannelRule.EXEMPT, channelRuleOf("exempt"))
        assertNull(channelRuleOf("clear"))
        assertEquals(listOf(ChannelMode.ALL, ChannelMode.SELECTED), CHANNEL_MODE_CHOICES.map { ChannelMode.parse(it.second) })
        assertEquals(
            listOf(NsfwAction.IGNORE, NsfwAction.LOG, NsfwAction.DELETE, NsfwAction.DELETE_TIMEOUT),
            NSFW_CHOICES.map { NsfwAction.parse(it.second) },
        )
    }

    @Test
    fun everyoneRoleRefused() {
        assertEquals("err-scanner-everyone-role", keyOf { validateScannerRole(1_000, 1_000) })
        validateScannerRole(1_000, 1_001)
    }

    @Test
    fun joinLimitedFits() {
        val items = (0 until 500).map { "`domain$it.com`" }
        val s = joinLimited(items, ", ", RULE_LINE_MAX, "None")
        assertTrue(s.codePointCount(0, s.length) <= RULE_LINE_MAX, "${s.length}")
        assertTrue(s.endsWith('…'))
        assertEquals("None", joinLimited(emptyList(), ", ", 100, "None"))
        assertEquals("a, b", joinLimited(listOf("a", "b"), ", ", 100, "None"))
    }

    private fun view(settings: ScanSettings) = StatusView(settings = settings, threatEntries = 1234, adultEntries = 77_000)

    private fun field(e: MessageEmbed, key: String): String? {
        val name = tr.t(loc, key)
        return e.fields.firstOrNull { it.name == name }?.value
    }

    private fun embedLen(e: MessageEmbed): Int =
        (e.title?.codePointCount(0, e.title!!.length) ?: 0) +
            e.fields.sumOf { it.name!!.codePointCount(0, it.name!!.length) + it.value!!.codePointCount(0, it.value!!.length) }

    @Test
    fun statusMarksInactiveSettingsInLogOnlyMode() {
        var s = ScanSettings.defaults(1)
        val inactive = tr.t(loc, "scanner-status-inactive")
        var e = statusEmbed(tr, loc, view(s))
        for (key in listOf("scanner-status-punishment", "scanner-status-hacked")) assertFalse(inactive in field(e, key)!!, key)
        s = s.copy(actionsEnabled = false)
        e = statusEmbed(tr, loc, view(s))
        for (key in listOf("scanner-status-punishment", "scanner-status-hacked")) assertTrue(field(e, key)!!.endsWith(inactive), key)
    }

    @Test
    fun statusModRoleHintOnlyWithoutRole() {
        var s = ScanSettings.defaults(1)
        val hint = tr.t(loc, "scanner-status-mod-role-hint")
        assertTrue(hint in field(statusEmbed(tr, loc, view(s)), "scanner-status-mod-role")!!)
        s = s.copy(modRoleId = 9)
        assertEquals("<@&9>", field(statusEmbed(tr, loc, view(s)), "scanner-status-mod-role"))
    }

    @Test
    fun statusRulesCollapseAndFollowTheMode() {
        var v = view(ScanSettings.defaults(1))
        val noneText = tr.t(loc, "scanner-status-no-rules")
        val monitored = tr.t(loc, "scanner-status-monitored")
        val exempt = tr.t(loc, "scanner-status-exempt-channels")
        assertEquals(noneText, rulesText(tr, loc, v))
        // A monitored channel is irrelevant in `all` mode and not shown.
        v = StatusView(
            v.settings, rules = listOf(5L to ChannelRule.MONITOR, 6L to ChannelRule.EXEMPT), block = setOf("evil.example"),
            threatEntries = 1234, adultEntries = 77_000,
        )
        var t = rulesText(tr, loc, v)
        assertFalse(monitored in t, t)
        assertTrue(exempt in t && "<#6>" in t, t)
        assertTrue("`evil.example`" in t, t)
        assertFalse(tr.t(loc, "scanner-status-allow") in t, t)
        assertEquals(2, t.lines().size)
        // `selected` mode: only the monitored list, shown even when empty.
        v = StatusView(
            v.settings.copy(channelMode = ChannelMode.SELECTED), rules = v.rules, block = v.block,
            threatEntries = 1234, adultEntries = 77_000,
        )
        t = rulesText(tr, loc, v)
        assertTrue(monitored in t && "<#5>" in t, t)
        assertFalse(exempt in t, t)
        v = StatusView(v.settings, threatEntries = 1234, adultEntries = 77_000)
        t = rulesText(tr, loc, v)
        assertTrue(monitored in t && "None" in t, t)
    }

    @Test
    fun statusEmbedShowsCountersWithinLimits() {
        val stats = ScanStats(ScanCounts(3, 1), ScanCounts(42, 17))
        var v = StatusView(ScanSettings.defaults(1), threatEntries = 1234, adultEntries = 77_000, stats = stats)
        val statsText = field(statusEmbed(tr, loc, v), "scanner-status-stats")!!
        for (n in listOf("3", "1", "42", "17")) assertTrue(n in statsText, statsText)
        // Huge lists stay within the field and embed limits.
        v = StatusView(
            ScanSettings.defaults(1),
            rules = (1L until 400).map { it to ChannelRule.EXEMPT },
            exemptRoles = (1L until 400).toList(),
            allow = (0 until 500).map { "allowed$it.example" }.toSet(),
            block = (0 until 500).map { "blocked$it.example" }.toSet(),
            threatEntries = 1234, adultEntries = 77_000, stats = stats,
        )
        val e = statusEmbed(tr, loc, v)
        assertTrue(e.fields.size <= 25)
        for (f in e.fields) {
            assertTrue(f.value!!.codePointCount(0, f.value!!.length) <= 1024, f.name)
            assertFalse("scanner-" in f.value!!, "${f.name}: ${f.value}")
        }
        assertTrue(embedLen(e) <= 6000)
        assertEquals(4, rulesText(tr, loc, v).lines().size)
    }

    @Test
    fun punishmentTextFormatsTimeout() {
        var s = ScanSettings.defaults(1)
        assertTrue("1 h" in punishmentText(tr, loc, s), punishmentText(tr, loc, s))
        s = s.copy(punishAction = PunishAction.BAN)
        assertEquals("Ban", punishmentText(tr, loc, s))
    }

    @Test
    fun statusShowsNsfwLinks() {
        var s = ScanSettings.defaults(1)
        var v = field(statusEmbed(tr, loc, view(s)), "scanner-status-nsfw")!!
        assertTrue("77000" in v || "77,000" in v, v)
        assertTrue(tr.t(loc, "scanner-nsfw-delete") in v, v)
        assertFalse(tr.t(loc, "scanner-status-inactive") in v)
        // Log-only mode marks a deleting NSFW setting inactive, not a logging one.
        s = s.copy(actionsEnabled = false)
        v = field(statusEmbed(tr, loc, view(s)), "scanner-status-nsfw")!!
        assertTrue(tr.t(loc, "scanner-status-inactive") in v, v)
        s = s.copy(nsfwAction = NsfwAction.LOG)
        v = field(statusEmbed(tr, loc, view(s)), "scanner-status-nsfw")!!
        assertFalse(tr.t(loc, "scanner-status-inactive") in v, v)
        for (a in NsfwAction.entries) assertTrue(tr.has(nsfwKey(a)))
        assertEquals(Level.ADMIN, scannerRequiredLevel("nsfw-links"))
    }

    @Test
    fun scannerKeysExist() {
        val keys = mutableListOf(
            "scanner-status-title", "scanner-status-enabled", "scanner-status-actions", "scanner-actions-status-on",
            "scanner-actions-status-off", "scanner-actions-on", "scanner-actions-off", "scanner-status-thresholds",
            "scanner-status-thresholds-value", "scanner-status-punishment", "scanner-status-hacked", "scanner-status-mod-role",
            "scanner-status-invites", "scanner-status-channel-mode", "scanner-status-monitored", "scanner-status-exempt-channels",
            "scanner-status-exempt-roles", "scanner-status-allow", "scanner-status-block", "scanner-status-threat",
            "scanner-status-nsfw", "scanner-status-nsfw-lists", "scanner-nsfw-ignore", "scanner-nsfw-log", "scanner-nsfw-delete",
            "scanner-nsfw-delete-timeout", "scanner-nsfw-set", "scanner-nsfw-log-only-hint", "cmd-scanner-nsfw-links-desc",
            "cmd-scanner-nsfw-links-opt-action-desc", MENU_DESC_KEY, "scanner-status-inactive", "scanner-status-mod-role-hint",
            "scanner-status-stats", "scanner-status-stats-value", "scanner-status-rules", "scanner-status-no-rules",
            "err-analyze-nothing", "err-analyze-bad-link", "err-analyze-other-guild", "err-analyze-no-access",
            "err-analyze-message-unavailable", "scanner-analyze-title", "scanner-analyze-dry-run", "scanner-analyze-footer",
            "scanner-analyze-field-rating", "scanner-analyze-field-would", "scanner-analyze-field-reasons",
            "scanner-analyze-field-domains", "scanner-analyze-field-attachment", "scanner-analyze-rating-value",
            "scanner-analyze-scanner-score", "scanner-analyze-no-reasons", "scanner-analyze-more",
            "scanner-analyze-attachment-clean", "scanner-analyze-image-later", "scanner-analyze-source-text",
            "scanner-analyze-source-message", "scanner-analyze-source-attachments", "scanner-analyze-band-low",
            "scanner-analyze-band-elevated", "scanner-analyze-band-high", "scanner-analyze-band-severe",
            "scan-reason-attachment-executable", "scan-reason-attachment-script", "scan-reason-attachment-double-extension",
            "scan-reason-attachment-type-mismatch", "scanner-none", "scanner-on", "scanner-off", "scanner-punish-none",
            "scanner-punish-timeout", "scanner-punish-kick", "scanner-punish-ban", "scanner-invites-allowed",
            "scanner-invites-flagged", "scanner-enabled", "scanner-disabled", "scanner-thresholds-set", "scanner-punishment-set",
            "scanner-hacked-set", "scanner-mod-role-set", "scanner-mod-role-cleared", "scanner-invites-on", "scanner-invites-off",
            "scanner-channel-monitor", "scanner-channel-exempt", "scanner-channel-cleared", "scanner-channel-mode-set",
            "scanner-channel-mode-selected-hint", "scanner-exempt-role-added", "scanner-exempt-role-removed",
            "scanner-domain-allowed", "scanner-domain-blocked", "scanner-domain-unlisted", "err-scanner-thresholds-none",
            "err-scanner-threshold-range", "err-scanner-thresholds-order", "err-scanner-timeout-too-short",
            "err-scanner-bad-domain", "err-scanner-public-suffix", "err-scanner-official-domain", "err-scanner-domain-not-listed",
            "err-scanner-unknown-channel", "err-scanner-unknown-role", "err-scanner-everyone-role",
        )
        keys += HackedAction.entries.map(::hackedKey)
        keys += ChannelMode.entries.map(::modeKey)
        keys += listOf("image", "video", "audio", "executable", "script", "archive", "document", "other").map { "scanner-analyze-class-$it" }
        for (key in keys) assertTrue(tr.has(key), "missing $key")
    }

    // ---- the handler core against a database ----

    @TempDir
    lateinit var tmp: Path

    private class FakeGateway : ScannerCommandGateway {
        val channels = mutableMapOf<Long, Long>()
        val roles = mutableSetOf<Pair<Long, Long>>()
        override suspend fun channelGuildId(channelId: Long): Long? = channels[channelId]
        override suspend fun roleInGuild(guildId: Long, roleId: Long): Boolean = (guildId to roleId) in roles
        override suspend fun presserCanRead(channelId: Long): Boolean = false
        override suspend fun fetchMessage(channelId: Long, messageId: Long): AnalyzeMessage? = null
    }

    private class Opts(val values: Map<String, Any?>) : ScannerOptions {
        override fun string(name: String) = values[name] as String?
        override fun long(name: String) = (values[name] as Number?)?.toLong()
        override fun boolean(name: String) = values[name] as Boolean?
    }

    private val g = 10L

    private class Env(val db: Db, val service: ScannerService, val deps: ScannerDeps, val gateway: FakeGateway)

    private fun env(): Env {
        val db = openTempDb(tmp)
        val service = ScannerService(db, SharedThreatIndex(ThreatIndex.empty()))
        val gateway = FakeGateway().also { it.roles += g to 7L; it.channels[20] = g; it.channels[99] = 11 }
        return Env(db, service, ScannerDeps(ScanRepo(db), ScanStatsRepo(db), service, tr, gateway, CustomPhrasesRepo(db)), gateway)
    }

    private fun Env.run(sub: String, vararg o: Pair<String, Any?>): String =
        when (val r = runBlocking { runScannerSub(deps, g, 1, loc, sub, Opts(o.toMap())) }) {
            is ScannerReply.Text -> r.text
            is ScannerReply.Embed -> "embed:${r.embed.title}"
        }

    private fun Env.cfg() = runBlocking { service.guildConfig(g) }

    @Test
    fun everyChangeInvalidatesTheScannerCache() {
        val e = env()
        assertTrue(e.cfg().settings.enabled)
        e.run("disable")
        assertFalse(e.cfg().settings.enabled)
        e.run("enable")
        assertTrue(e.cfg().settings.enabled)
        e.run("actions", "enabled" to false)
        assertFalse(e.cfg().settings.actionsEnabled)
        e.run("thresholds", "log" to 50L, "delete" to 80L)
        assertEquals(Triple(50, 80, 97), e.cfg().settings.let { Triple(it.logThreshold, it.deleteThreshold, it.punishThreshold) })
        e.run("punishment", "action" to "kick")
        assertEquals(PunishAction.KICK, e.cfg().settings.punishAction)
        e.run("punishment", "action" to "timeout", "duration" to "2d")
        assertEquals(172_800, e.cfg().settings.timeoutSecs)
        e.run("hacked", "action" to "none")
        assertEquals(HackedAction.NONE, e.cfg().settings.hackedAction)
        e.run("mod-role", "role" to 7L)
        assertEquals(7L, e.cfg().settings.modRoleId)
        e.run("mod-role")
        assertNull(e.cfg().settings.modRoleId)
        e.run("invites", "allow" to true)
        assertTrue(e.cfg().settings.allowInvites)
        e.run("channel", "channel" to 20L, "rule" to "exempt")
        assertEquals(ChannelRule.EXEMPT, e.cfg().channelRules[20])
        e.run("channel", "channel" to 20L, "rule" to "clear")
        assertNull(e.cfg().channelRules[20])
        e.run("channel-mode", "mode" to "selected")
        assertEquals(ChannelMode.SELECTED, e.cfg().settings.channelMode)
        e.run("exempt-role", "role" to 7L, "exempt" to true)
        assertEquals(setOf(7L), e.cfg().exemptRoles)
        e.run("exempt-role", "role" to 7L, "exempt" to false)
        assertTrue(e.cfg().exemptRoles.isEmpty())
        e.run("nsfw-links", "action" to "log")
        assertEquals(NsfwAction.LOG, e.cfg().settings.nsfwAction)
    }

    @Test
    fun domainCommandsNormalizeBeforeStoring() {
        val e = env()
        assertTrue("example.com" in e.run("allow", "domain" to "https://WWW.Example.com/path?x=1"))
        assertEquals(setOf("example.com"), e.cfg().allow)
        e.run("block", "domain" to "  *.Sub.Evil-Site.net  ")
        assertEquals(setOf("evil-site.net"), e.cfg().block)
        e.run("allow", "domain" to "exämple.com")
        assertTrue("xn--exmple-cua.com" in e.cfg().allow)
        // Unlisting also normalizes, so a URL removes the entry; a domain that is not listed is refused.
        e.run("unlist", "domain" to "http://evil-site.net/x")
        assertTrue(e.cfg().block.isEmpty())
        assertEquals("err-scanner-domain-not-listed", keyOf { e.run("unlist", "domain" to "evil-site.net") })
        // Bad input never reaches the database.
        assertEquals("err-scanner-bad-domain", keyOf { e.run("allow", "domain" to "1.2.3.4") })
        assertEquals("err-scanner-public-suffix", keyOf { e.run("block", "domain" to "co.uk") })
        assertEquals("err-scanner-official-domain", keyOf { e.run("block", "domain" to "cdn.discord.com") })
        assertEquals(setOf("example.com", "xn--exmple-cua.com"), ScanRepo(e.db).domains(g).first)
        assertTrue(ScanRepo(e.db).domains(g).second.isEmpty())
        // The list is the stored one: allow then block moves it.
        e.run("block", "domain" to "example.com")
        assertTrue("example.com" in ScanRepo(e.db).domains(g).second)
        assertFalse("example.com" in ScanRepo(e.db).domains(g).first)
    }

    @Test
    fun foreignRolesAndChannelsAreRefused() {
        val e = env()
        assertEquals("err-scanner-unknown-role", keyOf { e.run("mod-role", "role" to 8L) })
        assertEquals("err-scanner-everyone-role", keyOf { e.run("mod-role", "role" to g) })
        assertEquals("err-scanner-unknown-role", keyOf { e.run("exempt-role", "role" to 8L, "exempt" to true) })
        assertEquals("err-scanner-unknown-channel", keyOf { e.run("channel", "channel" to 99L, "rule" to "monitor") })
        assertEquals("err-scanner-unknown-channel", keyOf { e.run("channel", "channel" to 55L, "rule" to "monitor") })
        // A stale rule or exemption (the channel or role is gone) can always be removed.
        val repo = ScanRepo(e.db)
        repo.setChannelRule(g, 55, ChannelRule.MONITOR)
        repo.setExemptRole(g, 8, true)
        e.service.invalidate(g)
        e.run("channel", "channel" to 55L, "rule" to "clear")
        e.run("exempt-role", "role" to 8L, "exempt" to false)
        assertTrue(repo.channelRules(g).isEmpty())
        assertTrue(repo.exemptRoles(g).isEmpty())
    }

    @Test
    fun invalidInputChangesNothing() {
        val e = env()
        assertEquals("err-scanner-thresholds-none", keyOf { e.run("thresholds") })
        assertEquals("err-scanner-thresholds-order", keyOf { e.run("thresholds", "log" to 99L) })
        assertEquals("err-scanner-timeout-too-short", keyOf { e.run("punishment", "action" to "timeout", "duration" to "30s") })
        assertEquals(ScanSettings.defaults(g), e.cfg().settings)
    }

    @Test
    fun repliesMentionRolesAndChannelsOnlyAsText() {
        val e = env()
        assertTrue("<@&7>" in e.run("mod-role", "role" to 7L))
        assertTrue("<#20>" in e.run("channel", "channel" to 20L, "rule" to "monitor"))
        assertTrue(tr.t(loc, "scanner-channel-mode-selected-hint") in e.run("channel-mode", "mode" to "selected"))
        e.run("actions", "enabled" to false)
        assertTrue(tr.t(loc, "scanner-nsfw-log-only-hint") in e.run("nsfw-links", "action" to "delete"))
        assertTrue(e.run("status").startsWith("embed:"))
    }
}
