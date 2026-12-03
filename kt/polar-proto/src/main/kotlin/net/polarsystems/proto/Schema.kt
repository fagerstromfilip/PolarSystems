package net.polarsystems.proto

// The JSON schema (draft 2020-12) of the envelope and every message, from the Kotlin definitions; it reproduces
// `kt/polar-proto/schema/polar-protocol-v1.json` (schemars' output for the Rust types) byte for byte. The
// descriptions are the types' documentation.

private const val TEXT_DESC = "Free text; control characters other than LF and TAB are rejected."
private const val LINE_DESC = "One line of text; no control characters."

private fun ref(name: String) = obj("\$ref" to str("#/\$defs/$name"))
private fun refD(name: String, desc: String) = obj("\$ref" to str("#/\$defs/$name"), "description" to str(desc))
private fun optRef(name: String, desc: String? = null) =
    obj("anyOf" to arr(listOf(ref(name), obj("type" to str("null")))), "description" to desc?.let(::str))

private fun nullable(type: String, optional: Boolean) = if (optional) arr(listOf(str(type), str("null"))) else str(type)

private fun textS(max: Int, desc: String? = null, optional: Boolean = false) =
    obj("description" to str(desc ?: TEXT_DESC), "maxLength" to num(max.toLong()), "type" to nullable("string", optional))

private fun lineS(max: Int, desc: String? = null) =
    obj("description" to str(desc ?: LINE_DESC), "maxLength" to num(max.toLong()), "minLength" to num(1), "type" to str("string"))

private const val CHANNEL_DESC = "Release channel: `stable`, `staging`, `nightly` or `rawhide`."

private fun optLine(max: Int, desc: String? = null) =
    obj("description" to str(desc ?: LINE_DESC), "maxLength" to num(max.toLong()), "minLength" to num(1), "type" to arr(listOf(str("string"), str("null"))))

private fun optArray(items: JValue, desc: String) =
    obj("description" to str(desc), "items" to items, "type" to arr(listOf(str("array"), str("null"))))

private fun f64S() = obj("format" to str("double"), "type" to arr(listOf(str("number"), str("null"))))

private fun uintS(format: String, optional: Boolean = false, desc: String? = null, max: Long? = null) = obj(
    "description" to desc?.let(::str), "format" to str(format), "maximum" to max?.let(::num), "minimum" to num(0),
    "type" to nullable("integer", optional),
)

private fun i64S(optional: Boolean = false, desc: String? = null) =
    obj("description" to desc?.let(::str), "format" to str("int64"), "type" to nullable("integer", optional))

private fun arrayS(items: JValue, desc: String? = null) = obj("description" to desc?.let(::str), "items" to items, "type" to str("array"))

private fun struct(desc: String?, required: List<String>, vararg props: Pair<String, JValue>) = obj(
    "additionalProperties" to bool(false),
    "description" to desc?.let(::str),
    "properties" to obj(*props),
    "required" to required.takeIf { it.isNotEmpty() }?.let { r -> arr(r.map(::str)) },
    "type" to str("object"),
)

private fun pattern(p: String, desc: String? = null) = obj("description" to desc?.let(::str), "pattern" to str(p), "type" to str("string"))

private fun plainEnum(values: List<String>) = obj("enum" to arr(values.map(::str)), "type" to str("string"))

/** schemars' layout: undocumented variants grouped into one `enum` first, then one `const` per documented variant. */
private fun docEnum(desc: String?, variants: List<Pair<String, String?>>): JValue {
    val plain = variants.filter { it.second == null }.map { it.first }
    val documented = variants.filter { it.second != null }
    val one = buildList {
        if (plain.isNotEmpty()) add(plainEnum(plain))
        documented.forEach { (v, d) -> add(obj("const" to str(v), "description" to str(d!!), "type" to str("string"))) }
    }
    return obj("description" to desc?.let(::str), "oneOf" to arr(one))
}

