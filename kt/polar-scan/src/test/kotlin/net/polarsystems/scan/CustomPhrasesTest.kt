package net.polarsystems.scan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** D6 / Review Focus 3: a server's own phrases cannot break the scanner, never suppress a built-in signal and leave parity alone. */
class CustomPhrasesTest {
    private val now = 1_800_000_000L
    private val old = now - 400 * 86_400

    private fun input(content: String, createdAt: Long = old, joinedAt: Long? = old) = MessageInput(
        guildId = 1, channelId = 2, messageId = 3, authorId = 4, content = content, attachmentNames = emptyList(),
        accountCreatedAt = createdAt, joinedAt = joinedAt, mentionCount = 0, roleMentionCount = 0, isEdit = false, priorPunishments = 0,
    )

    private fun phrase(text: String, weight: Int = 3) = CustomPhrase(normalizePhrase(text), weight)

    private fun lists(vararg p: CustomPhrase) = GuildLists(emptySet(), emptySet(), false, p.toList())

    private fun signals(content: String, vararg p: CustomPhrase, createdAt: Long = old, joinedAt: Long? = old) =
        contentSignals(input(content, createdAt, joinedAt), emptyList(), lists(*p), now)

    private fun custom(sigs: List<Signal>) = sigs.filter { it.kind == SignalKind.CustomPhrase }

    // ---- normalisation ----

    @Test
    fun normalizePhraseIsTheBuiltInPhraseForm() {
        // The same pipeline the phrase bank is matched against.
        for (t in listOf("Free NITRO!!", "fr33   n1tr0", "ｆｒｅｅ ｎｉｔｒｏ", "𝐟𝐫𝐞𝐞 𝐧𝐢𝐭𝐫𝐨", "f​r​e​e nitro", "free-nitro", "FREE_NITRO.")) {
            assertEquals("free nitro", normalizePhrase(t), t)
            assertEquals(phraseText(normalizeText(t)), normalizePhrase(t), t)
        }
        assertEquals("youve been gifted", normalizePhrase("You've been gifted"))
        assertEquals("youve been gifted", normalizePhrase("You’ve been gifted"))
        // Built-in phrases are fixed points: they are already in this form.
        for ((p, _) in PHRASES) assertEquals(p, normalizePhrase(p), p)
    }

    @Test
    fun nothingMatchableNormalisesToEmpty() {
        for (t in listOf("", "   ", "!!!???", "...", "🎉🎉🎉", "😂", "—–-_=+~*", "[[[[(]]]](((](", "https://example.com/free-nitro", "```", "<>")) {
            assertEquals("", normalizePhrase(t), t)
        }
    }

    @Test
    fun regexLookingInputIsJustPunctuation() {
        assertEquals("free nitro", normalizePhrase("free.*nitro"))
        assertEquals("free nitro s", normalizePhrase("^(free|nitro)\\s+\$"))
        assertEquals("a", normalizePhrase("(a+)+\$"))
        // Used as a stored phrase it matches literally, never as a pattern.
        val p = CustomPhrase(normalizePhrase("(a+)+\$ free"), 3)
        assertEquals("a free", p.normalized)
        assertTrue(custom(signals("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa!", p)).isEmpty())
        assertEquals(1, custom(signals("get a free thing", p)).size)
        assertTrue(custom(signals("a b free", CustomPhrase(".* free", 3))).isEmpty())
    }

    @Test
    fun homoglyphAndSpacingDuplicatesNormaliseToOneForm() {
        val forms = listOf("Free Coins", "free   coins", "FREE-COINS!", "ｆｒｅｅ ｃｏｉｎｓ", "𝗳𝗿𝗲𝗲 𝗰𝗼𝗶𝗻𝘀", "fr33 c0ins", "f​ree coins").map(::normalizePhrase).toSet()
        assertEquals(setOf("free coins"), forms)
    }

