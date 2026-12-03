package net.polarsystems.polarbot.commands.`fun`

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.commands.Commands
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val tr = Translator()

private fun golden(): JsonObject {
    val file = Path.of(System.getProperty("polar.testdata"), "fun.json")
    return Json.parseToJsonElement(Files.readString(file)).jsonObject
}

private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

class FunTest {
    @Test
    fun stableNumbersMatchRust() {
        val stable = golden()["stable"]!!.jsonArray
        assertEquals(1000, stable.size)
        for (e in stable) {
            val o = e.jsonObject
            val parts = o["parts_hex"]!!.jsonArray.map { unhex(it.jsonPrimitive.content) }.toTypedArray()
            assertEquals(o["result"]!!.jsonPrimitive.long, stableBelow(o["n"]!!.jsonPrimitive.long, *parts), "$o")
        }
    }

    @Test
    fun textToysMatchRust() {
        val toys = golden()["toys"]!!.jsonArray
        assertEquals(80, toys.size)
        for (e in toys) {
            val o = e.jsonObject
            val input = o["input"]!!.jsonPrimitive.content
            val got = when (val f = o["fn"]!!.jsonPrimitive.content) {
                "mock" -> mock(input)
                "clap" -> clap(input)
                "yell" -> yell(input)
                "uwu" -> uwu(input)
                else -> error(f)
            }
            assertEquals(o["output"]!!.jsonPrimitive.content, got, "$o")
        }
    }

    @Test
    fun diceMatchRust() {
        val dice = golden()["dice"]!!.jsonArray
        assertEquals(20, dice.size)
        for (e in dice) {
            val o = e.jsonObject
            val want = o["result"].let { r -> if (r is JsonNull) null else (r as JsonArray).let { it[0].jsonPrimitive.long to it[1].jsonPrimitive.long } }
            assertEquals(want, parseDice(o["spec"]!!.jsonPrimitive.content), "$o")
        }
    }

    @Test
    fun diceParse() {
        assertEquals(2L to 20L, parseDice("2d20"))
        assertEquals(1L to 6L, parseDice("d6"))
        assertEquals(3L to 8L, parseDice(" 3D8 "))
        assertEquals(1L to 100L, parseDice("100"))
        for (bad in listOf("0d6", "101d6", "1d1", "1d1001", "abc", "2d", "-1d6", "", "99999999999999999999d6")) {
            assertNull(parseDice(bad), bad)
        }
    }

    @Test
    fun textToys() {
        assertEquals("HeLlO wOrLd", mock("hello world"))
        assertEquals("👏 make 👏 it 👏 stop 👏", clap("make it  stop"))
        assertEquals("WHY ARE YOU LIKE THIS!!!", yell("why are you like this?"))
        assertTrue(uwu("hello there, no").startsWith("hewwo thewe, nyo"))
        assertEquals("░░░░░░░░░░", bar(0))
        assertEquals("█████░░░░░", bar(57))
        assertEquals("██████████", bar(100))
    }

    @Test
    fun stableNumbersAreStableAndSpread() {
        val one = byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(stableBelow(101, "sus".toByteArray(), one), stableBelow(101, "sus".toByteArray(), one))
        val distinct = (0L until 200L).map { i ->
            stableBelow(101, "sus".toByteArray(), java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(i).array())
        }.toSet()
        assertTrue(distinct.size > 50)
        repeat(100) { assertTrue(randBelow(6) in 0 until 6) }
    }

    @Test
    fun namesMatchTheCommands() {
        assertEquals(NAMES, FunCommands.data.map { it.name })
    }

    @Test
    fun everyVariantTextExists() {
        for ((prefix, n) in VARIANTS) {
            for (i in 1..n) assertTrue(tr.has("$prefix-$i"), "$prefix-$i")
            assertTrue(!tr.has("$prefix-${n + 1}"), "$prefix: more than $n")
        }
        for (key in listOf(
            "eightball-reply", "coinflip-heads", "coinflip-tails", "roll-reply", "roll-bad", "choose-reply", "choose-one",
            "choose-none", "rate-reply", "ship-reply", "sus-reply", "iq-reply", "slap-self", "slap-bot", "bonk-self",
            "bonk-bot", "hug-self", "hug-bot", "fight-self", "fight-start", "fight-win",
        )) {
            assertTrue(tr.has(key), key)
        }
    }

