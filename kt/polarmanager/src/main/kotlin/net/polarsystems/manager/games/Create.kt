package net.polarsystems.manager.games

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import net.polarsystems.proto.isValidAddress

// Creating a game server (0.8.0). PolarManager has no root and no write access to /etc: it only drops a request file into
// its spool folder. A root helper (deploy/games/polar-game-create, started by a systemd path unit) validates it AGAIN,
// from scratch (this check is for early, friendly errors, never the security boundary), runs the install scripts with fixed
// arguments and writes its progress to /run/polar-game-create/<id>.status.

class CreateRefused(message: String) : Exception(message)

/** Release channels a server's PolarBridge can follow; every channel but stable adds `-<channel>` to the id (mc3-staging). */
val CHANNELS = listOf("stable", "staging", "nightly", "rawhide")

/** The channel an id belongs to: its suffix, or stable. */
fun channelOf(id: String): String = CHANNELS.drop(1).firstOrNull { id.endsWith("-$it") } ?: "stable"

/** [id] without its channel suffix. */
fun baseId(id: String): String = channelOf(id).let { if (it == "stable") id else id.removeSuffix("-$it") }

/** The id [base] gets on [channel] (any suffix it has is replaced). */
fun idFor(base: String, channel: String): String = baseId(base) + if (channel == "stable") "" else "-$channel"

/** Paper only for now; [memoryGb] is the Java heap in whole gigabytes, [port] `null` = the first free one. [icon] is a normalised 64x64 PNG. */
data class CreateRequest(
    val id: String, val version: String = "latest", val memoryGb: Int = 4, val port: Int? = null,
    val channel: String = "stable", val icon: ByteArray? = null,
)

/** Change an existing server: any of a new Paper [version], a release [channel] (renames it) and an [icon] (normalised 64x64 PNG); at least one. */
data class SetRequest(val id: String, val version: String? = null, val channel: String? = null, val icon: ByteArray? = null, val noBackup: Boolean = false)

/** What the manager can read about a server from the world-readable files the helper keeps next to its env file. */
data class GameFacts(val channel: String, val version: String?, val iconHash: String?, val address: String? = null)

private val ID_RE = Regex("[a-z0-9][a-z0-9-]{0,31}")
private val VERSION_RE = Regex("latest|[0-9]{1,3}(\\.[0-9]{1,3}){1,2}")
private const val MAX_PNG_BYTES = 64 * 1024

/** `4G`, `4g` or `4` -> 4 (1..64), else null. */
fun parseMemoryGb(s: String): Int? = Regex("([1-9][0-9]?)[gG]?").matchEntire(s)?.groupValues?.get(1)?.toInt()?.takeIf { it <= 64 }

