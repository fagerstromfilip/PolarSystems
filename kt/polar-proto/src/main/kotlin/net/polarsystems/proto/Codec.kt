package net.polarsystems.proto

import java.math.BigInteger

// `server_status` alone ignores unknown fields (forward compatibility: every optional extra it gains is additive).
// Strict body decoding (serde's `deny_unknown_fields`, `Option` fields default to absent and accept `null`, required
// fields must be present and non-null) and the encoding in declaration order. One deliberate difference (ruling R5-9):
// serde would also read a struct from a JSON array (positional) and a unit enum from a one-key object; no client sends
// those, and the Kotlin hub refuses them.

internal class BodyError(message: String) : Exception(message)

private fun fail(msg: String): Nothing = throw BodyError(msg)

/** Reads one JSON object as a struct with the given field names. */
internal class Fields(v: JValue, private val struct: String, names: List<String>, lenient: Boolean = false) {
    private val m: Map<String, JValue>

    init {
        if (v !is JValue.Obj) fail("invalid type: expected struct $struct")
        m = v.fields
        if (!lenient) for (k in m.keys) if (k !in names) fail("unknown field `$k`")
    }

    /** `null` when absent or JSON `null`. */
    fun opt(name: String): JValue? = m[name]?.takeUnless { it == JValue.Null }

    fun req(name: String): JValue = opt(name) ?: fail("missing field `$name`")
}

private inline fun <T> field(block: () -> T): T = try {
    block()
} catch (e: FieldError) {
    fail(e.message ?: "invalid value")
}

internal fun JValue.string(): String = (this as? JValue.Str)?.value ?: fail("invalid type: expected a string")
internal fun JValue.boolean(): Boolean = (this as? JValue.Bool)?.value ?: fail("invalid type: expected a boolean")

private fun JValue.int(min: BigInteger, max: BigInteger): BigInteger {
    val n = this as? JValue.Num ?: fail("invalid type: expected an integer")
    val v = n.integer() ?: fail("invalid type: floating point, expected an integer")
    if (v < min || v > max) fail("invalid value: integer out of range")
    return v
}

private val ZERO = BigInteger.ZERO
internal fun JValue.u8(): Int = int(ZERO, BigInteger.valueOf(255)).toInt()
internal fun JValue.u32(): Long = int(ZERO, BigInteger.valueOf(4_294_967_295)).toLong()
internal fun JValue.u64(): ULong = int(ZERO, BigInteger("18446744073709551615")).toString().toULong()
internal fun JValue.i64(): Long = int(BigInteger.valueOf(Long.MIN_VALUE), BigInteger.valueOf(Long.MAX_VALUE)).toLong()

internal fun JValue.f64(): Double {
    val n = this as? JValue.Num ?: fail("invalid type: expected a number")
    return n.raw.toDouble().takeIf { it.isFinite() } ?: fail("invalid value: number out of range")
}

internal fun <E> JValue.enumOf(values: Array<E>): E where E : Enum<E>, E : Wire {
    val s = string()
    return values.firstOrNull { it.wire == s } ?: fail("unknown variant `$s`")
}

internal fun JValue.list(): List<JValue> = (this as? JValue.Arr)?.items ?: fail("invalid type: expected a sequence")

private fun JValue.text(max: Int) = field { Text.of(max, string()) }
private fun JValue.line(max: Int) = field { Line.of(max, string()) }
private fun JValue.msgId() = field { MsgId(string()) }
private fun JValue.gameId() = field { GameId(string()) }

internal fun decodeIdentity(v: JValue): Identity {
    val f = Fields(v, "Identity", listOf("discord", "minecraft", "steam"))
    return Identity(
        f.opt("discord")?.let { field { DiscordId(it.string()) } },
        f.opt("minecraft")?.let { field { MinecraftUuid(it.string()) } },
        f.opt("steam")?.let { field { SteamId(it.string()) } },
    )
}

