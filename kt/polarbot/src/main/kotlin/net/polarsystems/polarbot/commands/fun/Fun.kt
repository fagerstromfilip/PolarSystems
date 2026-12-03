package net.polarsystems.polarbot.commands.`fun`

import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.interactions.IntegrationType
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.CommandData
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData
import net.dv8tion.jda.api.interactions.commands.build.Commands as Jda
import net.polarsystems.i18n.Locale
import net.polarsystems.i18n.Translator
import net.polarsystems.polarbot.App
import net.polarsystems.polarbot.commands.CommandDefs
import net.polarsystems.polarbot.commands.OpenCommand
import java.security.SecureRandom

// Silly commands. Like /gif they run everywhere (servers, DMs, user install), need no guild settings or level, and
// answer publicly. Texts live in fun.ftl; nothing is stored (/ping's mood is a per-user counter in memory, see Ping.kt).

/** Every command of this module, in registration order. */
val NAMES: List<String> = listOf(
    "ping", "8ball", "coinflip", "roll", "choose", "rate", "ship", "mock", "clap", "uwu", "yell",
    "reverse", "sus", "iq", "slap", "bonk", "hug", "fight", "advice", "nothing", "explode",
)

/** How many numbered variants (`<prefix>-1` ..) each random text has. */
val VARIANTS: List<Pair<String, Int>> = listOf(
    "eightball" to 20, "coinflip-edge" to 1, "slap" to 6, "bonk" to 5, "hug" to 5, "fight-move" to 10,
    "advice" to 20, "nothing" to 5, "explode" to 5, "sus-verdict" to 4, "iq-verdict" to 4, "ship-verdict" to 5,
    "rate-verdict" to 5, "ping-calm" to 4, "ping-meh" to 4, "ping-annoyed" to 5, "ping-angry" to 5, "ping-sad" to 5,
    "ping-done" to 5,
)

private val random = SecureRandom()

/** A uniformly random number below [n] (`n > 0`). */
fun randBelow(n: Long): Long = java.lang.Long.remainderUnsigned(random.nextLong(), n)

private const val FNV_OFFSET = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
private const val FNV_PRIME = 0x100000001b3L

/**
 * A stable "random" number below [n] for [parts] (the same input always gives the same answer, which is funnier for
 * ratings): FNV-1a over the parts, each followed by 0xff, then the splitmix64 finalizer. Identical to the Rust bot.
 */
fun stableBelow(n: Long, vararg parts: ByteArray): Long {
    var h = FNV_OFFSET
    for (p in parts) {
        for (b in p) {
            h = (h xor (b.toLong() and 0xff)) * FNV_PRIME
        }
        h = (h xor 0xff) * FNV_PRIME
    }
    h = h xor (h ushr 30)
    h *= -0x40a7b892e31b1a47L // 0xbf58476d1ce4e5b9
    h = h xor (h ushr 27)
    h *= -0x6b2fb644ecceee15L // 0x94d049bb133111eb
    h = h xor (h ushr 31)
    return java.lang.Long.remainderUnsigned(h, n)
}

private fun le(id: Long): ByteArray = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(id).array()

private fun mention(id: Long) = "<@$id>"

private fun variants(prefix: String): Int = VARIANTS.firstOrNull { it.first == prefix }?.second ?: 1

/** A source of random numbers below `n`; tests inject a fixed one. */
typealias Rand = (Long) -> Long

private fun Translator.pick(loc: Locale, prefix: String, args: Map<String, String> = emptyMap(), rand: Rand = ::randBelow): String =
    t(loc, "$prefix-${rand(variants(prefix).toLong()) + 1}", args)

/** One of the verdicts of [prefix] for [value] out of [max] (low to high). */
private fun Translator.verdict(loc: Locale, prefix: String, value: Long, max: Long): String {
    val n = variants(prefix).toLong()
    val i = minOf(value * n / (max + 1), n - 1) + 1
    return t(loc, "$prefix-$i")
}

/** A 10-segment bar for [pct] percent. */
fun bar(pct: Long): String {
    val full = (minOf(pct, 100) / 10).toInt()
    return "█".repeat(full) + "░".repeat(10 - full)
}

private fun isWhite(cp: Int): Boolean = cp in 0x09..0x0d || cp == 0x20 || cp == 0x85 || cp == 0xa0 || cp == 0x1680 ||
    cp in 0x2000..0x200a || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f || cp == 0x3000

