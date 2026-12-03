package net.polarsystems.scan

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Port of the `content.rs` tests. */
class ContentTest {
    private val now = 1_800_000_000L
    private val old = now - 400 * 86_400

    private fun input(content: String) = MessageInput(
        guildId = 1, channelId = 2, messageId = 3, authorId = 4, content = content, attachmentNames = emptyList(),
        accountCreatedAt = old, joinedAt = old, mentionCount = 0, roleMentionCount = 0, isEdit = false, priorPunishments = 0,
    )

    private fun url(raw: String, host: String, registrable: String) =
        Link(raw, host, host, registrable, isIp = false, isPunycode = false, maskedText = null)

    private fun run(inp: MessageInput, urls: List<Link>, allowInvites: Boolean): List<Signal> =
        contentSignals(inp, urls, GuildLists(emptySet(), emptySet(), allowInvites), now)

    private fun kinds(sigs: List<Signal>) = sigs.map { it.kind }

    private fun phrases(sigs: List<Signal>) = sigs.filter { it.kind == SignalKind.ScamPhrase }.map { it.detail.args[0].second }

    @Test
    fun normalizeBasics() {
        assertEquals("free nitro", normalizeText("  FREE\t\n  Nitro  "))
        assertEquals("free nitro", normalizeText("fr​ee ni﻿tro"))
        assertEquals("free nitro", normalizeText("ｆｒｅｅ ｎｉｔｒｏ"))
        assertEquals("free nitro", normalizeText("𝐟𝐫𝐞𝐞 𝐧𝐢𝐭𝐫𝐨"))
        assertEquals("free nitro 4 all stetm", normalizeText("fr33 n1tr0 4 @ll 5te7m"))
        assertEquals("first 100 users", normalizeText("first 100 users"))
        assertEquals("", normalizeText(""))
    }

    @Test
    fun leetFoldingNeverTouchesUrls() {
        for (u in listOf(
            "https://d1sc0rd-g1ft.com/n1tr0",
            "http://192.168.0.1/adm1n",
            "www.st3am.com",
            "st3amcommun1ty.com/tr4de",
            "d1sc0rd.gg/4bc123",
            "discord.gift/aB3x7",
        )) {
            val lower = u.lowercase()
            assertEquals(lower, normalizeText(u), u)
            assertEquals("free $lower nitro", normalizeText("fr33 $u n1tr0"), u)
        }
        // Markdown link: text folded, URL untouched.
        assertEquals("[free nitro](https://d1sc0rd.c0m/x1)", normalizeText("[fr33 n1tr0](https://d1sc0rd.c0m/x1)"))
        // Mentions keep their ids.
        assertEquals("hi <@1234567> all", normalizeText("hi <@1234567> 4ll"))
    }

    @Test
    fun freeNitroVariantsAndLeet() {
        for (text in listOf(
            "free nitro",
            "FREE NITRO!!!",
            "Get your Fr33 N1tr0 here",
            "fr​ee ni‍tro",
            "ｆｒｅｅ ｎｉｔｒｏ",
            "free     nitro",
            "free-nitro for everyone",
            "[free nitro](https://example.com)",
            "fr3e n!tro? no: free nitr0.",
        )) {
            val sigs = run(input(text), emptyList(), false)
            assertTrue("free nitro" in phrases(sigs), "$text: $sigs")
            assertTrue(sigs.all { it.kind == SignalKind.ScamPhrase }, text)
        }
        // Repeats count once.
        val sigs = run(input("free nitro free nitro FREE NITRO"), emptyList(), false)
        assertEquals(listOf("free nitro"), phrases(sigs))
        assertEquals(3.0f, sigs[0].weight)

        // Other bank entries, incl. the spec's examples.
        for ((text, phrase) in listOf(
            "Hey, I accidentally reported you, sorry" to "accidentally reported",
            "who's first? click" to "whos first",
            "Only for the first 100 users" to "first 100 users",
            "Your account will be disabled in 24h" to "account will be disabled",
            "bro can you try my game pls" to "try my game",
            "onlyfans leaks inside" to "onlyfans leak",
            "Steam gift cards for you" to "steam gift card",
            "dm me for details" to "dm me for",
            "@irdrop live now" to "airdrop",
        )) {
            assertTrue(phrase in phrases(run(input(text), emptyList(), false)), text)
        }
        // Whole words only.
        assertTrue(phrases(run(input("freenitro"), emptyList(), false)).isEmpty())
        assertTrue(phrases(run(input("withdrawing"), emptyList(), false)).isEmpty())
        // A URL alone is not a phrase (links are Task A's).
        assertTrue(phrases(run(input("https://free-nitro.com"), emptyList(), false)).isEmpty())
    }