private fun decodeIssuer(v: JValue): Issuer {
    val f = Fields(v, "Issuer", listOf("name", "identity"))
    return Issuer(f.req("name").line(MAX_NAME_CHARS), f.opt("identity")?.let(::decodeIdentity))
}

private fun decodePresence(v: JValue): Presence {
    val f = Fields(v, "Presence", listOf("game", "player", "name"))
    return Presence(f.req("game").gameId(), decodeIdentity(f.req("player")), f.req("name").line(MAX_NAME_CHARS))
}

private fun decodePing(v: JValue): Ping = Ping(Fields(v, "Ping", listOf("ts")).req("ts").i64())

/** The body of message [type] (one of [Message.TYPES]); throws [BodyError]. */
internal fun decodeBody(type: String, data: JValue): Message = when (type) {
    "hello" -> Fields(data, "Hello", listOf("kind", "token", "capabilities", "software")).let { f ->
        Message.HelloMsg(
            Hello(
                f.req("kind").enumOf(ClientKind.entries.toTypedArray()),
                field { Token(f.req("token").string()) },
                f.req("capabilities").list().map { it.enumOf(Capability.entries.toTypedArray()) },
                f.req("software").line(64),
            ),
        )
    }
    "welcome" -> Fields(data, "Welcome", listOf("capabilities", "heartbeat_secs", "game")).let { f ->
        Message.WelcomeMsg(
            Welcome(f.req("capabilities").list().map { it.enumOf(Capability.entries.toTypedArray()) }, f.req("heartbeat_secs").u32(), f.opt("game")?.gameId()),
        )
    }
    "error" -> Fields(data, "ErrorMsg", listOf("code", "message", "ref_id")).let { f ->
        Message.Error(ErrorMsg(f.req("code").enumOf(ErrorCode.entries.toTypedArray()), f.req("message").text(MAX_MESSAGE_CHARS), f.opt("ref_id")?.msgId()))
    }
    "ping" -> Message.PingMsg(decodePing(data))
    "pong" -> Message.PongMsg(decodePing(data))
    "chat" -> Fields(data, "Chat", listOf("origin", "game", "author", "author_name", "text")).let { f ->
        Message.ChatMsg(
            Chat(
                f.req("origin").enumOf(Origin.entries.toTypedArray()), f.opt("game")?.gameId(), decodeIdentity(f.req("author")),
                f.req("author_name").line(MAX_NAME_CHARS), f.req("text").text(MAX_CHAT_CHARS),
            ),
        )
    }
    "scan_report" -> Fields(data, "ScanReport", listOf("origin", "game", "author", "author_name", "text", "score", "signals")).let { f ->
        Message.ScanReportMsg(
            ScanReport(
                f.req("origin").enumOf(Origin.entries.toTypedArray()), f.opt("game")?.gameId(), decodeIdentity(f.req("author")),
                f.req("author_name").line(MAX_NAME_CHARS), f.req("text").text(MAX_CHAT_CHARS), f.req("score").u8(),
                f.req("signals").list().map { it.line(64) },
            ),
        )
    }
    "player_join" -> Message.PlayerJoin(decodePresence(data))
    "player_leave" -> Message.PlayerLeave(decodePresence(data))
    "game_event" -> Fields(data, "GameEvent", listOf("game", "kind", "player", "name", "text")).let { f ->
        Message.GameEventMsg(GameEvent(f.req("game").gameId(), f.req("kind").line(32), f.opt("player")?.let(::decodeIdentity), f.opt("name")?.line(MAX_NAME_CHARS), f.req("text").text(MAX_MESSAGE_CHARS)))
    }
    "moderation" -> Fields(data, "Moderation", listOf("action", "target", "reason", "duration_secs", "issuer", "origin", "game", "case_id")).let { f ->
        Message.ModerationMsg(
            Moderation(
                f.req("action").enumOf(ModAction.entries.toTypedArray()), decodeIdentity(f.req("target")), f.req("reason").text(MAX_REASON_CHARS),
                f.opt("duration_secs")?.u64(), decodeIssuer(f.req("issuer")), f.req("origin").enumOf(Origin.entries.toTypedArray()),
                f.opt("game")?.gameId(), f.opt("case_id")?.i64(),
            ),
        )
    }
    "moderation_result" -> Fields(data, "ModerationResult", listOf("ref_id", "ok", "case_id", "message")).let { f ->
        Message.ModerationResultMsg(ModerationResult(f.req("ref_id").msgId(), f.req("ok").boolean(), f.opt("case_id")?.i64(), f.opt("message")?.text(MAX_MESSAGE_CHARS)))
    }
    "link_request" -> Fields(data, "LinkRequest", listOf("game", "player", "name")).let { f ->
        Message.LinkRequestMsg(LinkRequest(f.req("game").gameId(), decodeIdentity(f.req("player")), f.req("name").line(MAX_NAME_CHARS)))
    }
    "link_code" -> Fields(data, "LinkCode", listOf("ref_id", "player", "code", "expires_in_secs")).let { f ->
        Message.LinkCodeMsg(LinkCode(f.req("ref_id").msgId(), decodeIdentity(f.req("player")), field { LinkCodeStr(f.req("code").string()) }, f.req("expires_in_secs").u32()))
    }
    "link_confirm" -> Fields(data, "LinkConfirm", listOf("code", "discord", "name")).let { f ->
        Message.LinkConfirmMsg(LinkConfirm(field { LinkCodeStr(f.req("code").string()) }, field { DiscordId(f.req("discord").string()) }, f.req("name").line(MAX_NAME_CHARS)))
    }
    "link_result" -> Fields(data, "LinkResult", listOf("ref_id", "ok", "identity", "message")).let { f ->
        Message.LinkResultMsg(LinkResult(f.opt("ref_id")?.msgId(), f.req("ok").boolean(), f.opt("identity")?.let(::decodeIdentity), f.opt("message")?.text(MAX_MESSAGE_CHARS)))
    }
    "unlink" -> Message.UnlinkMsg(Unlink(decodeIdentity(Fields(data, "Unlink", listOf("account")).req("account"))))
    "ranks_update" -> Fields(data, "RanksUpdate", listOf("identity", "ranks")).let { f ->
        Message.RanksUpdateMsg(RanksUpdate(decodeIdentity(f.req("identity")), f.req("ranks").list().map { it.line(64) }))
    }
    "server_control" -> Fields(data, "ServerControl", listOf("game", "action")).let { f ->
        Message.ServerControlMsg(ServerControl(f.req("game").gameId(), f.req("action").enumOf(ControlAction.entries.toTypedArray())))
    }
    "server_status" -> Fields(data, "ServerStatus", listOf("game", "state", "players", "max_players", "ref_id", "message", "tps1", "tps5", "tps15", "uptime_secs", "version", "player_names", "channel", "icon_hash", "address"), lenient = true).let { f ->
        Message.ServerStatusMsg(
            ServerStatus(
                f.req("game").gameId(), f.req("state").enumOf(GameState.entries.toTypedArray()), f.opt("players")?.u32(), f.opt("max_players")?.u32(),
                f.opt("ref_id")?.msgId(), f.opt("message")?.text(MAX_MESSAGE_CHARS),
                f.opt("tps1")?.f64(), f.opt("tps5")?.f64(), f.opt("tps15")?.f64(), f.opt("uptime_secs")?.i64(), f.opt("version")?.line(32),
                f.opt("player_names")?.list()?.map { it.line(MAX_NAME_CHARS) }, f.opt("channel")?.line(32), f.opt("icon_hash")?.line(128), f.opt("address")?.line(64),
            ),
        )
    }
    "server_create" -> Fields(data, "ServerCreate", listOf("game", "type", "version", "memory_gb", "issuer", "channel", "icon")).let { f ->
        Message.ServerCreateMsg(ServerCreate(f.req("game").gameId(), f.req("type").enumOf(ServerType.entries.toTypedArray()), f.req("version").line(32), f.req("memory_gb").u32(), decodeIssuer(f.req("issuer")), f.opt("channel")?.line(32), f.opt("icon")?.text(MAX_ICON_CHARS)))
    }
    "server_set" -> Fields(data, "ServerSet", listOf("game", "version", "channel", "issuer")).let { f ->
        Message.ServerSetMsg(ServerSet(f.req("game").gameId(), f.opt("version")?.line(32), f.opt("channel")?.line(32), decodeIssuer(f.req("issuer"))))
    }
    "server_icon" -> Fields(data, "ServerIcon", listOf("game", "png", "issuer")).let { f ->
        Message.ServerIconMsg(ServerIcon(f.req("game").gameId(), f.req("png").text(MAX_ICON_CHARS), decodeIssuer(f.req("issuer"))))
    }
    "server_address" -> Fields(data, "ServerAddress", listOf("game", "address", "issuer")).let { f ->
        Message.ServerAddressMsg(ServerAddress(f.req("game").gameId(), f.opt("address")?.line(64), decodeIssuer(f.req("issuer"))))
    }
    "console_command" -> Fields(data, "ConsoleCommand", listOf("game", "command", "issuer")).let { f ->
        Message.ConsoleCommandMsg(ConsoleCommand(f.req("game").gameId(), f.req("command").text(MAX_COMMAND_CHARS), decodeIssuer(f.req("issuer"))))
    }
    "console_output" -> Fields(data, "ConsoleOutput", listOf("game", "ref_id", "output")).let { f ->
        Message.ConsoleOutputMsg(ConsoleOutput(f.req("game").gameId(), f.req("ref_id").msgId(), f.req("output").text(MAX_CONSOLE_OUTPUT_CHARS)))
    }
    "games_list" -> {
        Fields(data, "GamesList", emptyList())
        Message.GamesListMsg(GamesList)
    }
    "games" -> Fields(data, "Games", listOf("games")).let { f ->
        Message.GamesMsg(
            Games(
                f.req("games").list().map { g ->
                    val gf = Fields(g, "GameInfo", listOf("id", "kind", "state"))
                    GameInfo(gf.req("id").gameId(), gf.req("kind").enumOf(GameKind.entries.toTypedArray()), gf.req("state").enumOf(GameState.entries.toTypedArray()))
                },
            ),
        )
    }
    "log_tail" -> Fields(data, "LogTail", listOf("game", "lines")).let { f ->
        val n = f.req("lines").u32()
        if (n !in 1..MAX_LOG_LINES) fail("invalid value: lines must be 1..=$MAX_LOG_LINES")
        Message.LogTailMsg(LogTail(f.req("game").gameId(), n.toInt()))
    }
    "log_lines" -> Fields(data, "LogLines", listOf("game", "lines")).let { f ->
        Message.LogLinesMsg(LogLines(f.req("game").gameId(), f.req("lines").list().map { it.text(MAX_LOG_LINE_CHARS) }))
    }
    "link_remove" -> Fields(data, "LinkRemove", listOf("discord_id", "platform", "account")).let { f ->
        Message.LinkRemoveMsg(
            LinkRemove(
                field { DiscordId(f.req("discord_id").string()) }, f.req("platform").enumOf(LinkPlatform.entries.toTypedArray()),
                f.req("account").line(MAX_NAME_CHARS),
            ),
        )
    }
    "my_data" -> Message.MyDataMsg(MyData(field { DiscordId(Fields(data, "MyData", listOf("discord_id")).req("discord_id").string()) }))
    "my_data_result" -> Fields(data, "MyDataResult", listOf("links", "moderation")).let { f ->
        Message.MyDataResultMsg(
            MyDataResult(
                f.req("links").list().map { l ->
                    val lf = Fields(l, "MyLink", listOf("platform", "account", "linked_at"))
                    MyLink(lf.req("platform").enumOf(LinkPlatform.entries.toTypedArray()), lf.req("account").line(MAX_NAME_CHARS), lf.req("linked_at").i64())
                },
                f.req("moderation").list().map { m ->
                    val mf = Fields(m, "MyModeration", listOf("action", "reason", "at", "expires_at"))
                    MyModeration(
                        mf.req("action").enumOf(ModAction.entries.toTypedArray()), mf.req("reason").text(MAX_REASON_CHARS), mf.req("at").i64(),
                        mf.opt("expires_at")?.i64(),
                    )
                },
            ),
        )
    }
    else -> fail("unknown variant `$type`")
}

