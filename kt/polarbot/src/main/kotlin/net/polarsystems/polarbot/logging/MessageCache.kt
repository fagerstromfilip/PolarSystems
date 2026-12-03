package net.polarsystems.polarbot.logging

/** Most messages remembered per channel (Rust's twilight cache setting in `app.rs`). */
const val MESSAGE_CACHE_PER_CHANNEL = 200

/** Most messages remembered in total; a JVM-side bound Rust did not need (R4-1). */
const val MESSAGE_CACHE_TOTAL = 50_000

/** What the log needs of a message to show "before" on an edit or delete: text, author and attachment names. */
data class CachedMessage(
    val id: Long,
    val channelId: Long,
    val guildId: Long,
    val authorId: Long,
    val content: String,
    val attachmentNames: List<String>,
    /** Authored by another bot or a webhook (not this bot). */
    val automated: Boolean = false,
)

/**
 * The recent messages of the guilds that log message events, for the "before" text of edits and deletes (R4-1; JDA keeps
 * no message cache, Rust's twilight did). Memory only, never written anywhere and never logged: at most
 * [perChannel] messages per channel and [total] overall; the oldest entry goes first. Entries are removed on delete,
 * channel delete and guild leave. All methods are cheap and non-blocking (a short lock), safe on a JDA event thread.
 */
class MessageCache(
    private val perChannel: Int = MESSAGE_CACHE_PER_CHANNEL,
    private val total: Int = MESSAGE_CACHE_TOTAL,
) {
    init {
        require(perChannel > 0 && total > 0)
    }

    private val lock = Any()

    /** Insertion order = age; replacing a value (an edit) keeps the position. */
    private val byId = LinkedHashMap<Long, CachedMessage>()
    private val byChannel = HashMap<Long, ArrayDeque<Long>>()

    val size: Int get() = synchronized(lock) { byId.size }

    fun get(id: Long): CachedMessage? = synchronized(lock) { byId[id] }

    /** Stores [m]; an existing id is replaced (its age is kept). Evicts the oldest entries above the bounds. */
    fun put(m: CachedMessage) = synchronized(lock) {
        val old = byId.put(m.id, m)
        if (old != null) {
            if (old.channelId != m.channelId) {
                byChannel[old.channelId]?.remove(m.id)
                byChannel.getOrPut(m.channelId) { ArrayDeque() }.addLast(m.id)
            }
            return@synchronized
        }
        val ids = byChannel.getOrPut(m.channelId) { ArrayDeque() }
        ids.addLast(m.id)
        while (ids.size > perChannel) byId.remove(ids.removeFirst())
        while (byId.size > total) {
            val eldest = byId.values.first()
            byId.remove(eldest.id)
            dropFromChannel(eldest)
        }
    }

    /** Removes and returns the message (a delete). */
    fun remove(id: Long): CachedMessage? = synchronized(lock) {
        val m = byId.remove(id) ?: return@synchronized null
        dropFromChannel(m)
        m
    }

    fun removeAll(ids: Collection<Long>) = synchronized(lock) { ids.forEach { id -> byId.remove(id)?.let(::dropFromChannel) } }

    fun removeChannel(channel: Long) = synchronized(lock) {
        byChannel.remove(channel)?.forEach { byId.remove(it) }
    }

    fun removeGuild(guild: Long) = synchronized(lock) {
        val gone = byId.values.filter { it.guildId == guild }
        for (m in gone) {
            byId.remove(m.id)
            dropFromChannel(m)
        }
    }

    private fun dropFromChannel(m: CachedMessage) {
        val ids = byChannel[m.channelId] ?: return
        ids.remove(m.id)
        if (ids.isEmpty()) byChannel.remove(m.channelId)
    }
}
