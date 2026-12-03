package net.polarsystems.polarbot.release

import kotlinx.coroutines.runBlocking
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.BuildInfo
import net.polarsystems.polarbot.db.GuildsRepo
import net.polarsystems.polarbot.db.MetaRepo
import net.polarsystems.polarbot.db.NoticeSettings
import net.polarsystems.polarbot.db.openTempDb
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseTest {
    private val tr = Translator()

    private val sample = "# Changelog\n\nIntro.\n\n## [Unreleased]\n\n## [0.3.0] - 2026-10-22\n\n" +
        "### Added\n- `/help`.\n- Update notice.\n\n## [0.2.0] - 2026-10-21\n\n" +
        "### Added\n- Scanner.\n\n## [0.1.0]\n\n- First.\n\n" +
        "[0.1.0]: https://example.com/0.1.0\n"

    @Test
    fun extractsTheVersionsSection() {
        assertEquals("### Added\n- `/help`.\n- Update notice.", changelogSection(sample, "0.3.0"))
        assertEquals("### Added\n- Scanner.", changelogSection(sample, "0.2.0"))
        // Last section stops at the link reference definitions.
        assertEquals("- First.", changelogSection(sample, "0.1.0"))
        // Missing, empty, and prefix-only matches.
        assertNull(changelogSection(sample, "0.4.0"))
        assertNull(changelogSection(sample, "Unreleased"))
        assertNull(changelogSection(sample, "0.3"))
        assertNull(changelogSection("", "0.3.0"))
        // No trailing newline after the last section.
        assertEquals("- x", changelogSection("## [1.0.0]\n- x", "1.0.0"))
    }

    @Test
    fun realChangelogHasASectionForTheBuildVersion() {
        // A release build: its version is the newest changelog section, so the release notice has notes to post.
        // A pre-release build (x.y.z-dev) is ahead of it: the changelog then has an Unreleased section on top.
        val newest = Regex("(?m)^## \\[(\\d[^\\]]*)]").find(CHANGELOG)!!.groupValues[1]
        if (BuildInfo.VERSION.contains('-')) {
            assertTrue(CHANGELOG.contains("## [Unreleased]"), "a pre-release build needs an Unreleased section")
            assertTrue(BuildInfo.VERSION.substringBefore('-') != newest, "the pre-release must be ahead of $newest")
        } else {
            assertEquals(newest, BuildInfo.VERSION)
            assertNotNull(changelogSection(CHANGELOG, BuildInfo.VERSION))
        }
        val section = assertNotNull(changelogSection(CHANGELOG, "0.2.0"))
        assertFalse(section.contains("## ["), section)
        // The 0.4.0 notice: a non-empty section that stops at the next version heading.
        val notes = assertNotNull(changelogSection(CHANGELOG, "0.4.0"))
        assertFalse(notes.contains("## ["), notes)
        assertTrue(notes.contains("### Changed"), notes)
    }

    @Test
    fun fitLinesKeepsWholeLinesWithinLimit() {
        assertEquals("a\nb", fitLines("a\nb", 10, "more"))
        val text = (0 until 500).joinToString("\n") { "- line $it with some text" }
        var out = fitLines(text, EMBED_DESCRIPTION_MAX, "Full changelog: x")
        assertTrue(out.codePointCount(0, out.length) <= EMBED_DESCRIPTION_MAX)
        assertTrue(out.endsWith("\n…\nFull changelog: x"), out)
        assertTrue(out.startsWith("- line 0 with some text\n- line 1"))
        for (line in out.lines().filter { it.startsWith("- line") }) assertTrue(line.endsWith("with some text"), line)
        // A single overlong line is cut, multi-byte safe.
        val long = "ö".repeat(10_000)
        out = fitLines(long, 100, "more")
        assertTrue(out.codePointCount(0, out.length) <= 100)
        assertTrue(out.endsWith("\n…\nmore"))
        // A tiny limit still holds.
        assertTrue(fitLines(long, 3, "more").length <= 3)
    }

    private fun cand(id: Long, name: String, position: Long, sendable: Boolean) = ChannelCandidate(id, name, position, sendable)

    @Test
    fun channelNamesMatchLoosely() {
        for (name in listOf(
            "staff-announcements", "📢・staff-announcements", "Staff Announcements", "staff_announcement", "STAFF-NEWS",
            "┃mod-announcements┃", "staff updates", "🤖bot-updates",
        )) assertTrue(isAnnouncementName(name), name)
        for (name in listOf("announcements", "staff", "staff-chat", "general", "staff-announcements-archive", "")) {
            assertFalse(isAnnouncementName(name), name)
        }
        assertEquals("staffannouncements", normalizeChannelName("📢・Staff-Announcements!"))
    }

    @Test
    fun resolutionOrder() {
        val chans = listOf(
            cand(5, "general", 0, true),
            cand(7, "📢・staff-news", 4, true),
            cand(6, "Staff Announcements", 2, true),
            cand(8, "staff-announcements", 1, false),
        )
        // Configured wins over everything.
        assertEquals(NoticeTarget(NoticeKind.CONFIGURED, 1), resolveNoticeChannel(1, chans, 99, 2))
        // Detected: the first sendable match by position (8 is not sendable).
        assertEquals(NoticeTarget(NoticeKind.DETECTED, 6), resolveNoticeChannel(null, chans, 99, 2))
        // No match: the log channel, only with a level above 0.
        val plain = listOf(cand(5, "general", 0, true), cand(8, "staff-announcements", 1, false))
        assertEquals(NoticeTarget(NoticeKind.LOG_CHANNEL, 99), resolveNoticeChannel(null, plain, 99, 2))
        assertNull(resolveNoticeChannel(null, plain, 99, 0))
        assertNull(resolveNoticeChannel(null, plain, null, 5))
        // A detected or configured channel is used even at log level 0.
        assertEquals(NoticeTarget(NoticeKind.DETECTED, 6), resolveNoticeChannel(null, chans, 99, 0))
        // Same position: the lower id.
        val tie = listOf(cand(12, "bot-updates", 3, true), cand(11, "staff-updates", 3, true))
        assertEquals(NoticeTarget(NoticeKind.DETECTED, 11), resolveNoticeChannel(null, tie, null, 0))
    }

    /** P2-6: /config view resolves the notice channel with the same function as the notices. */
    @Test
    fun configViewUsesTheSameResolutionAsTheNotices() {
        val chans = listOf(cand(6, "Staff Announcements", 2, true))
        val viaView = resolveNoticeChannel(null, chans, 99, 2)
        val viaNotices = noticeTargets(listOf(NoticeSettings(1, null, 99, 2)), emptyList()) { chans }
        assertEquals(listOf(1L to viaView!!), viaNotices)
        assertEquals(NoticeKind.DETECTED, viaView.kind)
    }

    @Test
    fun oneTargetPerGuild() {
        val stored = listOf(NoticeSettings(2, 20, 21, 2), NoticeSettings(3, null, 31, 0))
        // Guild 2 is both stored and cached; 4 is cached only and has a staff channel; 5 is cached only without one.
        val cached = listOf(4L, 2L, 5L, 2L)
        val targets = noticeTargets(stored, cached) { g ->
            when (g) {
                2L -> listOf(cand(22, "staff-announcements", 0, true))
                4L -> listOf(cand(40, "staff-announcements", 0, true))
                else -> emptyList()
            }
        }
        assertEquals(listOf(2L to NoticeTarget(NoticeKind.CONFIGURED, 20), 4L to NoticeTarget(NoticeKind.DETECTED, 40)), targets)
    }

    @Test
    fun announcesOnlyNewerVersions() {
        assertTrue(shouldAnnounce(null, "0.3.0"))
        assertTrue(shouldAnnounce("garbage", "0.3.0"))
        assertTrue(shouldAnnounce("0.2.0", "0.3.0"))
        assertTrue(shouldAnnounce("0.3.0", "0.3.1"))
        assertTrue(shouldAnnounce("0.9.0", "0.10.0"))
        assertFalse(shouldAnnounce("0.3.0", "0.3.0"))
        // Rollback: nothing.
        assertFalse(shouldAnnounce("0.4.0", "0.3.0"))
        assertFalse(shouldAnnounce(null, "not-a-version"))
        assertEquals(Triple(1L, 2L, 3L), parseVersion("1.2.3-rc.1"))
        assertNull(parseVersion("1.2"))
        assertNull(parseVersion("1.2.3.4"))
    }

    @Test
    fun preReleaseVersionsAreNotAnnounced() {
        assertFalse(shouldAnnounce(null, "0.5.0-dev"))
        assertFalse(shouldAnnounce("0.3.2", "0.5.0-dev"))
        assertFalse(shouldAnnounce("garbage", "1.0.0-rc.1"))
        // Build metadata alone is not a pre-release.
        assertTrue(shouldAnnounce("0.3.2", "0.4.0+build5"))
        assertTrue(shouldAnnounce("0.3.2", "0.4.0"))
    }

    @Test
    fun claimsEachVersionOnce(@TempDir tmp: Path) {
        val meta = MetaRepo(openTempDb(tmp))
        assertTrue(claimAnnouncement(meta, "0.3.0"))
        // Same version again (restart): never twice.
        assertFalse(claimAnnouncement(meta, "0.3.0"))
        // Rollback: nothing, and the newer version stays stored.
        assertFalse(claimAnnouncement(meta, "0.2.0"))
        assertEquals("0.3.0", meta.get(ANNOUNCED_KEY))
        // Upgrade: once.
        assertTrue(claimAnnouncement(meta, "0.4.0"))
        assertFalse(claimAnnouncement(meta, "0.4.0"))
        assertFalse(claimAnnouncement(meta, "0.3.0"))
        // A dev build claims nothing, so the real release is still announced.
        assertFalse(claimAnnouncement(meta, "0.5.0-dev"))
        assertEquals("0.4.0", meta.get(ANNOUNCED_KEY))
    }

    @Test
    fun sharesTheMetaKeyWithTheRustBot() {
        assertEquals("announced_version", ANNOUNCED_KEY)
    }

    @Test
    fun noticeEmbedFitsDiscordLimits() {
        val embed = noticeEmbed(tr, Locale.EN, "0.3.0", sample)
        assertEquals("PolarBot updated to v0.3.0", embed.title)
        val desc = embed.description!!
        assertTrue(desc.length <= EMBED_DESCRIPTION_MAX)
        assertTrue(desc.contains("- Update notice."), desc)
        val footer = embed.footer!!.text!!
        assertTrue(footer.contains(BuildInfo.GIT_REV), footer)
        assertFalse("${embed.title}$desc$footer".contains("update-notice"))
        assertEquals(changelogUrl(), embed.url)
        assertEquals(0x5865F2, embed.colorRaw and 0xFFFFFF)

        // Missing section: a short fallback with the changelog link.
        val none = noticeEmbed(tr, Locale.EN, "9.9.9", sample).description!!
        assertTrue(none.contains("No release notes"), none)
        assertTrue(none.contains(changelogUrl()), none)

        // Huge section: truncated with the link.
        val huge = "## [1.0.0]\n" + "- a long changelog line\n".repeat(1000)
        val big = noticeEmbed(tr, Locale.EN, "1.0.0", huge).description!!
        assertTrue(big.length <= EMBED_DESCRIPTION_MAX)
        assertTrue(big.endsWith(changelogUrl()), big)
    }

    @Test
    fun announceUpdatePostsOncePerGuildAndOnlyOnce(@TempDir tmp: Path) = runBlocking {
        val db = openTempDb(tmp)
        val meta = MetaRepo(db)
        val guilds = GuildsRepo(db)
        guilds.setAnnouncementsChannel(2, 20)
        val posted = mutableListOf<Pair<Long, Long>>()
        suspend fun run(version: String) = announceUpdate(
            meta, guilds, tr, version, sample, guildWaitMs = 0, postDelayMs = 0,
            cachedGuilds = { listOf(2L, 4L) },
            candidates = { g -> if (g == 4L) listOf(cand(40, "staff-news", 0, true)) else emptyList() },
            post = { g, c, e ->
                if (g == 4L && posted.size > 5) error("boom")
                posted += g to c
                assertTrue(e.description!!.contains("Update notice"))
            },
        )
        run("0.3.0")
        assertEquals(listOf(2L to 20L, 4L to 40L), posted)
        run("0.3.0")
        assertEquals(2, posted.size)
        // A failing guild does not stop the others.
        posted.clear()
        announceUpdate(
            meta, guilds, tr, "0.3.1", sample, guildWaitMs = 0, postDelayMs = 0,
            cachedGuilds = { listOf(2L, 4L) }, candidates = { listOf(cand(40, "staff-news", 0, true)) },
            post = { g, c, _ -> if (g == 2L) error("no access") else posted += g to c },
        )
        assertEquals(listOf(4L to 40L), posted)
        // A pre-release build posts nothing and claims nothing.
        posted.clear()
        run("0.5.0-dev")
        assertTrue(posted.isEmpty())
        assertEquals("0.3.1", meta.get(ANNOUNCED_KEY))
    }
}