    @Test
    fun phraseBankIsInPhraseForm() {
        for ((p, w) in PHRASES) {
            assertEquals(p, phraseText(normalizeText(p)), p)
            assertTrue(w in 1.0f..3.0f, p)
        }
        // Rust also asserts its Aho-Corasick matcher built; the Kotlin matcher is plain substring search.
        assertEquals(PHRASES.size, PHRASES.map { it.first }.toSet().size, "duplicate phrase")
    }

    @Test
    fun phraseCap() {
        val text = "free nitro giveaway! nitro for free, steam gift card, try my game, " +
            "claim your airdrop, promo code, check my bio"
        val sigs = run(input(text), emptyList(), false)
        val p = phrases(sigs)
        assertEquals(MAX_PHRASE_HITS, p.size, "$p")
        // The strongest ones are kept.
        assertTrue("free nitro" in p && "nitro for free" in p)
        assertTrue(sigs.sumOf { it.weight.toDouble() } <= 3.0 * MAX_PHRASE_HITS)
    }

    @Test
    fun accountAgeOnlyWithLinkOrPhrase() {
        val inp = input("hello everyone, nice to meet you all").copy(
            accountCreatedAt = now - 3_600, joinedAt = now - 60, priorPunishments = 5,
        )
        assertTrue(run(inp, emptyList(), false).isEmpty())

        // With a link.
        val link = listOf(url("https://example.com/x", "example.com", "example.com"))
        val k = kinds(run(inp, link, false))
        assertTrue(SignalKind.NewAccount in k)
        assertTrue(SignalKind.RecentlyJoined in k)
        assertTrue(SignalKind.PriorPunishments in k)

        // With a phrase.
        val sigs = run(inp.copy(content = "free nitro"), emptyList(), false)
        val k2 = kinds(sigs)
        assertTrue(SignalKind.NewAccount in k2 && SignalKind.RecentlyJoined in k2)
        assertEquals(PRIOR_PUNISHMENT_CAP, sigs.find { it.kind == SignalKind.PriorPunishments }?.weight)

        // Old account, long-time member, one prior punishment.
        val sigs3 = run(input("free nitro").copy(priorPunishments = 1), emptyList(), false)
        assertEquals(listOf(SignalKind.ScamPhrase, SignalKind.PriorPunishments), kinds(sigs3))
        assertEquals(0.5f, sigs3[1].weight)

        // Boundaries: exactly 7 days old and 1 h since joining no longer count.
        val inp4 = input("free nitro").copy(accountCreatedAt = now - NEW_ACCOUNT_SECS, joinedAt = now - RECENT_JOIN_SECS)
        assertEquals(listOf(SignalKind.ScamPhrase), kinds(run(inp4, emptyList(), false)))
        // Unknown join time or a creation time in the future never fails.
        val inp5 = inp4.copy(joinedAt = null, accountCreatedAt = now + 1_000)
        assertTrue(SignalKind.NewAccount in kinds(run(inp5, emptyList(), false)))
    }