class GameCreator(
    private val spool: Path,
    private val statusDir: Path = Path.of("/run/polar-game-create"),
    /** Where the helper keeps `<id>.version` and `<id>.icon.sha256` (world-readable). */
    private val infoDir: Path = Path.of("/etc/polar-games"),
    /** Whether [id] is a configured Minecraft server (what `set` may change); default: any existing name. */
    private val isGame: ((String) -> Boolean)? = null,
    /** Whether a game or client of that name is already configured. */
    private val exists: (String) -> Boolean,
) {
    private fun checkPng(png: ByteArray) {
        if (png.size > MAX_PNG_BYTES || png.size < 33 || png.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)).not())
            throw CreateRefused("the icon must be a small PNG (run it through normalizeIcon)")
    }

    private fun safeActor(actor: String) = actor.filter { it.isLetterOrDigit() || it in "_.:@- " }.take(64)

    /** Writes [icon] then the request (the helper only looks at `*.req`, so the icon is complete before it fires). */
    private fun write(id: String, text: String, icon: ByteArray?) {
        val file = spool.resolve("$id.req")
        if (Files.exists(file) || status(id) == "running") throw CreateRefused("`$id` is already being changed")
        Files.createDirectories(spool)
        if (icon != null) {
            val ti = Files.createTempFile(spool, ".icon-", ".tmp")
            Files.write(ti, icon)
            Files.move(ti, spool.resolve("$id.icon"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        val tmp = Files.createTempFile(spool, ".req-", ".tmp") // not matched by the helper's *.req
        Files.writeString(tmp, text)
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Writes the request for the helper and returns the id the server gets (the channel adds a suffix). [actor] is only for the helper's journal. */
    fun submit(r: CreateRequest, actor: String, eulaAccepted: Boolean): String {
        if (!eulaAccepted) throw CreateRefused("the Minecraft EULA (https://aka.ms/MinecraftEULA) must be accepted")
        if (r.channel !in CHANNELS) throw CreateRefused("the channel must be one of ${CHANNELS.joinToString(", ")}")
        if (r.channel == "stable" && channelOf(r.id) != "stable") throw CreateRefused("`${r.id}` is a ${channelOf(r.id)} name: say --channel ${channelOf(r.id)}")
        val id = idFor(r.id, r.channel)
        if (!ID_RE.matches(id)) throw CreateRefused("the name must be 1-32 characters of a-z, 0-9 and - (no leading -; a channel adds -${r.channel})")
        if (!VERSION_RE.matches(r.version)) throw CreateRefused("the version must be `latest` or like 1.21.4")
        if (r.memoryGb !in 1..64) throw CreateRefused("memory must be 1G..64G")
        if (r.port != null && r.port !in 1024..65535) throw CreateRefused("the port must be 1024..65535")
        r.icon?.let(::checkPng)
        if (exists(id)) throw CreateRefused("`$id` already exists")
        write(id, "id=$id\ntype=paper\nversion=${r.version}\nmemory_gb=${r.memoryGb}\nport=${r.port ?: "auto"}\neula=accepted\n" +
            (if (r.channel != "stable") "channel=${r.channel}\n" else "") + (if (r.icon != null) "icon=yes\n" else "") + "actor=${safeActor(actor)}\n", r.icon)
        return id
    }

    /** Writes the `set` request; returns the id the server has afterwards (it changes with the channel). Throws [CreateRefused] with the reason. */
    fun submitSet(r: SetRequest, actor: String): String {
        if (!ID_RE.matches(r.id) || isGame?.invoke(r.id) == false || (isGame == null && !exists(r.id))) throw CreateRefused("no game server called `${r.id}`")
        if (r.version == null && r.channel == null && r.icon == null) throw CreateRefused("nothing to change: give a version, a channel or an icon")
        if (r.version != null && !VERSION_RE.matches(r.version)) throw CreateRefused("the version must be `latest` or like 1.21.4")
        if (r.channel != null && r.channel !in CHANNELS) throw CreateRefused("the channel must be one of ${CHANNELS.joinToString(", ")}")
        r.icon?.let(::checkPng)
        val newId = if (r.channel == null) r.id else idFor(r.id, r.channel)
        if (newId != r.id) {
            if (!ID_RE.matches(newId)) throw CreateRefused("`$newId` is too long (at most 32 characters)")
            if (exists(newId) || Files.exists(spool.resolve("$newId.req"))) throw CreateRefused("`$newId` already exists")
        }
        write(r.id, "id=${r.id}\nop=set\n" + (r.version?.let { "version=$it\n" } ?: "") + (r.channel?.let { "channel=$it\n" } ?: "") +
            (if (r.icon != null) "icon=yes\n" else "") + (if (r.noBackup) "nobackup=yes\n" else "") + "actor=${safeActor(actor)}\n", r.icon)
        // The address follows the rename. Moved only once the request is queued (a refused one keeps it).
        if (newId != r.id) runCatching { Files.move(addressFile(r.id), addressFile(newId), StandardCopyOption.REPLACE_EXISTING) }
        return newId
    }

    private fun addressFile(id: String) = spool.resolve("addresses").resolve(id)

    /** Sets (or, with null/empty, clears) the join address of a server; kept in the manager's own spool folder, no root needed. */
    fun setAddress(id: String, address: String?) {
        if (!ID_RE.matches(id) || isGame?.invoke(id) == false || (isGame == null && !exists(id))) throw CreateRefused("no game server called `$id`")
        if (address.isNullOrEmpty()) { Files.deleteIfExists(addressFile(id)); return }
        if (!isValidAddress(address)) throw CreateRefused("the address must be HOST[:PORT]: a hostname or IP, port 1..65535, at most 64 characters (or `none`)")
        Files.createDirectories(addressFile(id).parent)
        val tmp = Files.createTempFile(addressFile(id).parent, ".addr-", ".tmp")
        Files.writeString(tmp, address)
        Files.move(tmp, addressFile(id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** The helper's last word on [id]: `running`, `done` or `failed: ...` (null: it never ran for this name). */
    fun status(id: String, sinceMs: Long = 0): String? {
        if (!ID_RE.matches(id)) return null
        val f = statusDir.resolve("$id.status")   // [sinceMs]: an older answer belongs to an earlier request for the same name
        return runCatching { if (Files.getLastModifiedTime(f).toMillis() < sinceMs) null else Files.readString(f).trim().lineSequence().firstOrNull() }.getOrNull()
    }

    /** Channel (from the id), Paper version and icon hash (from the files the helper writes); null where unknown. */
    fun facts(id: String): GameFacts {
        fun read(ext: String) = if (!ID_RE.matches(id)) null else runCatching { Files.readString(infoDir.resolve("$id.$ext")).trim().takeIf { it.matches(Regex("[0-9a-f.]{1,64}")) } }.getOrNull()
        return GameFacts(channelOf(id), read("version"), read("icon.sha256")?.take(16), runCatching { Files.readString(addressFile(id)).trim().takeIf(::isValidAddress) }.getOrNull())
    }

    companion object {
        /** The creator for this machine's config: the spool next to the database. */
        fun forConfig(config: net.polarsystems.manager.config.Config) = GameCreator(
            (config.database.path.toAbsolutePath().parent ?: Path.of(".")).resolve("create"),
            isGame = { n -> config.games.any { it.id.value == n && it.kind == net.polarsystems.manager.config.GameKind.MINECRAFT } },
            exists = { n -> config.games.any { it.id.value == n } || config.clients.any { it.name.value == n } },
        )
    }
}