    @Test
    fun fightingYourselfIsRefused() {
        val self = funReply(tr, Locale.EN, "fight", 5, 99, FunArgs(users = mapOf("user" to 5L)))
        assertEquals(tr.t(Locale.EN, "fight-self", mapOf("me" to "<@5>")), self)
    }

    private fun winnerLine(winner: String) = tr.t(Locale.EN, "fight-win", mapOf("winner" to winner))

    /** dmg(round) = 10 + the nth answer of rand(45); every other question is answered by [other]. */
    private fun rigged(dmg: List<Long>, other: (Long) -> Long): Rand {
        var i = 0
        return { n -> if (n == 45L) dmg[i++] else other(n) }
    }

    @Test
    fun fightWinnerIsTheOneWithMoreHpLeft() {
        // Attackers a, b, a with equal damage: b has taken two hits.
        val text = fight(tr, Locale.EN, 1, 2, 99, rigged(listOf(0, 0, 0)) { 0 })
        assertEquals(5, text.lines().size)
        assertEquals(winnerLine("<@1>"), text.lines().last())
        // Attackers b, a, b: a has taken two hits.
        assertEquals(winnerLine("<@2>"), fight(tr, Locale.EN, 1, 2, 99, rigged(listOf(0, 0, 0)) { if (it == 2L) 1 else 0 }).lines().last())
    }

    @Test
    fun fightTiesGoToTheBotOrToTheCoin() {
        val tie = listOf(0L, 10L, 0L) // a hits for 10 and 10, b for 20: 80 each
        assertEquals(winnerLine("<@99>"), fight(tr, Locale.EN, 1, 99, 99, rigged(tie) { 0 }).lines().last(), "the bot wins ties")
        assertEquals(winnerLine("<@1>"), fight(tr, Locale.EN, 1, 2, 99, rigged(tie) { 0 }).lines().last(), "coin 0 is the caller")
        // The fourth question with n = 2 is the coin (the first three pick the attackers).
        var twos = 0
        val coinOne = rigged(tie) { n -> if (n == 2L && ++twos == 4) 1 else 0 }
        assertEquals(winnerLine("<@2>"), fight(tr, Locale.EN, 1, 2, 99, coinOne).lines().last(), "coin 1 is the foe")
    }

    @Test
    fun slapBonkHugHandleSelfAndTheBot() {
        for (name in listOf("slap", "bonk", "hug")) {
            val me = mapOf("me" to "<@1>")
            assertEquals(tr.t(Locale.EN, "$name-self", me), funReply(tr, Locale.EN, name, 1, 99, FunArgs(users = mapOf("user" to 1L))))
            assertEquals(tr.t(Locale.EN, "$name-bot", me), funReply(tr, Locale.EN, name, 1, 99, FunArgs(users = mapOf("user" to 99L))))
            val other = funReply(tr, Locale.EN, name, 1, 99, FunArgs(users = mapOf("user" to 7L)), rand = { 0 })
            assertEquals(tr.t(Locale.EN, "$name-1", mapOf("me" to "<@1>", "target" to "<@7>")), other)
        }
    }

    @Test
    fun rollListsAtMostTwentyRolls() {
        val many = rollReply(tr, Locale.EN, 25, 6, rand = { 2 }) // every roll is 3
        assertEquals(tr.t(Locale.EN, "roll-reply", mapOf("dice" to "25d6", "rolls" to List(20) { "3" }.joinToString(", ") + " …", "total" to "75")), many)
        val few = rollReply(tr, Locale.EN, 3, 6, rand = { 0 })
        assertEquals(tr.t(Locale.EN, "roll-reply", mapOf("dice" to "3d6", "rolls" to "1, 1, 1", "total" to "3")), few)
        val exactly = rollReply(tr, Locale.EN, 20, 6, rand = { 0 })
        assertTrue("…" !in exactly)
    }

    @Test
    fun registryHoldsEveryFunCommand() {
        for (n in NAMES) assertTrue(Commands.open.any { it.handles(n) }, n)
    }
}
