package net.polarsystems.manager.link

import net.polarsystems.proto.Capability
import net.polarsystems.proto.JValue
import net.polarsystems.proto.isLinkId
import net.polarsystems.proto.isLinkToken
import net.polarsystems.proto.jsonString
import net.polarsystems.proto.parseJson
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** One paired PolarBot: where to dial, which Discord server it serves, what it may do, and the secret to present. */
data class StoredLink(
    val linkId: String,
    val botUrl: String,
    val guildId: String,
    val guildName: String,
    val managerName: String,
    val caps: List<Capability>,
    val token: String,
) {
    override fun toString() = "StoredLink($linkId, $botUrl, guild=$guildId)" // never the token
}

/**
 * The links, one JSON file each in [dir] (owned by the service user, mode 0600 files in a 0700 directory: the manager has to
 * be able to present the token, so it can't be a hash here). Writes are atomic; the running manager notices changes by listing.
 */
class LinkStore(val dir: Path) {
    fun list(): List<StoredLink> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".json") }.toList() }.mapNotNull { runCatching { read(it) }.getOrNull() }.sortedBy { it.linkId }
    }

    fun add(l: StoredLink) {
        require(isLinkId(l.linkId) && isLinkToken(l.token))
        Files.createDirectories(dir)
        runCatching { Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------")) }
        val b = StringBuilder("{")
        fun f(k: String, v: String, comma: Boolean = true) { b.append('"').append(k).append("\":"); b.jsonString(v); if (comma) b.append(',') }
        f("link_id", l.linkId); f("bot_url", l.botUrl); f("guild_id", l.guildId); f("guild_name", l.guildName); f("manager_name", l.managerName)
        b.append("\"caps\":[").append(l.caps.joinToString(",") { "\"${it.wire}\"" }).append("],"); f("token", l.token, false); b.append('}')
        val tmp = Files.createTempFile(dir, ".link", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        Files.writeString(tmp, b.toString())
        Files.move(tmp, dir.resolve("${l.linkId}.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun remove(linkId: String): Boolean = isLinkId(linkId) && Files.deleteIfExists(dir.resolve("$linkId.json"))

    private fun read(p: Path): StoredLink {
        val o = (parseJson(Files.readString(p)) as JValue.Obj).fields
        fun s(k: String) = (o[k] as JValue.Str).value
        val caps = (o["caps"] as JValue.Arr).items.map { v -> Capability.entries.first { it.wire == (v as JValue.Str).value } }
        return StoredLink(s("link_id"), s("bot_url"), s("guild_id"), s("guild_name"), s("manager_name"), caps, s("token"))
            .also { require(isLinkId(it.linkId) && isLinkToken(it.token) && p.fileName.toString() == "${it.linkId}.json") }
    }
}