/** Rust's `str::trim` / `split_whitespace` (Unicode White_Space). */
private fun String.trimWhite(): String {
    var start = 0
    var end = length
    while (start < end && isWhite(codePointAt(start))) start += Character.charCount(codePointAt(start))
    while (end > start && isWhite(codePointBefore(end))) end -= Character.charCount(codePointBefore(end))
    return substring(start, end)
}

private fun String.splitWhite(): List<String> = split(Regex("[\\u0009-\\u000d\\u0020\\u0085\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000]+"))
    .filter { it.isNotEmpty() }

/** Rust's `u64::from_str`: an optional `+`, then ASCII digits only. */
private fun parseU64(s: String): Long? {
    val digits = s.removePrefix("+")
    if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
    return digits.toULongOrNull()?.takeIf { it <= Long.MAX_VALUE.toULong() }?.toLong()
}

/** `NdM`, `dM` or `N`: 1..=100 dice with 2..=1000 sides. */
fun parseDice(spec: String): Pair<Long, Long>? {
    val s = spec.trimWhite().map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")
    val at = s.indexOf('d')
    val (count, sides) = if (at < 0) {
        1L to (parseU64(s) ?: return null)
    } else {
        val c = s.substring(0, at)
        val sd = parseU64(s.substring(at + 1)) ?: return null
        (if (c.isEmpty()) 1L else parseU64(c) ?: return null) to sd
    }
    return if (count in 1..100 && sides in 2..1000) count to sides else null
}

/** sPoNgEbOb case. */
fun mock(text: String): String {
    var upper = false
    val sb = StringBuilder()
    text.codePoints().forEach { cp ->
        val s = String(Character.toChars(cp))
        if (!Character.isAlphabetic(cp)) {
            sb.append(s)
        } else {
            upper = !upper
            sb.append(if (upper) s.uppercase() else s.lowercase())
        }
    }
    return sb.toString()
}

fun clap(text: String): String {
    val words = text.splitWhite()
    if (words.isEmpty()) return "👏"
    return "👏 ${words.joinToString(" 👏 ")} 👏"
}

fun yell(text: String): String = "${text.trimWhite().trimEnd('.', '!', '?').uppercase()}!!!"

private val FACES = listOf("uwu", "owo", ">w<", "^w^", "(・`ω´・)", "rawr x3")

fun uwu(text: String): String {
    val cps = text.codePoints().toArray()
    val sb = StringBuilder(text.length + 16)
    for ((i, c) in cps.withIndex()) {
        when {
            c == 'r'.code || c == 'l'.code -> sb.append('w')
            c == 'R'.code || c == 'L'.code -> sb.append('W')
            (c == 'n'.code || c == 'N'.code) && cps.getOrNull(i + 1)?.let { it < 128 && it.toChar() in "aeiou" } == true -> {
                sb.appendCodePoint(c)
                sb.append('y')
            }
            else -> sb.appendCodePoint(c)
        }
    }
    val face = FACES[stableBelow(FACES.size.toLong(), text.toByteArray(Charsets.UTF_8)).toInt()]
    return "${sb.toString().trimEnd { isWhite(it.code) }} $face"
}

/** A three-round fight between the caller and [foe], with a random winner. */
internal fun fight(tr: Translator, loc: Locale, caller: Long, foe: Long, botId: Long, rand: Rand = ::randBelow): String {
    val a = mention(caller)
    val b = mention(foe)
    if (caller == foe) return tr.t(loc, "fight-self", mapOf("me" to a))
    val lines = mutableListOf(tr.t(loc, "fight-start", mapOf("a" to a, "b" to b)))
    val hp = longArrayOf(100, 100)
    for (round in 0 until 3) {
        val attacker = ((round + rand(2)) % 2).toInt()
        val dmg = 10 + rand(45)
        hp[1 - attacker] -= dmg
        val (x, y) = if (attacker == 0) a to b else b to a
        lines += tr.pick(loc, "fight-move", mapOf("a" to x, "b" to y, "dmg" to dmg.toString()), rand)
    }
    val winner = when {
        hp[0] == hp[1] -> if (foe == botId) b else if (rand(2) == 0L) a else b
        hp[0] > hp[1] -> a
        else -> b
    }
    lines += tr.t(loc, "fight-win", mapOf("winner" to winner))
    return lines.joinToString("\n")
}