private val defs: Map<String, JValue> by lazy {
    mapOf(
        "Capability" to docEnum(
            "What a client is allowed to send. Granted per client in PolarManager's config; see\n[`crate::Message::required_capability`].",
            listOf(
                "chat" to "Send `chat`.",
                "presence" to "Send `player_join` / `player_leave` / `game_event`.",
                "moderate" to "Send `moderation`.",
                "link_request" to "Send `link_request` (game side) and `unlink`.",
                "link_confirm" to "Send `link_confirm` (Discord side) and `unlink`.",
                "ranks" to "Send `ranks_update`.",
                "server_control" to "Send `server_control` (start/stop/restart/status of game servers).",
                "server_status" to "Send `server_status` about its own game server.",
                "console" to "Send `console_command` (issue console commands).",
                "console_host" to "Receive `console_command` and send `console_output` (run console commands).",
                "server_read" to "Send `games_list`, `log_tail` and `server_control` with action `status` (web clients and the bot).",
                "link_remove" to "Send `link_remove` and `my_data` (web clients only).",
                "server_create" to "Send `server_create` (create and start a new game server; the bot, only when the owner grants it).",
            ),
        ),
        "Chat" to struct(
            "A chat message. From a game: relayed to Discord. From the bot: relayed into `game`\n(or every game when absent). Every relayed message is scanned first.",
            listOf("origin", "author", "author_name", "text"),
            "author" to ref("Identity"), "author_name" to lineS(MAX_NAME_CHARS), "game" to optRef("GameId"),
            "origin" to ref("Origin"), "text" to textS(MAX_CHAT_CHARS),
        ),
        "ClientKind" to docEnum(
            "What kind of program a client is. Fixed per client in PolarManager's config.",
            listOf(
                "bot" to "PolarBot (Discord).",
                "polarcraft" to "The PolarCraft Paper plugin (one per Minecraft server).",
                "polarscript" to "PolarScript (Stormworks), through the HTTP shim.",
                "admin" to "An administrative tool.",
                "web" to "PolarWeb, the website backend (no chat, no console).",
            ),
        ),
        "ClientName" to pattern("^[a-z0-9_-]{1,32}$"),
        "ConsoleCommand" to struct(
            "Bot/admin → manager → the game's console host. Audit-logged with its issuer.",
            listOf("game", "command", "issuer"),
            "command" to textS(MAX_COMMAND_CHARS), "game" to ref("GameId"), "issuer" to refD("Issuer", "Who asked (shown in the audit log)."),
        ),
        "ConsoleOutput" to struct(
            "Console host → manager → the client that sent the command.",
            listOf("game", "ref_id", "output"),
            "game" to ref("GameId"), "output" to textS(MAX_CONSOLE_OUTPUT_CHARS), "ref_id" to refD("MsgId", "The `id` of the `console_command`."),
        ),
        "ControlAction" to plainEnum(ControlAction.entries.map { it.wire }),
        "DiscordId" to pattern("^[1-9][0-9]{0,19}$"),
        "ErrorCode" to docEnum(
            null,
            listOf(
                "bad_request" to "Malformed JSON, missing or invalid fields, oversized message.", "unsupported_version" to null,
                "unknown_type" to null, "auth_failed" to "Bad or missing token, or `hello` not first.",
                "forbidden" to "Missing capability, wrong origin or wrong game.", "rate_limited" to null, "not_found" to null, "internal" to null,
            ),
        ),
        "ErrorMsg" to struct(
            null, listOf("code", "message"),
            "code" to ref("ErrorCode"), "message" to textS(MAX_MESSAGE_CHARS),
            "ref_id" to optRef("MsgId", "The id of the message this error answers, when known."),
        ),
        "GameId" to pattern("^[a-z0-9_-]{1,32}$"),
        "GameInfo" to struct(
            "One configured game server and its state.", listOf("id", "kind", "state"),
            "id" to ref("GameId"), "kind" to ref("GameKind"), "state" to ref("GameState"),
        ),
        "GameKind" to plainEnum(GameKind.entries.map { it.wire }),
        "GameState" to plainEnum(GameState.entries.map { it.wire }),
        "Games" to struct(
            "Manager → web: answer to `games_list`.", listOf("games"),
            "games" to arrayS(ref("GameInfo")),
        ),
        "GamesList" to struct("Web → manager: list the configured games with their states. Answered with `games`.", emptyList()),
        "Hello" to struct(
            "First message of every connection, client → manager. The envelope's `from` is the\nclient's configured name.",
            listOf("kind", "token", "capabilities", "software"),
            "capabilities" to arrayS(ref("Capability"), "Requested capabilities; the manager grants the subset allowed by its config."),
            "kind" to ref("ClientKind"), "software" to lineS(64, "Client software and version, for logs (`polarcraft/0.1.0`)."),
            "token" to ref("Token"),
        ),
        "Identity" to struct(
            "One person across platforms: any non-empty subset of the three accounts.", emptyList(),
            "discord" to optRef("DiscordId"), "minecraft" to optRef("MinecraftUuid"), "steam" to optRef("SteamId"),
        ),
        "Issuer" to struct("Who issued a moderation action.", listOf("name"), "identity" to optRef("Identity"), "name" to lineS(MAX_NAME_CHARS)),
        "LinkCode" to struct(
            "Manager → game: the code to show the player. Valid for `expires_in_secs`, single use.",
            listOf("ref_id", "player", "code", "expires_in_secs"),
            "code" to ref("LinkCodeStr"), "expires_in_secs" to uintS("uint32"), "player" to ref("Identity"), "ref_id" to ref("MsgId"),
        ),
        "LinkCodeStr" to pattern("^[0-9]{10}$"),
        "LinkConfirm" to struct(
            "Bot → manager: a Discord user entered a code (`/link code:`).", listOf("code", "discord", "name"),
            "code" to ref("LinkCodeStr"), "discord" to ref("DiscordId"), "name" to lineS(MAX_NAME_CHARS),
        ),
        "LinkPlatform" to plainEnum(LinkPlatform.entries.map { it.wire }),
        "LinkRemove" to struct(
            "Web → manager: remove one linked game account from the person of `discord_id`. Audit-logged. " +
                "Answered with `link_result`, or `error` `not_found` when that account is not linked to that person.",
            listOf("discord_id", "platform", "account"),
            "account" to lineS(MAX_NAME_CHARS, "A Minecraft UUID or a Steam id, matching `platform`."), "discord_id" to ref("DiscordId"),
            "platform" to ref("LinkPlatform"),
        ),
        "LinkRequest" to struct(
            "Game → manager: a player typed `/link` (`?link`). Answered with `link_code`.", listOf("game", "player", "name"),
            "game" to ref("GameId"), "name" to lineS(MAX_NAME_CHARS),
            "player" to refD("Identity", "The player's game account (Minecraft UUID or Steam id, not Discord)."),
        ),
        "LinkResult" to struct(
            "Manager → bot (answer to `link_confirm`) and → the game the code came from.", listOf("ok"),
            "identity" to optRef("Identity", "The full linked identity on success."), "message" to textS(MAX_MESSAGE_CHARS, optional = true),
            "ok" to obj("type" to str("boolean")), "ref_id" to optRef("MsgId"),
        ),
        "LogLines" to struct(
            "Manager → web: answer to `log_tail`. Secrets are masked; the newest lines that fit one frame are returned.",
            listOf("game", "lines"),
            "game" to ref("GameId"), "lines" to arrayS(textS(MAX_LOG_LINE_CHARS)),
        ),
        "LogTail" to struct(
            "Web → manager: the last `lines` (1..=500) log lines of a configured game's unit. Answered with `log_lines`.",
            listOf("game", "lines"),
            "game" to ref("GameId"), "lines" to obj("format" to str("uint32"), "maximum" to num(MAX_LOG_LINES.toLong()), "minimum" to num(1), "type" to str("integer")),
        ),
        "MinecraftUuid" to pattern("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"),
        "ModAction" to docEnum(
            null,
            listOf(
                "ban" to "Permanent ban; no duration.", "tempban" to "Ban with a duration (required).", "kick" to "No duration.",
                "warn" to "No duration.", "mute" to "Duration optional (absent = until lifted).",
                "unban" to "Lifts every ban and tempban in force for the target's person. No duration.",
                "unmute" to "Lifts every mute in force for the target's person. No duration.",
            ),
        ),
        "Moderation" to struct(
            "A ban/tempban/kick/warn/mute. Client → manager: stored once (the manager assigns\n`case_id`), answered with " +
                "`moderation_result`, then sent to every client with the\ntarget's full linked identity so each side enforces it. " +
                "`unban`/`unmute` lift what is in\nforce instead (no case id; `moderation_result.ok` is false when nothing was lifted).",
            listOf("action", "target", "reason", "issuer", "origin"),
            "action" to ref("ModAction"), "case_id" to i64S(true, "Set by the manager; clients leave it out."),
            "duration_secs" to uintS("uint64", optional = true), "game" to optRef("GameId", "The game server it happened on, if any."),
            "issuer" to ref("Issuer"), "origin" to refD("Origin", "Must match the sending client's platform (`discord` for the bot, ...)."),
            "reason" to textS(MAX_REASON_CHARS), "target" to ref("Identity"),
        ),
        "ModerationResult" to struct(
            null, listOf("ref_id", "ok"),
            "case_id" to i64S(true), "message" to textS(MAX_MESSAGE_CHARS, optional = true), "ok" to obj("type" to str("boolean")), "ref_id" to ref("MsgId"),
        ),
        "MsgId" to pattern("^[A-Za-z0-9_-]{1,64}$"),
        "MyData" to struct(
            "Web → manager: the links and moderation history stored for the person of `discord_id`. Answered with `my_data_result`.",
            listOf("discord_id"), "discord_id" to ref("DiscordId"),
        ),
        "MyDataResult" to struct(
            "Manager → web: answer to `my_data` (empty lists for an unknown id).", listOf("links", "moderation"),
            "links" to arrayS(ref("MyLink")), "moderation" to arrayS(ref("MyModeration")),
        ),
        "MyLink" to struct(
            "A linked game account.", listOf("platform", "account", "linked_at"),
            "account" to lineS(MAX_NAME_CHARS), "linked_at" to i64S(), "platform" to ref("LinkPlatform"),
        ),
        "MyModeration" to struct(
            "A moderation record about the person (unix seconds).", listOf("action", "reason", "at"),
            "action" to ref("ModAction"), "at" to i64S(), "expires_at" to i64S(true), "reason" to textS(MAX_REASON_CHARS),
        ),
        "Origin" to docEnum(
            "Where an action or a chat message came from.",
            listOf("discord" to null, "minecraft" to null, "stormworks" to null, "admin" to null, "web" to null, "manager" to "PolarManager itself (automatic actions)."),
        ),
        "Ping" to struct("`ping` and `pong`: `ts` is the sender's unix time in milliseconds, echoed back.", listOf("ts"), "ts" to i64S()),
        "Presence" to struct(
            "`player_join` / `player_leave`, game → manager → bot.", listOf("game", "player", "name"),
            "game" to ref("GameId"), "name" to lineS(MAX_NAME_CHARS), "player" to ref("Identity"),
        ),
        "GameEvent" to struct(
            "`game_event`, game → manager → bot: something that happened on the game server (death, advancement, command, dimension, kick, ban, server_start, server_stop, server_crash, ...).",
            listOf("game", "kind", "text"),
            "game" to ref("GameId"), "kind" to lineS(32), "name" to lineS(MAX_NAME_CHARS), "player" to optRef("Identity"), "text" to textS(MAX_MESSAGE_CHARS),
        ),
        "RanksUpdate" to struct(
            "Bot → manager → games: the Discord ranks (mapped role names) of a person.", listOf("identity", "ranks"),
            "identity" to ref("Identity"), "ranks" to arrayS(lineS(64)),
        ),
        "ScanReport" to struct(
            "Game chat that the scanner blocked, manager → bot (for the mod log).",
            listOf("origin", "author", "author_name", "text", "score", "signals"),
            "author" to ref("Identity"), "author_name" to lineS(MAX_NAME_CHARS), "game" to optRef("GameId"), "origin" to ref("Origin"),
            "score" to uintS("uint8", desc = "0..=100.", max = 255), "signals" to arrayS(lineS(64), "Scanner signal names (`threat-list-domain`, ...)."),
            "text" to textS(MAX_CHAT_CHARS),
        ),
        "ServerControl" to struct(
            "Bot/admin → manager: control a game server's systemd unit. Answered with\n`server_status`.", listOf("game", "action"),
            "action" to ref("ControlAction"), "game" to ref("GameId"),
        ),
        "ServerCreate" to struct(
            "Bot → manager: create a new game server and start it. Needs `server_create`; audit-logged with its\nissuer. Answered with `server_status` (`starting`, or why it was refused).",
            listOf("game", "type", "version", "memory_gb", "issuer"),
            "channel" to optLine(32, CHANNEL_DESC), "icon" to textS(MAX_ICON_CHARS, "Base64 PNG, already re-encoded by the bot.", optional = true),
            "game" to ref("GameId"), "issuer" to refD("Issuer", "Who asked (shown in the audit log)."), "memory_gb" to uintS("uint32", max = 64, desc = "Java heap in whole gigabytes, 1..=64."),
            "type" to ref("ServerType"), "version" to lineS(32, "`latest` or a version like `1.21.4`."),
        ),
        "ServerSet" to struct(
            "Bot → manager: change a server's game version and/or release channel (at least one). Needs `server_create`;\naudit-logged with its issuer. Answered with `server_status` (`starting`, or why it was refused).",
            listOf("game", "issuer"),
            "channel" to optLine(32, CHANNEL_DESC), "game" to ref("GameId"), "issuer" to refD("Issuer", "Who asked (shown in the audit log)."),
            "version" to optLine(32, "`latest` or a version like `1.21.4`."),
        ),
        "ServerIcon" to struct(
            "Bot → manager: set a server's icon. Needs `server_create`; audit-logged with its issuer. Answered with\n`server_status`.",
            listOf("game", "png", "issuer"),
            "game" to ref("GameId"), "issuer" to refD("Issuer", "Who asked (shown in the audit log)."),
            "png" to textS(MAX_ICON_CHARS, "Base64 PNG, already re-encoded by the bot."),
        ),
        "ServerAddress" to struct(
            "Bot → manager: set a server's join address, or clear it (`null`). Needs `server_create`; audit-logged\nwith its issuer. Answered with `server_status`.",
            listOf("game", "issuer"),
            "address" to optLine(64, "`HOST[:PORT]`: a hostname, IPv4 or IPv6 (`[v6]:port` with a port); port 1..=65535."),
            "game" to ref("GameId"), "issuer" to refD("Issuer", "Who asked (shown in the audit log)."),
        ),
        "ServerType" to plainEnum(ServerType.entries.map { it.wire }),
        "ServerStatus" to struct(
            "A game server's state. Game → manager (heartbeat with player counts) and manager →\nbot (answers and changes).",
            listOf("game", "state"),
            "address" to optLine(64, "Join address `HOST[:PORT]`."), "channel" to optLine(32, CHANNEL_DESC), "game" to ref("GameId"), "icon_hash" to optLine(128), "max_players" to uintS("uint32", optional = true),
            "message" to textS(MAX_MESSAGE_CHARS, optional = true), "player_names" to optArray(lineS(MAX_NAME_CHARS), "At most $MAX_PLAYER_NAMES names."),
            "players" to uintS("uint32", optional = true), "tps1" to f64S(), "tps15" to f64S(), "tps5" to f64S(), "uptime_secs" to i64S(optional = true),
            "version" to optLine(32), "ref_id" to optRef("MsgId", "Answer to this `server_control`."), "state" to ref("GameState"),
        ),
        "SteamId" to pattern("^7656119[0-9]{10}$"),
        "Token" to pattern("^[!-~]{32,256}$", "The client's secret token (printable ASCII)."),
        "Unlink" to struct(
            "Removes the given accounts from their person (always allowed for the account's own\nplatform). Answered with `link_result`.",
            listOf("account"), "account" to ref("Identity"),
        ),
        "Welcome" to struct(
            "Reply to a valid `hello`.", listOf("capabilities", "heartbeat_secs"),
            "capabilities" to arrayS(ref("Capability"), "Granted capabilities."),
            "game" to optRef("GameId", "The game server this client belongs to (game plugins only)."),
            "heartbeat_secs" to uintS("uint32", desc = "The manager pings every `heartbeat_secs`; a client silent for three intervals is\ndisconnected."),
        ),
    )
}

