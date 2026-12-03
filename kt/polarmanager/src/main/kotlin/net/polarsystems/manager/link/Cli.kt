package net.polarsystems.manager.link

import kotlinx.coroutines.runBlocking
import net.polarsystems.manager.app.now
import net.polarsystems.manager.config.Config
import net.polarsystems.manager.db.Store
import net.polarsystems.proto.Capability
import net.polarsystems.proto.Origin

const val LINK_USAGE = """usage: polarmanager link bot|server [--bot wss://URL | --local] [--grant chat,server_read,server_control,link_confirm,ranks[,console][,moderate]] [--console] [--name NAME]
       polarmanager links
       polarmanager unlink [LINK_ID]"""

const val LOCAL_BOT_URL = "ws://127.0.0.1:8790/v1/manager"

fun linksDir(config: Config) = (config.database.path.toAbsolutePath().parent ?: java.nio.file.Path.of(".")).resolve("links")

private fun audit(config: Config, action: String, detail: String) {
    runCatching { Store.open(config.database.path).audit("cli", Origin.ADMIN, action, null, detail, now()) }
}

/** `polarmanager link|links|unlink`; the exit status. [out]/[err]/[readLine] are the terminal (tests replace them). */
fun runLinkCommand(
    cmd: String, rest: List<String>, config: Config, bot: String?, local: Boolean, grant: List<Capability>?, console: Boolean, name: String?,
    out: (String) -> Unit = ::println, err: (String) -> Unit = System.err::println, readLine: () -> String? = ::readlnOrNull,
): Int {
    val store = LinkStore(linksDir(config))
    when (cmd) {
        "links" -> {
            val links = store.list()
            if (links.isEmpty()) out("no linked Discord servers") else for (l in links) out("${l.linkId}\t${l.guildName} (${l.guildId})\t${l.botUrl}\t${l.caps.joinToString(",") { it.wire }}")
            return 0
        }
        "unlink" -> {
            val links = store.list()
            val target = rest.firstOrNull()?.let { id -> links.firstOrNull { it.linkId == id } } ?: links.singleOrNull()?.takeIf { rest.isEmpty() }
            if (target == null) {
                err(if (links.isEmpty()) "nothing is linked" else "which link? one of: ${links.joinToString(", ") { it.linkId }}")
                return 1
            }
            store.remove(target.linkId)
            audit(config, "link_unlinked", "link ${target.linkId} guild ${target.guildId} ${target.guildName}")
            out("unlinked ${target.guildName}; a running polarmanager tells the bot within 10 seconds (else use /server unlink in Discord)")
            return 0
        }
        "link" -> {
            if (rest.singleOrNull() !in setOf("bot", "server")) { err(LINK_USAGE); return 2 }
            if (store.list().size >= config.link.maxGuilds) { err("already ${config.link.maxGuilds} Discord servers linked ([pairing] max_guilds); unlink one first"); return 1 }
            val caps = (grant ?: DEFAULT_GRANT).let { if (console && Capability.CONSOLE !in it) it + Capability.CONSOLE else it }
            if (caps.any { it !in GRANTABLE }) { err("--grant may only list: ${GRANTABLE.joinToString(",") { it.wire }}"); return 2 }
            val url = bot ?: if (local) LOCAL_BOT_URL else DEFAULT_BOT_URL
            val managerName = (name ?: "polarmanager").lowercase()
            if (!Regex("[a-z0-9][a-z0-9_-]{0,31}").matches(managerName)) { err("--name must be 1-32 characters of a-z, 0-9, _ or -"); return 2 }
            return try {
                val http = newHttpClient()
                try {
                    val link = runBlocking {
                        pair(http, url, managerName, caps, show = { code ->
                            val shown = code.chunked(4).joinToString("-")
                            out("Pairing code: $shown (valid 10 minutes, one use)")
                            out("An Admin of the Discord server you want to link runs:  /link polarmanager code:$shown")
                            out("The bot may then: ${caps.joinToString(", ") { it.wire }}. Waiting...")
                            if (Capability.MODERATE in caps) out("NOTE: moderate lets that bot see moderation events AND issue bans and kicks in your games.")
                            if (Capability.CONSOLE in caps) out("NOTE: console lets that bot's Discord Admins run console commands on your game servers.")
                        }, confirm = { o ->
                            out("A Discord server asks to be linked. Check that it is yours:")
                            out("  server id: ${o.guildId}   name: \"${o.guildName}\"   redeemed by user id: ${o.userId}")
                            out("Type the last 4 digits of the server id to link it (anything else cancels):")
                            readLine()?.trim() == o.guildId.takeLast(4)
                        }, existingIds = store.list().map { it.linkId }.toSet())
                    }
                    store.add(link)
                    audit(config, "link_paired", "link ${link.linkId} guild ${link.guildId} ${link.guildName} caps ${caps.joinToString(",") { it.wire }}")
                    out("Linked to \"${link.guildName}\". The running polarmanager connects within 10 seconds; then run /server setup in Discord.")
                    0
                } finally {
                    http.close()
                }
            } catch (e: PairingFailed) {
                err("polarmanager: ${e.message}")
                1
            }
        }
    }
    err(LINK_USAGE)
    return 2
}