/** The `/roll` text: at most 20 rolls are listed, the total counts all of them. */
internal fun rollReply(tr: Translator, loc: Locale, count: Long, sides: Long, rand: Rand = ::randBelow): String {
    val rolls = List(count.toInt()) { rand(sides) + 1 }
    val more = if (rolls.size > 20) " …" else ""
    return tr.t(
        loc,
        "roll-reply",
        mapOf(
            "dice" to "${count}d$sides",
            "rolls" to rolls.take(20).joinToString(", ") + more,
            "total" to rolls.sum().toString(),
        ),
    )
}

/** The options of a command, by name: text options and user ids. No guild, no member. */
class FunArgs(val strings: Map<String, String> = emptyMap(), val users: Map<String, Long> = emptyMap())

/**
 * The reply text of every command but `/ping`; `null` when [name] is not one or a required option is missing.
 * [caller] is the user who ran it, [botId] the bot's own user.
 */
fun funReply(tr: Translator, loc: Locale, name: String, caller: Long, botId: Long, args: FunArgs, rand: Rand = ::randBelow): String? {
    fun t(key: String, vararg a: Pair<String, String>) = tr.t(loc, key, mapOf(*a))
    val me = mention(caller)
    return when (name) {
        "8ball" -> {
            val question = args.strings["question"] ?: return null
            t("eightball-reply", "question" to question, "answer" to tr.pick(loc, "eightball", rand = rand))
        }
        "coinflip" -> when (val n = rand(1001)) {
            0L -> tr.pick(loc, "coinflip-edge", rand = rand)
            else -> if (n % 2 == 0L) t("coinflip-heads") else t("coinflip-tails")
        }
        "roll" -> {
            val spec = args.strings["dice"] ?: "1d6"
            val parsed = parseDice(spec)
            if (parsed == null) {
                t("roll-bad")
            } else {
                val (count, sides) = parsed
                rollReply(tr, loc, count, sides, rand)
            }
        }
        "choose" -> {
            val options = (args.strings["options"] ?: return null).split(',', '|').map { it.trimWhite() }.filter { it.isNotEmpty() }
            when (options.size) {
                0 -> t("choose-none")
                1 -> t("choose-one", "option" to options[0])
                else -> t("choose-reply", "option" to options[rand(options.size.toLong()).toInt()])
            }
        }
        "rate" -> {
            val thing = args.strings["thing"] ?: return null
            val score = stableBelow(11, "rate".toByteArray(), thing.trimWhite().lowercase().toByteArray(Charsets.UTF_8))
            t("rate-reply", "thing" to thing.trimWhite(), "score" to score.toString(), "verdict" to tr.verdict(loc, "rate-verdict", score, 10))
        }
        "ship" -> {
            val a = args.users["first"] ?: return null
            val b = args.users["second"] ?: caller
            val (lo, hi) = if (java.lang.Long.compareUnsigned(a, b) <= 0) a to b else b to a
            val pct = stableBelow(101, "ship".toByteArray(), le(lo), le(hi))
            t(
                "ship-reply",
                "a" to mention(a), "b" to mention(b), "percent" to pct.toString(), "bar" to bar(pct),
                "verdict" to tr.verdict(loc, "ship-verdict", pct, 100),
            )
        }
        "mock" -> mock(args.strings["text"] ?: return null)
        "clap" -> clap(args.strings["text"] ?: return null)
        "uwu" -> uwu(args.strings["text"] ?: return null)
        "yell" -> yell(args.strings["text"] ?: return null)
        "reverse" -> {
            val cps = (args.strings["text"] ?: return null).codePoints().toArray()
            val sb = StringBuilder()
            for (i in cps.indices.reversed()) sb.appendCodePoint(cps[i])
            sb.toString()
        }
        "sus" -> {
            val who = args.users["user"] ?: caller
            val pct = stableBelow(101, "sus".toByteArray(), le(who))
            t("sus-reply", "user" to mention(who), "percent" to pct.toString(), "verdict" to tr.verdict(loc, "sus-verdict", pct, 100))
        }
        "iq" -> {
            val who = args.users["user"] ?: caller
            val iq = stableBelow(250, "iq".toByteArray(), le(who)) + 1
            t("iq-reply", "user" to mention(who), "iq" to iq.toString(), "verdict" to tr.verdict(loc, "iq-verdict", iq, 250))
        }
        "slap", "bonk", "hug" -> {
            val target = args.users["user"] ?: return null
            when (target) {
                caller -> t("$name-self", "me" to me)
                botId -> t("$name-bot", "me" to me)
                else -> tr.pick(loc, name, mapOf("me" to me, "target" to mention(target)), rand)
            }
        }
        "fight" -> fight(tr, loc, caller, args.users["user"] ?: return null, botId, rand)
        "advice" -> tr.pick(loc, "advice", rand = rand)
        "nothing" -> tr.pick(loc, "nothing", rand = rand)
        "explode" -> tr.pick(loc, "explode", mapOf("me" to me), rand)
        else -> null
    }
}

