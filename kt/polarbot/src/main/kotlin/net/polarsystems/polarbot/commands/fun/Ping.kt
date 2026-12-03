package net.polarsystems.polarbot.commands.`fun`

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.utils.FileUpload
import net.polarsystems.i18n.Locale
import net.polarsystems.polarbot.App
import org.slf4j.LoggerFactory

// /ping: "Pong!", until you overdo it. PolarBot counts each user's pings over the last WINDOW_MS (in memory only) and
// gets annoyed, angry, sad and finally gives up. The EGG_AT-th ping in the window unlocks the easter egg (Egg.kt)
// and resets the count.

/** The window pings are counted in. */
const val WINDOW_MS: Long = 10 * 60 * 1000L

/** Pings in the window that unlock the easter egg. */
const val EGG_AT: Int = 100

/** Users remembered at once; beyond this the oldest activity is forgotten. */
private const val MAX_USERS = 10_000

/** How PolarBot feels about the nth ping in the window. */
enum class Mood(internal val prefix: String) {
    Calm("ping-calm"), Meh("ping-meh"), Annoyed("ping-annoyed"), Angry("ping-angry"), Sad("ping-sad"),
    Done("ping-done"), Egg("ping-done");

    companion object {
        fun forCount(n: Int): Mood = when {
            n <= 4 -> Calm
            n <= 14 -> Meh
            n <= 29 -> Annoyed
            n <= 49 -> Angry
            n <= 69 -> Sad
            n < EGG_AT -> Done
            else -> Egg
        }
    }
}

/** Recent pings per user (thread-safe). */
class PingCounter {
    private val users = HashMap<Long, ArrayDeque<Long>>()

    /** Records a ping by [user] at [now] (ms) and returns how many are in the window, including this one. At [EGG_AT] the user's count starts over. */
    @Synchronized
    fun hit(user: Long, now: Long): Int {
        if (users.size >= MAX_USERS && user !in users) {
            users.values.removeIf { q -> q.isEmpty() || now - q.last() >= WINDOW_MS }
            if (users.size >= MAX_USERS) users.clear()
        }
        val q = users.getOrPut(user) { ArrayDeque() }
        while (q.isNotEmpty() && now - q.first() >= WINDOW_MS) q.removeFirst()
        q.addLast(now)
        val n = q.size
        if (n >= EGG_AT) q.clear()
        return n
    }
}

/** Discord's epoch (2015-01-01) in Unix milliseconds; snowflakes count from it. */
const val DISCORD_EPOCH_MS: Long = 1_420_070_400_000L

/**
 * Milliseconds from the interaction's creation (its snowflake) to [nowMs]: how long it took Discord to deliver it.
 * `null` for a clock that is clearly off.
 */
fun gatewayLagMs(snowflake: Long, nowMs: Long): Long? {
    val created = (snowflake ushr 22) + DISCORD_EPOCH_MS
    return (nowMs - created).takeIf { it in 0 until 60_000 }
}

/** A monotonic clock in ms (like Rust's `Instant`): immune to wall-clock jumps. */
internal fun monotonicMs(): Long = System.nanoTime() / 1_000_000

object Ping {
    private val log = LoggerFactory.getLogger("net.polarsystems.polarbot.commands.fun.ping")
    private val counter = PingCounter()

    suspend fun handle(app: App, event: GenericCommandInteractionEvent, loc: Locale) {
        val user = event.user.idLong
        val n = counter.hit(user, monotonicMs())
        val mood = Mood.forCount(n)
        if (mood == Mood.Egg) return easterEgg(app, event, loc)
        val tr = app.tr
        val text = StringBuilder(tr.t(loc, "${mood.prefix}-${randBelow(VARIANTS.first { it.first == mood.prefix }.second.toLong()) + 1}"))
        val lag = gatewayLagMs(event.interaction.idLong, System.currentTimeMillis())
        if (lag != null) text.append('\n').append(tr.t(loc, "ping-latency", mapOf("ms" to lag.toString())))
        // A hint for the persistent.
        if (n in EGG_AT - 5 until EGG_AT) {
            text.append('\n').append(tr.t(loc, "ping-hint", mapOf("left" to (EGG_AT - n).toString())))
        }
        val started = System.nanoTime()
        say(event, text.toString())
        log.info("ping user={} count={} gateway_lag_ms={} reply_ms={}", user, n, lag, (System.nanoTime() - started) / 1_000_000)
    }

    private suspend fun easterEgg(app: App, event: GenericCommandInteractionEvent, loc: Locale) {
        log.info("ping easter egg unlocked user={}", event.user.idLong)
        // Rendering the GIF the first time takes a moment: acknowledge first.
        event.deferReply().submit().await()
        val bytes = withContext(Dispatchers.Default) { Egg.gif }
        event.hook.editOriginal(app.tr.t(loc, "ping-egg"))
            .setAllowedMentions(emptyList())
            .setFiles(FileUpload.fromData(bytes, "you-asked-for-it.gif"))
            .submit().await()
    }
}