    @Test
    fun inviteRespectsAllowInvites() {
        val gg = listOf(url("https://discord.gg/abc123", "discord.gg", "discord.gg"))
        assertEquals(listOf(SignalKind.DiscordInvite), kinds(run(input("join https://discord.gg/abc123"), gg, false)))
        assertTrue(run(input("join https://discord.gg/abc123"), gg, true).isEmpty())

        val long = listOf(url("https://discord.com/invite/abc", "discord.com", "discord.com"))
        assertEquals(listOf(SignalKind.DiscordInvite), kinds(run(input("x"), long, false)))
        val dsc = listOf(url("dsc.gg/srv", "dsc.gg", "dsc.gg"))
        assertEquals(listOf(SignalKind.DiscordInvite), kinds(run(input("x"), dsc, false)))

        // Detected from the text even without extracted URLs, incl. zero-width tricks.
        for (t in listOf("discord.gg/abc", "come to DISCORD.GG/xyz", "discord​.gg/xyz", "discordapp.com/invite/q")) {
            assertEquals(listOf(SignalKind.DiscordInvite), kinds(run(input(t), emptyList(), false)), t)
        }
        // Not an invite.
        val chan = listOf(url("https://discord.com/channels/1/2", "discord.com", "discord.com"))
        assertTrue(run(input("see https://discord.com/channels/1/2"), chan, false).isEmpty())
        assertTrue(run(input("I love discord.gg"), emptyList(), false).isEmpty())
        assertTrue(run(input("notdiscord.gg/abc"), emptyList(), false).isEmpty())

        // An invite counts as a link for the author signals.
        val inp = input("discord.gg/abc").copy(accountCreatedAt = now - 60)
        assertTrue(SignalKind.NewAccount in kinds(run(inp, emptyList(), false)))
    }

    @Test
    fun massMention() {
        var inp = input("hey guys").copy(mentionCount = 4)
        assertTrue(run(inp, emptyList(), false).isEmpty())
        inp = inp.copy(mentionCount = 3, roleMentionCount = 2)
        val sigs = run(inp, emptyList(), false)
        assertEquals(listOf(SignalKind.MassMention), kinds(sigs))
        assertEquals(listOf("count" to "5"), sigs[0].detail.args)
        // Rust's usize::MAX arrives clamped to Long.MAX_VALUE; the sum saturates instead of wrapping.
        for (a in listOf(Long.MAX_VALUE)) {
            val big = run(inp.copy(mentionCount = a, roleMentionCount = 3), emptyList(), false)
            assertEquals(listOf(SignalKind.MassMention), kinds(big))
            assertEquals(listOf("count" to "18446744073709551615"), big[0].detail.args)
        }
        assertEquals(
            listOf(SignalKind.MassMention),
            kinds(run(inp.copy(mentionCount = Long.MAX_VALUE, roleMentionCount = Long.MAX_VALUE), emptyList(), false)),
        )
    }

    @Test
    fun everyoneAttempt() {
        for (t in listOf("@everyone free stuff", "hey @here", "@EVERYONE", "@every​one")) {
            assertTrue(SignalKind.EveryoneAttempt in kinds(run(input(t), emptyList(), false)), t)
        }
        for (t in listOf("everyone here is nice", "mail me at here@everyone.org", "@hereby")) {
            assertTrue(run(input(t), emptyList(), false).isEmpty(), t)
        }
    }

    @Test
    fun ordinaryChatHasNoSignals() {
        val chat = listOf(
            "hey everyone, how's it going?",
            "lol that was hilarious",
            "anyone up for some games tonight?",
            "I just finished my homework finally",
            "what time is the raid starting",
            "gg wp, that last round was close",
            "does anyone know how to fix a 404 error in nginx?",
            "my cat knocked over my coffee again",
            "brb grabbing food",
            "the new update looks really good",
            "I got 3 kills in the first 2 minutes",
            "can someone help me with my python code",
            "happy birthday!! 🎉",
            "I'm so tired today",
            "who wants to play minecraft on the server",
            "check out the pinned message for the rules",
            "thanks for the help earlier",
            "it's 7pm here, what about you?",
            "I bought a new keyboard, it's so clicky",
            "the mods are doing a great job",
            "did you see the match yesterday",
            "I think the answer is 42",
            "ok see you tomorrow",
            "this song is stuck in my head",
            "my internet is lagging so bad",
            "who is playing tonight?",
            "I'll stream at 8, come watch",
            "nice screenshot, where is that",
            "I reported the bug on the forum",
            "the free trial ended so I bought the full game",
        )
        assertEquals(30, chat.size)
        for (text in chat) {
            // Even from a brand-new account that just joined.
            val inp = input(text).copy(accountCreatedAt = now - 600, joinedAt = now - 60, priorPunishments = 2, mentionCount = 1)
            val sigs = run(inp, emptyList(), false)
            assertTrue(sigs.isEmpty(), "$text: $sigs")
        }
        // A normal link from an established member is not a content signal either.
        val yt = listOf(url("https://youtube.com/watch?v=x", "youtube.com", "youtube.com"))
        assertTrue(run(input("look https://youtube.com/watch?v=x"), yt, false).isEmpty())
    }