private val EVERYWHERE = arrayOf(InteractionContextType.GUILD, InteractionContextType.BOT_DM, InteractionContextType.PRIVATE_CHANNEL)
private val BOTH_INSTALLS = arrayOf(IntegrationType.GUILD_INSTALL, IntegrationType.USER_INSTALL)

private fun slash(name: String, vararg options: OptionData): SlashCommandData =
    Jda.slash(name, CommandDefs.desc("cmd-$name-desc"))
        .setContexts(*EVERYWHERE)
        .setIntegrationTypes(*BOTH_INSTALLS)
        .addOptions(*options)

private fun text(name: String, descKey: String, max: Int, required: Boolean = true) =
    OptionData(OptionType.STRING, name, CommandDefs.desc(descKey), required).setMaxLength(max)

private fun user(name: String, descKey: String, required: Boolean) =
    OptionData(OptionType.USER, name, CommandDefs.desc(descKey), required)

/** The Fun commands. All answer publicly with mentions disabled. */
object FunCommands : OpenCommand {
    override val data: List<CommandData> = listOf(
        slash("ping"),
        slash("8ball", text("question", "cmd-fun-opt-question-desc", 400)),
        slash("coinflip"),
        slash("roll", text("dice", "cmd-roll-opt-dice-desc", 20, required = false)),
        slash("choose", text("options", "cmd-choose-opt-options-desc", 400)),
        slash("rate", text("thing", "cmd-rate-opt-thing-desc", 200)),
        slash("ship", user("first", "cmd-ship-opt-first-desc", true), user("second", "cmd-ship-opt-second-desc", false)),
        slash("mock", text("text", "cmd-fun-opt-text-desc", 400)),
        slash("clap", text("text", "cmd-fun-opt-text-desc", 400)),
        slash("uwu", text("text", "cmd-fun-opt-text-desc", 400)),
        slash("yell", text("text", "cmd-fun-opt-text-desc", 400)),
        slash("reverse", text("text", "cmd-fun-opt-text-desc", 400)),
        slash("sus", user("user", "cmd-fun-opt-user-desc", false)),
        slash("iq", user("user", "cmd-fun-opt-user-desc", false)),
        slash("slap", user("user", "cmd-fun-opt-target-desc", true)),
        slash("bonk", user("user", "cmd-fun-opt-target-desc", true)),
        slash("hug", user("user", "cmd-fun-opt-target-desc", true)),
        slash("fight", user("user", "cmd-fun-opt-target-desc", true)),
        slash("advice"),
        slash("nothing"),
        slash("explode"),
    )

    override fun handles(name: String): Boolean = name in NAMES

    override suspend fun handle(app: App, event: GenericCommandInteractionEvent) {
        val loc = Locale.fromDiscordOrDefault(event.userLocale.locale)
        if (event.name == "ping") return Ping.handle(app, event, loc)
        val args = FunArgs(
            strings = event.options.filter { it.type == OptionType.STRING }.associate { it.name to it.asString },
            users = event.options.filter { it.type == OptionType.USER }.associate { it.name to it.asUser.idLong },
        )
        val text = funReply(app.tr, loc, event.name, event.user.idLong, event.jda.selfUser.idLong, args)
            ?: app.tr.t(loc, "err-internal")
        say(event, text)
    }
}

/** Answers publicly right away; mentions never ping. */
suspend fun say(event: GenericCommandInteractionEvent, content: String) {
    event.reply(content).setAllowedMentions(emptyList()).submit().await()
}