/** Each message type's body definition. */
private val BODIES = listOf(
    "Hello", "Welcome", "ErrorMsg", "Ping", "Ping", "Chat", "ScanReport", "Presence", "Presence", "Moderation", "ModerationResult",
    "LinkRequest", "LinkCode", "LinkConfirm", "LinkResult", "Unlink", "RanksUpdate", "ServerControl", "ServerStatus", "ConsoleCommand",
    "ConsoleOutput", "GamesList", "Games", "LogTail", "LogLines", "LinkRemove", "MyData", "MyDataResult", "ServerCreate", "ServerSet", "ServerIcon", "ServerAddress", "GameEvent",
)

/** The JSON schema of the envelope and every message. */
fun jsonSchema(): JValue = obj(
    "\$defs" to JValue.Obj(LinkedHashMap(defs)),
    "\$schema" to str("https://json-schema.org/draft/2020-12/schema"),
    "description" to str("One message of the Polar protocol. Frames are at most 65536 bytes of UTF-8; unknown fields are rejected everywhere except in `server_status`, which ignores them."),
    "oneOf" to arr(
        Message.TYPES.zip(BODIES).map { (type, body) ->
            obj(
                "properties" to obj("data" to ref(body), "type" to obj("const" to str(type), "type" to str("string"))),
                "required" to arr(listOf(str("type"), str("data"))),
                "type" to str("object"),
            )
        },
    ),
    "properties" to obj(
        "from" to ref("ClientName"), "id" to ref("MsgId"),
        "v" to obj("description" to str("Protocol version; must be 1."), "format" to str("uint32"), "maximum" to num(1), "minimum" to num(1), "type" to str("integer")),
    ),
    "required" to arr(listOf(str("v"), str("id"), str("from"))),
    "title" to str("Polar protocol v1 envelope"),
    "type" to str("object"),
    "unevaluatedProperties" to bool(false),
)

/** The schema file's text (`serde_json::to_string_pretty` plus a newline). */
fun jsonSchemaText(): String = jsonSchema().prettySorted() + "\n"