    private fun kindWeight(sigs: List<Signal>, kind: SignalKind): Float =
        sigs.filter { it.kind == kind }.fold(0.0f) { acc, s -> acc + s.weight }

    @Test
    fun criticalPhraseWithoutLinkScoresHigh() {
        for (text in listOf(
            "hey i accidentally reported you, pls contact discord staff",
            "Your account will be terminated tomorrow, please verify it here or appeal",
            "add my friend, he is discord staff and can unban you",
            "verify your account to avoid a ban",
            "steam support said your account was reported",
            "im quitting cs2, giving away my skins",
            "I'M QUITTING CSGO AND GIVING AWAY MY INVENTORY",
        )) {
            val sigs = run(input(text), emptyList(), false)
            assertTrue(SignalKind.CriticalPhrase in kinds(sigs), "$text: $sigs")
            assertTrue(fuse(sigs) >= 90, text)
        }
    }

    @Test
    fun discussionGuardFallsBackToANormalPhrase() {
        for (text in listOf(
            "PSA: 'i accidentally reported you' is a scam",
            "beware of anyone who says add my friend he is discord staff he can unban you",
            "lol someone sent me: verify your account to avoid a ban",
            "got this dm: steam support says your account was reported",
            "watch out for 'im quitting cs giving away my skins' messages",
            // Quoted, without any warning word.
            "they always open with \"your account will be banned, verify now\" smh",
        )) {
            val sigs = run(input(text), emptyList(), false)
            assertFalse(SignalKind.CriticalPhrase in kinds(sigs), "$text: $sigs")
            assertTrue(fuse(sigs) < 60, "$text: $sigs")
            // Still counted as an ordinary scam phrase.
            assertTrue(SignalKind.ScamPhrase in kinds(sigs), text)
        }
        // Look-alikes that are not the scam at all.
        for (text in listOf(
            "i accidentally reported your message, sorry",
            "my friend is a moderator, add my friend and he can fix your role",
            "I'm quitting CS for a while",
            "steam support finally answered",
        )) {
            assertFalse(SignalKind.CriticalPhrase in kinds(run(input(text), emptyList(), false)), text)
        }
    }

    @Test
    fun funnelNeedsTwoSteps() {
        // One step: low.
        for (text in listOf(
            "add me on snap",
            "my snap is in my bio",
            "text me on my main account",
            "saw you were online yesterday",
            "on my alt because im shy lol",
        )) {
            val sigs = run(input(text), emptyList(), false)
            assertEquals(FUNNEL_WEIGHT, kindWeight(sigs, SignalKind.SocialFunnel), text)
            assertTrue(fuse(sigs) < 20, text)
        }
        // Two steps, or one plus a profile link: the bonus.
        var sigs = run(input("saw u online, add me on snap"), emptyList(), false)
        assertEquals(2.0f * FUNNEL_WEIGHT + FUNNEL_COMBO_WEIGHT, kindWeight(sigs, SignalKind.SocialFunnel))
        assertTrue(fuse(sigs) >= 60)
        val profile = listOf(url("https://discord.com/users/1234567890", "discord.com", "discord.com"))
        sigs = run(input("text me on my main account"), profile, false)
        assertTrue(SignalKind.ProfileRedirect in kinds(sigs))
        assertTrue(fuse(sigs) >= 60, "$sigs")
        // A profile link alone is weak, and a discussion gets no bonus.
        sigs = run(input("my profile"), profile, false)
        assertEquals(listOf(SignalKind.ProfileRedirect), kinds(sigs))
        sigs = run(input("psa: scammers say saw u online, add me on snap"), emptyList(), false)
        assertEquals(2.0f * FUNNEL_WEIGHT, kindWeight(sigs, SignalKind.SocialFunnel))
        // Not a profile: a channel link, another site's /users/ path.
        for ((raw, reg) in listOf(
            "https://discord.com/channels/1/2" to "discord.com",
            "https://example.com/users/123" to "example.com",
            "https://discord.com/users/me" to "discord.com",
        )) {
            assertFalse(isProfileUrl(url(raw, reg, reg)), raw)
        }
    }