    @Test
    fun hugeInputStaysLinearAndBounded() {
        val huge = "free nitro ".repeat(200_000) // 2.2 MB
        val start = System.nanoTime()
        val n = normalizePhrase(huge)
        assertTrue(n.startsWith("free nitro free nitro"))
        val many = (0 until 60).map { CustomPhrase("free nitro $it", 5) }
        val sigs = contentSignals(input(huge), emptyList(), GuildLists(emptySet(), emptySet(), false, many), now)
        assertTrue(custom(sigs).isEmpty()) // "free nitro 7" is not in the text
        assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000, "huge input must not blow up")
    }

    // ---- weights ----

    @Test
    fun weightScaleIsMonotonicAndCappedAtTheCriticalWeight() {
        val scale = (1..5).map(::customPhraseWeight)
        assertEquals(scale.sorted(), scale)
        assertEquals(scale.distinct(), scale)
        assertEquals(CRITICAL_WEIGHT, scale.last())
        assertTrue(scale.all { it > 0.0f && it <= CRITICAL_WEIGHT })
        // Out-of-range weights (a bad row) clamp instead of exceeding the cap.
        assertEquals(customPhraseWeight(1), customPhraseWeight(0))
        assertEquals(customPhraseWeight(1), customPhraseWeight(Int.MIN_VALUE))
        assertEquals(CRITICAL_WEIGHT, customPhraseWeight(6))
        assertEquals(CRITICAL_WEIGHT, customPhraseWeight(Int.MAX_VALUE))
        // The strongest built-in phrase weight is the critical weight as well.
        assertTrue(PHRASES.all { it.second <= CRITICAL_WEIGHT })
    }

    @Test
    fun aCustomPhraseNeverSetsAFloorOrReachesTheDeleteThreshold() {
        val sigs = signals("this is a totally normal message about frobnicate zebra", phrase("frobnicate zebra", 5))
        assertEquals(1, custom(sigs).size)
        assertEquals(CRITICAL_WEIGHT, custom(sigs)[0].weight)
        val score = fuse(sigs)
        assertTrue(score in 20..35, "weight 5 alone is $score")
        assertTrue(score < CRITICAL_FLOOR)
        for (w in 1..5) assertTrue(fuse(signals("frobnicate zebra", phrase("frobnicate zebra", w))) < CRITICAL_FLOOR)
    }

    @Test
    fun heavierWeightsScoreHigher() {
        val scores = (1..5).map { fuse(signals("frobnicate zebra", phrase("frobnicate zebra", it))) }
        assertEquals(scores.sorted(), scores)
        assertTrue(scores.first() < scores.last())
    }

    // ---- matching rules ----

    @Test
    fun wholeWordsOnlyWithTheBuiltInPluralRule() {
        val p = phrase("free coins")
        assertEquals(1, custom(signals("get FREE coins now!", p)).size)
        assertEquals(1, custom(signals("free coins", p)).size)
        assertEquals(1, custom(signals("(free, coins)", p)).size)
        assertTrue(custom(signals("carefree coins", p)).isEmpty())
        assertTrue(custom(signals("free coinsx", p)).isEmpty())
        assertTrue(custom(signals("free coin", p)).isEmpty())
        // A trailing plural s still ends the word (as for the phrase bank).
        assertEquals(1, custom(signals("free coin", phrase("free coin"))).size)
        assertEquals(1, custom(signals("free coins", phrase("free coin"))).size)
        // Evasion tricks the normaliser already handles.
        assertEquals(1, custom(signals("fr33 c0ins", p)).size)
        assertEquals(1, custom(signals("ｆｒｅｅ  ｃｏｉｎｓ", p)).size)
        assertEquals(1, custom(signals("f​ree c​oins", p)).size)
    }

    @Test
    fun aPhraseCountsOnceHoweverOftenItOccursAndMatchesAfterAFalseStart() {
        val p = phrase("free coins")
        assertEquals(1, custom(signals("free coins free coins free coins", p)).size)
        assertEquals(1, custom(signals("carefree coins but also free coins", p)).size)
    }

    @Test
    fun overlappingCustomAndBuiltInPhrasesAllCount() {
        val text = "free nitro giveaway today"
        val without = signals(text)
        assertEquals(listOf("free nitro", "nitro giveaway"), without.filter { it.kind == SignalKind.ScamPhrase }.map { it.detail.args[0].second }.sorted())
        val with = signals(text, phrase("nitro giveaway today", 3), phrase("giveaway today", 1))
        // Both built-in hits are still there, unchanged and in the same order.
        assertEquals(without.filter { it.kind == SignalKind.ScamPhrase }, with.filter { it.kind == SignalKind.ScamPhrase })
        assertEquals(listOf("nitro giveaway today", "giveaway today"), custom(with).map { it.detail.args[0].second })
        assertEquals(listOf(customPhraseWeight(3), customPhraseWeight(1)), custom(with).map { it.weight })
    }

    @Test
    fun customPhrasesOverlapEachOther() {
        val sigs = signals("free coins now", phrase("free coins"), phrase("coins now"), phrase("free coins now"))
        assertEquals(3, custom(sigs).size)
    }

    @Test
    fun aCustomPhraseEqualToABuiltInOneAddsOnTopOfIt() {
        val sigs = signals("free nitro", phrase("free nitro", 2))
        assertEquals(1, sigs.count { it.kind == SignalKind.ScamPhrase })
        assertEquals(1, custom(sigs).size)
    }

    @Test
    fun topNPicksTheStrongestByWeightThenListOrder() {
        val ps = listOf(phrase("alpha one", 1), phrase("beta two", 5), phrase("gamma three", 3), phrase("delta four", 5), phrase("epsilon five", 2))
        val sigs = signals("alpha one beta two gamma three delta four epsilon five", *ps.toTypedArray())
        assertEquals(MAX_PHRASE_HITS, custom(sigs).size)
        assertEquals(listOf("beta two", "delta four", "gamma three"), custom(sigs).map { it.detail.args[0].second })
    }

    @Test
    fun customHitsNeverCrowdOutBuiltInOnes() {
        // Four built-in hits (only the top three count) plus custom hits of the highest weight.
        val text = "free nitro nitro giveaway steam gift card free robux promo code"
        val without = signals(text).filter { it.kind == SignalKind.ScamPhrase }
        assertEquals(MAX_PHRASE_HITS, without.size)
        val with = signals(text, phrase("promo code", 5), phrase("steam gift", 5), phrase("nitro giveaway", 5))
        assertEquals(without, with.filter { it.kind == SignalKind.ScamPhrase })
        assertEquals(3, custom(with).size)
    }

    @Test
    fun blankDuplicateAndExcessEntriesAreHarmless() {
        assertTrue(custom(signals("anything at all", CustomPhrase("", 5))).isEmpty())
        assertTrue(custom(signals(" ", CustomPhrase("a", 5))).isEmpty())
        assertEquals(1, custom(signals("free coins", phrase("free coins", 2), phrase("Free-Coins", 5))).size)
        // Only the first 50 entries are looked at.
        fun word(i: Int) = "zzz" + ('a' + i / 26) + ('a' + i % 26)
        val many = (0 until 60).map { CustomPhrase(word(it), 3) }
        val sigs = contentSignals(input("${word(55)} ${word(3)}"), emptyList(), GuildLists(emptySet(), emptySet(), false, many), now)
        assertEquals(listOf(word(3)), custom(sigs).map { it.detail.args[0].second })
    }

    // ---- they only add ----

    private val corpus = listOf(
        "hey i accidentally reported you, pls contact discord staff",
        "PSA: 'i accidentally reported you' is a scam",
        "got this dm: steam support says your account was reported",
        "free nitro https://dlscord-gift.com/claim",
        "alt account text me on my main, add my snap",
        "anyone up for ranked tonight?",
        "@everyone join discord.gg/abc free robux",
        "they always open with \"your account will be banned, verify now\" smh",
        "frobnicate zebra",
        "🎉🎉🎉",
    )

    @Test
    fun customPhrasesOnlyAddSignals() {
        val extra = listOf(phrase("frobnicate zebra", 5), phrase("ranked tonight", 1), phrase("main", 3), phrase("verify now", 4), phrase("account will be banned", 5))
        for (text in corpus) {
            val base = signals(text)
            val more = signals(text, *extra.toTypedArray())
            val remaining = more.toMutableList()
            for (s in base) assertTrue(remaining.remove(s), "$text: lost $s")
            // Everything that was added is a custom phrase or an author signal the phrase unlocked.
            for (s in remaining) {
                assertTrue(
                    s.kind in setOf(SignalKind.CustomPhrase, SignalKind.NewAccount, SignalKind.RecentlyJoined, SignalKind.PriorPunishments),
                    "$text: unexpected ${s.kind}",
                )
            }
            assertTrue(fuse(more) >= fuse(base), text)
        }
    }

    @Test
    fun theCriticalDiscussionFallbackSurvivesACustomHit() {
        // A critical phrase inside a discussion falls back to an ordinary scam phrase; a custom hit must not replace that.
        val text = "got this dm: steam support says your account was reported"
        val base = signals(text)
        assertTrue(base.any { it.kind == SignalKind.ScamPhrase }, "fallback present without custom phrases")
        val with = signals(text, phrase("got this dm", 5))
        assertEquals(1, custom(with).size)
        assertEquals(base.filter { it.kind == SignalKind.ScamPhrase }, with.filter { it.kind == SignalKind.ScamPhrase })
        assertFalse(with.any { it.kind == SignalKind.CriticalPhrase })
    }

    @Test
    fun criticalPhraseStillSetsItsFloor() {
        val sigs = signals("hey i accidentally reported you, pls contact discord staff", phrase("pls contact", 1))
        assertTrue(sigs.any { it.kind == SignalKind.CriticalPhrase })
        assertTrue(fuse(sigs) >= CRITICAL_FLOOR)
    }

    @Test
    fun aCustomPhraseAloneDoesNotUnlockTheAuthorSignals() {
        val fresh = now - 3_600
        val sigs = signals("frobnicate zebra", phrase("frobnicate zebra", 5), createdAt = fresh, joinedAt = now - 60)
        assertEquals(listOf(SignalKind.CustomPhrase), sigs.map { it.kind })
        assertTrue(fuse(sigs) < 30, "new member with one custom hit: ${fuse(sigs)}")
        // Next to a built-in phrase they still count, as before.
        assertTrue(signals("free nitro", phrase("frobnicate zebra"), createdAt = fresh, joinedAt = now - 60).any { it.kind == SignalKind.NewAccount })
    }

    @Test
    fun theCustomTotalIsCappedAndCommonWordsStayHarmless() {
        val common = listOf("you", "the", "and", "are", "this").map { CustomPhrase(it, 5) }
        val text = "you and the others are fine with this"
        val sigs = contentSignals(input(text, createdAt = now - 3_600, joinedAt = now - 60), emptyList(), GuildLists(emptySet(), emptySet(), false, common), now)
        assertEquals(MAX_PHRASE_HITS, custom(sigs).size)
        assertTrue(custom(sigs).sumOf { it.weight.toDouble() } <= CRITICAL_WEIGHT + 1e-5)
        assertTrue(fuse(sigs) < 50, "common words: ${fuse(sigs)}")
        // Below the cap nothing is scaled.
        assertEquals(listOf(customPhraseWeight(2)), custom(signals("frobnicate zebra", phrase("frobnicate zebra", 2))).map { it.weight })
    }

    @Test
    fun builtInPhrasesAreRecognisedOnTheirNormalisedForm() {
        for (t in listOf("free nitro", "FREE NITRO!!", "ｆｒｅｅ ｎｉｔｒｏ", "fr33 n1tr0")) assertTrue(isBuiltInPhrase(normalizePhrase(t)), t)
        assertFalse(isBuiltInPhrase(normalizePhrase("free coins")))
        assertFalse(isBuiltInPhrase(""))
        // Critical phrases and funnel patterns are not compared.
        assertFalse(isBuiltInPhrase(normalizePhrase("i accidentally reported you")))
    }

    // ---- parity ----

    @Test
    fun withoutCustomPhrasesTheVerdictIsUnchanged() {
        val scanner = Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.fromText("listed-phish.xyz\n")))
        val explicit = GuildLists(emptySet(), emptySet(), false, emptyList())
        assertEquals(NO_LISTS, explicit)
        for (text in corpus + listOf("https://listed-phish.xyz/a free nitro")) {
            val a = Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.fromText("listed-phish.xyz\n"))).scan(msg(text), NO_LISTS, now)
            val b = scanner.evaluate(msg(text), explicit, now)
            assertEquals(a, b, text)
            assertTrue(a.signals.none { it.kind == SignalKind.CustomPhrase })
        }
    }

    @Test
    fun theScannerEmitsTheNewKindWithItsKeys() {
        val scanner = Scanner(ScannerConfig(), SharedThreatIndex(ThreatIndex.empty()))
        val v = scanner.evaluate(msg("buy frobnicate zebra today"), lists(phrase("frobnicate zebra", 3)), now)
        val s = v.signals.single { it.kind == SignalKind.CustomPhrase }
        assertEquals("scan-reason-custom-phrase", s.detail.key)
        assertEquals(listOf("phrase" to "frobnicate zebra"), s.detail.args)
        assertEquals("scan-explain-custom-phrase", explanation(s).key)
        assertEquals("custom-phrase", SignalKind.CustomPhrase.kindId)
        assertEquals(SignalKind.CustomPhrase, SignalKind.fromKindId("custom-phrase"))
        assertTrue(explanation(s).key in topExplanations(v.signals, 3).map { it.key })
    }
}