// ---- encoding ----

private fun s(c: Checked?) = c?.let { str(it.value) }
private fun w(e: Wire) = str(e.wire)

internal fun encodeIdentity(i: Identity) = obj("discord" to s(i.discord), "minecraft" to s(i.minecraft), "steam" to s(i.steam))
private fun encodeIssuer(i: Issuer) = obj("name" to str(i.name.value), "identity" to i.identity?.let(::encodeIdentity))
private fun encodePresence(p: Presence) = obj("game" to s(p.game), "player" to encodeIdentity(p.player), "name" to str(p.name.value))
private fun caps(c: List<Capability>) = arr(c.map(::w))

internal fun encodeBody(m: Message): JValue = when (m) {
    is Message.HelloMsg -> m.body.let { obj("kind" to w(it.kind), "token" to str(it.token.expose()), "capabilities" to caps(it.capabilities), "software" to str(it.software.value)) }
    is Message.WelcomeMsg -> m.body.let { obj("capabilities" to caps(it.capabilities), "heartbeat_secs" to num(it.heartbeatSecs), "game" to s(it.game)) }
    is Message.Error -> m.body.let { obj("code" to w(it.code), "message" to str(it.message.value), "ref_id" to s(it.refId)) }
    is Message.PingMsg -> obj("ts" to num(m.body.ts))
    is Message.PongMsg -> obj("ts" to num(m.body.ts))
    is Message.ChatMsg -> m.body.let {
        obj("origin" to w(it.origin), "game" to s(it.game), "author" to encodeIdentity(it.author), "author_name" to str(it.authorName.value), "text" to str(it.text.value))
    }
    is Message.ScanReportMsg -> m.body.let {
        obj(
            "origin" to w(it.origin), "game" to s(it.game), "author" to encodeIdentity(it.author), "author_name" to str(it.authorName.value),
            "text" to str(it.text.value), "score" to num(it.score.toLong()), "signals" to arr(it.signals.map { l -> str(l.value) }),
        )
    }
    is Message.PlayerJoin -> encodePresence(m.body)
    is Message.PlayerLeave -> encodePresence(m.body)
    is Message.GameEventMsg -> m.body.let {
        obj("game" to s(it.game), "kind" to str(it.kind.value), "player" to it.player?.let(::encodeIdentity), "name" to it.name?.let { n -> str(n.value) }, "text" to str(it.text.value))
    }
    is Message.ModerationMsg -> m.body.let {
        obj(
            "action" to w(it.action), "target" to encodeIdentity(it.target), "reason" to str(it.reason.value),
            "duration_secs" to it.durationSecs?.let(::unum), "issuer" to encodeIssuer(it.issuer), "origin" to w(it.origin),
            "game" to s(it.game), "case_id" to it.caseId?.let(::num),
        )
    }
    is Message.ModerationResultMsg -> m.body.let {
        obj("ref_id" to s(it.refId), "ok" to bool(it.ok), "case_id" to it.caseId?.let(::num), "message" to it.message?.let { t -> str(t.value) })
    }
    is Message.LinkRequestMsg -> m.body.let { obj("game" to s(it.game), "player" to encodeIdentity(it.player), "name" to str(it.name.value)) }
    is Message.LinkCodeMsg -> m.body.let {
        obj("ref_id" to s(it.refId), "player" to encodeIdentity(it.player), "code" to s(it.code), "expires_in_secs" to num(it.expiresInSecs))
    }
    is Message.LinkConfirmMsg -> m.body.let { obj("code" to s(it.code), "discord" to s(it.discord), "name" to str(it.name.value)) }
    is Message.LinkResultMsg -> m.body.let {
        obj("ref_id" to s(it.refId), "ok" to bool(it.ok), "identity" to it.identity?.let(::encodeIdentity), "message" to it.message?.let { t -> str(t.value) })
    }
    is Message.UnlinkMsg -> obj("account" to encodeIdentity(m.body.account))
    is Message.RanksUpdateMsg -> m.body.let { obj("identity" to encodeIdentity(it.identity), "ranks" to arr(it.ranks.map { l -> str(l.value) })) }
    is Message.ServerControlMsg -> m.body.let { obj("game" to s(it.game), "action" to w(it.action)) }
    is Message.ServerStatusMsg -> m.body.let {
        obj(
            "game" to s(it.game), "state" to w(it.state), "players" to it.players?.let(::num), "max_players" to it.maxPlayers?.let(::num),
            "ref_id" to s(it.refId), "message" to it.message?.let { t -> str(t.value) },
            "tps1" to it.tps1?.let(::dbl), "tps5" to it.tps5?.let(::dbl), "tps15" to it.tps15?.let(::dbl), "uptime_secs" to it.uptimeSecs?.let(::num),
            "version" to it.version?.let { l -> str(l.value) }, "player_names" to it.playerNames?.let { n -> arr(n.map { l -> str(l.value) }) },
            "channel" to it.channel?.let { l -> str(l.value) }, "icon_hash" to it.iconHash?.let { l -> str(l.value) },
            "address" to it.address?.let { l -> str(l.value) },
        )
    }
    is Message.ServerCreateMsg -> m.body.let {
        obj("game" to s(it.game), "type" to w(it.type), "version" to str(it.version.value), "memory_gb" to num(it.memoryGb), "issuer" to encodeIssuer(it.issuer),
            "channel" to it.channel?.let { l -> str(l.value) }, "icon" to it.icon?.let { t -> str(t.value) },
        )
    }
    is Message.ServerSetMsg -> m.body.let {
        obj("game" to s(it.game), "version" to it.version?.let { l -> str(l.value) }, "channel" to it.channel?.let { l -> str(l.value) }, "issuer" to encodeIssuer(it.issuer))
    }
    is Message.ServerIconMsg -> m.body.let { obj("game" to s(it.game), "png" to str(it.png.value), "issuer" to encodeIssuer(it.issuer)) }
    is Message.ServerAddressMsg -> m.body.let { obj("game" to s(it.game), "address" to it.address?.let { l -> str(l.value) }, "issuer" to encodeIssuer(it.issuer)) }
    is Message.ConsoleCommandMsg -> m.body.let { obj("game" to s(it.game), "command" to str(it.command.value), "issuer" to encodeIssuer(it.issuer)) }
    is Message.ConsoleOutputMsg -> m.body.let { obj("game" to s(it.game), "ref_id" to s(it.refId), "output" to str(it.output.value)) }
    is Message.GamesListMsg -> obj()
    is Message.GamesMsg -> obj("games" to arr(m.body.games.map { obj("id" to s(it.id), "kind" to w(it.kind), "state" to w(it.state)) }))
    is Message.LogTailMsg -> m.body.let { obj("game" to s(it.game), "lines" to num(it.lines.toLong())) }
    is Message.LogLinesMsg -> m.body.let { obj("game" to s(it.game), "lines" to arr(it.lines.map { l -> str(l.value) })) }
    is Message.LinkRemoveMsg -> m.body.let { obj("discord_id" to s(it.discord), "platform" to w(it.platform), "account" to str(it.account.value)) }
    is Message.MyDataMsg -> obj("discord_id" to s(m.body.discord))
    is Message.MyDataResultMsg -> m.body.let {
        obj(
            "links" to arr(it.links.map { l -> obj("platform" to w(l.platform), "account" to str(l.account.value), "linked_at" to num(l.linkedAt)) }),
            "moderation" to arr(
                it.moderation.map { x -> obj("action" to w(x.action), "reason" to str(x.reason.value), "at" to num(x.at), "expires_at" to x.expiresAt?.let(::num)) },
            ),
        )
    }
}