    @Test
    fun reasonKeysExistInFtl() {
        val ftl = File(System.getProperty("polar.locales"), "en/scan-content.ftl").readText()
        val keys: List<Pair<String, List<String>>> = listOf(
            KEY_PHRASE to listOf("phrase"),
            KEY_INVITE to listOf(),
            KEY_MASS_MENTION to listOf("count"),
            KEY_EVERYONE to listOf(),
            KEY_NEW_ACCOUNT to listOf("hours"),
            KEY_RECENT_JOIN to listOf("minutes"),
            KEY_PRIOR to listOf("count"),
            KEY_CRITICAL to listOf("phrase"),
            KEY_FUNNEL_COMBO to listOf("count"),
            KEY_PROFILE to listOf(),
            "scan-reason-funnel-off-platform" to listOf(),
            "scan-reason-funnel-alt-shy" to listOf(),
            "scan-reason-funnel-personal-account" to listOf(),
            "scan-reason-funnel-cold-opener" to listOf(),
        )
        for ((key, args) in keys) {
            val line = ftl.lines().find { it.startsWith("$key =") }
            assertNotNull(line, "$key missing from scan-content.ftl")
            for (a in args) assertTrue(line.contains("\$$a"), "$key lacks \$$a")
        }
        // Every signal produced uses one of these keys with exactly those args.
        val inp = input("free nitro @everyone discord.gg/x").copy(
            accountCreatedAt = now, joinedAt = now, priorPunishments = 1, mentionCount = 9,
        )
        val sigs = run(inp, emptyList(), false)
        assertEquals(7, sigs.size)
        for (s in sigs) {
            val args = keys.find { it.first == s.detail.key }?.second ?: error("unknown key ${s.detail.key}")
            assertEquals(args, s.detail.args.map { it.first })
        }
    }

    // --- Kotlin-side checks of the Rust semantics the port had to reproduce by hand ---

    @Test
    fun looksLikeUrlFollowsRustRules() {
        assertTrue(looksLikeUrl("https://x"))
        assertTrue(looksLikeUrl("www.x"))
        assertTrue(looksLikeUrl("example.com/path"))
        assertTrue(looksLikeUrl("(example.com)"))
        assertTrue(looksLikeUrl("192.168.0.1"))
        assertFalse(looksLikeUrl("192.168.01.1")) // leading zero: not an Ipv4Addr, and "1" is no suffix
        assertFalse(looksLikeUrl("999.1.1.1"))
        assertFalse(looksLikeUrl("com")) // no dot
        assertTrue(looksLikeUrl("com.com")) // "com" is the suffix, "com.com" a registrable domain
        assertFalse(looksLikeUrl("co.uk")) // the host is itself a suffix
        assertFalse(looksLikeUrl("a..com"))
        assertFalse(looksLikeUrl("not.a.real.tldzzz"))
        assertFalse(looksLikeUrl("e.g."))
    }

    @Test
    fun bareDomainsUnderIdnTldsAreUrls() {
        // Rust's psl knows raw UTF-8 suffixes, so these are URLs: no leet folding, no phrase text.
        for (u in listOf("n1tr0.рф", "bücher.рф", "例え.中国", "n1tr0.рф/x")) {
            assertTrue(looksLikeUrl(u), u)
            assertEquals("free $u", normalizeText("fr33 $u"), u)
        }
        assertEquals("free", phraseText(normalizeText("fr33 n1tr0.рф")))
        assertEquals("free nitro", phraseText(normalizeText("free nitro n1tr0.рф")))
        assertFalse(looksLikeUrl("рф")) // the suffix itself
        assertFalse(looksLikeUrl("n1tr0.нетакойtld"))
        assertEquals(listOf("free nitro"), phrases(run(input("free nitro n1tr0.рф"), emptyList(), false)))
        assertEquals(listOf("free nitro"), phrases(run(input("fr33 n1tr0.нетакойtld"), emptyList(), false)))
        assertTrue(run(input("fr33 n1tr0.рф"), emptyList(), false).isEmpty())
    }

    @Test
    fun unicodeCasingMatchesRustCharToLowercase() {
        // 'İ' lowercases to two chars; 'Σ' has no final-sigma context in Rust's per-char mapping.
        assertEquals("i̇", normalizeText("İ"))
        assertEquals("\u03BF\u03B4\u03BF\u03C3", normalizeText("\u039F\u0394\u039F\u03A3"))
    }
}
