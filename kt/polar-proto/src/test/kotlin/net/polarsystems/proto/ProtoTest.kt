package net.polarsystems.proto

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of `crates/polar-proto` tests (`tests.rs`, `types.rs`, `tests/fixtures.rs`, `tests/schema.rs`) plus the tables golden. */
class ProtoTest {
    private val repo = Path.of(System.getProperty("polar.repo"))

    private val mc = Identity(minecraft = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5"))
    private val discord = Identity(discord = DiscordId("80351110224678912"))

    private fun envelope(m: Message) = Envelope(MsgId("42"), ClientName("polarbot"), m)

    @Test
    fun checkedInSchemaIsCurrent() {
        val path = repo.resolve("kt/polar-proto/schema/polar-protocol-v1.json")
        val fresh = jsonSchemaText()
        if (System.getenv("POLAR_PROTO_BLESS") != null) {
            Files.writeString(path, fresh)
            return
        }
        assertEquals(Files.readString(path), fresh, "$path differs from the Kotlin definitions")
    }

    @Test
    fun schemaListsEveryTypeAndLimit() {
        val text = jsonSchemaText()
        for (ty in Message.TYPES) assertTrue("\"$ty\"" in text, "$ty missing from schema")
        assertTrue("\"maxLength\": 2000" in text)
        assertTrue("\"additionalProperties\": false" in text)
    }

    @Test
    fun polarcraftFixturesAreValidFrames() {
        val path = repo.resolve("polarbridge/core/src/test/resources/protocol-fixtures.json")
        val fixtures = (parseJson(Files.readString(path)) as JValue.Obj).fields
        assertTrue(fixtures.size >= 20)
        for ((name, frame) in fixtures) {
            val env = try {
                Envelope.decode(frame.compact())
            } catch (e: DecodeException) {
                throw AssertionError("fixture `$name` does not decode: ${e.message}")
            }
            // Same JSON value back (field order may differ from the fixture file).
            assertEquals(canonical(frame), canonical(parseJson(env.encode())), "fixture `$name` does not round-trip")
        }
    }

    private fun canonical(v: JValue): String = v.prettySorted()

    @Test
    fun optionalFieldsAreOmitted() {
        assertEquals("""{"v":1,"id":"42","from":"polarbot","type":"ping","data":{"ts":5}}""", envelope(Message.PingMsg(Ping(5))).encode())
        val text = envelope(Message.UnlinkMsg(Unlink(mc))).encode()
        assertFalse("discord" in text || "steam" in text, text)
    }

    private fun base() = """{"v":1,"id":"1","type":"ping","from":"polarbot","data":{"ts":1}}"""

    @Test
    fun rejectsWrongVersionFirst() {
        for (v in listOf("0", "2", "\"1\"", "1.5")) {
            assertIs<DecodeException.UnsupportedVersion>(runCatching { Envelope.decode("""{"v":$v,"id":"1","type":"teleport","from":"polarbot","data":{}}""") }.exceptionOrNull())
        }
        assertIs<DecodeException.Malformed>(runCatching { Envelope.decode("""{"id":"1","type":"ping","from":"polarbot","data":{"ts":1}}""") }.exceptionOrNull())
        Envelope.decode(base())
    }

    @Test
    fun rejectsUnknownType() {
        val e = assertFailsWith<DecodeException.UnknownType> { Envelope.decode(base().replace("\"ping\"", "\"teleport\"")) }
        assertEquals(ErrorCode.UNKNOWN_TYPE, e.code)
    }

    @Test
    fun rejectsOversizedFrames() {
        assertFailsWith<DecodeException.TooLarge> { Envelope.decode("x".repeat(MAX_FRAME_BYTES + 1)) }
        // The largest legal console output (4-byte characters, all escaped quotes) still fits in one frame.
        for (ch in listOf("􏿿", "\"")) {
            val out = Message.ConsoleOutputMsg(ConsoleOutput(GameId("mc1"), MsgId("1"), Text.of(MAX_CONSOLE_OUTPUT_CHARS, ch.repeat(MAX_CONSOLE_OUTPUT_CHARS))))
            Envelope.decode(envelope(out).encode())
        }
    }

    @Test
    fun helloTokenIsNotInToString() {
        val env = envelope(Message.HelloMsg(Hello(ClientKind.POLARCRAFT, Token("t".repeat(43)), listOf(Capability.CHAT), Line.of(64, "pc/1"))))
        assertFalse("tttt" in env.toString(), env.toString())
    }

    @Test
    fun capabilityPolicy() {
        assertFalse(Capability.CONSOLE.allowedFor(ClientKind.POLARSCRIPT))
        assertTrue(Capability.CONSOLE_HOST.allowedFor(ClientKind.POLARSCRIPT))
        assertFalse(Capability.SERVER_CONTROL.allowedFor(ClientKind.POLARCRAFT))
        assertTrue(Capability.LINK_CONFIRM.allowedFor(ClientKind.BOT))
        assertFalse(Capability.LINK_CONFIRM.allowedFor(ClientKind.POLARCRAFT))
        assertFalse(Capability.LINK_CONFIRM.allowedFor(ClientKind.ADMIN))
        val unlink = Message.UnlinkMsg(Unlink(mc))
        assertTrue(unlink.allowedWith(listOf(Capability.LINK_CONFIRM)))
        assertTrue(unlink.allowedWith(listOf(Capability.LINK_REQUEST)))
        assertFalse(unlink.allowedWith(listOf(Capability.CHAT)))
        assertTrue(Message.PingMsg(Ping(0)).allowedWith(emptyList()))
    }

    @Test
    fun tablesMatchRust() {
        val golden = parseJson(Files.readString(Path.of(System.getProperty("polar.testdata"), "proto.json"))) as JValue.Obj
        val t = (golden.fields.getValue("tables") as JValue.Obj).fields
        fun strs(v: JValue) = (v as JValue.Arr).items.map { (it as JValue.Str).value }
        // The Rust export predates the web client (additive in v1): compare everything it knows about.
        val webCaps = setOf(Capability.SERVER_READ, Capability.LINK_REMOVE, Capability.SERVER_CREATE)
        val webTypes = setOf("games_list", "games", "log_tail", "log_lines", "link_remove", "my_data", "my_data_result", "server_create", "server_set", "server_icon", "server_address", "game_event")
        val rustCaps = Capability.entries.filter { it !in webCaps }
        assertEquals(strs(t.getValue("types")), Message.TYPES.filter { it !in webTypes })
        assertEquals(strs(t.getValue("capabilities")), rustCaps.map { it.wire })
        for (row in (t.getValue("allowed_for") as JValue.Arr).items) {
            val f = (row as JValue.Obj).fields
            val kind = ClientKind.entries.first { it.wire == (f.getValue("kind") as JValue.Str).value }
            assertEquals(strs(f.getValue("capabilities")), rustCaps.filter { it.allowedFor(kind) }.map { it.wire }, kind.wire)
        }
        for (row in (t.getValue("origins") as JValue.Arr).items) {
            val f = (row as JValue.Obj).fields
            val kind = ClientKind.entries.first { it.wire == (f.getValue("kind") as JValue.Str).value }
            assertEquals((f.getValue("origin") as JValue.Str).value, Origin.forKind(kind).wire)
        }
        // One sample per type, decoded from the encodings golden.
        val samples = (golden.fields.getValue("encodings") as JValue.Arr).items.mapNotNull { e ->
            ((e as JValue.Obj).fields["frame"] as? JValue.Str)?.let { Envelope.decode(it.value).message }
        }.distinctBy { it.typeName }
        for (row in (t.getValue("per_type") as JValue.Arr).items) {
            val f = (row as JValue.Obj).fields
            val ty = (f.getValue("type") as JValue.Str).value
            val m = samples.first { it.typeName == ty }
            val want = (f.getValue("required") as JValue.Str).value
            val got = when (val r = m.requiredCapability) {
                Required.Any -> "any"
                Required.ManagerOnly -> "manager_only"
                is Required.Cap -> r.capability.wire
            }
            assertEquals(want, got, ty)
            assertEquals(strs(f.getValue("allowed_with_one")), rustCaps.filter { m.allowedWith(listOf(it)) }.map { it.wire }, ty)
            assertEquals((f.getValue("allowed_with_none") as JValue.Bool).value, m.allowedWith(emptyList()), ty)
            assertEquals((f.getValue("allowed_with_all") as JValue.Bool).value, m.allowedWith(rustCaps), ty)
        }
        for (row in (t.getValue("lossy") as JValue.Arr).items) {
            val f = (row as JValue.Obj).fields
            val input = (f.getValue("input") as JValue.Str).value
            assertEquals((f.getValue("max3") as JValue.Str).value, Text.lossy(3, input).value)
            assertEquals((f.getValue("max256") as JValue.Str).value, Text.lossy(256, input).value)
        }
        val display = strs(t.getValue("decode_error_display"))
        assertEquals(display[0], DecodeException.TooLarge(70000).message)
        assertEquals(display[1], DecodeException.UnsupportedVersion().message)
        assertEquals(display[2], DecodeException.UnknownType().message)
        assertEquals(display[3], DecodeException.Invalid("chat", "text is too long").message)
        assertEquals(display[4], DecodeException.Malformed("x").message)
    }

    // web client additions

    private val web = DiscordId("80351110224678912")
    private val steam = "76561198000000000"

    private fun newMessages(): List<Message> = listOf(
        Message.GamesListMsg(GamesList),
        Message.GamesMsg(Games(listOf(GameInfo(GameId("mc1"), GameKind.MINECRAFT, GameState.RUNNING), GameInfo(GameId("sw"), GameKind.STORMWORKS, GameState.UNKNOWN)))),
        Message.LogTailMsg(LogTail(GameId("mc1"), 500)),
        Message.LogLinesMsg(LogLines(GameId("mc1"), listOf(Text.of(2000, "a".repeat(2000)), Text.of(2000, "")))),
        Message.LinkRemoveMsg(LinkRemove(web, LinkPlatform.STORMWORKS, Line.of(64, steam))),
        Message.MyDataMsg(MyData(web)),
        Message.GameEventMsg(GameEvent(GameId("mc1"), Line.of(32, "death"), Identity(minecraft = MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")), Line.of(64, "Steve"), Text.of(512, "fell from a high place"))),
        Message.GameEventMsg(GameEvent(GameId("mc1"), Line.of(32, "server_stop"), null, null, Text.of(512, ""))),
        Message.MyDataResultMsg(
            MyDataResult(
                listOf(MyLink(LinkPlatform.MINECRAFT, Line.of(64, "069a79f4-44e9-4726-a5be-fca90e38aaf5"), 5)),
                listOf(MyModeration(ModAction.MUTE, Text.of(512, "spam"), 7, 9), MyModeration(ModAction.WARN, Text.of(512, "x"), 8)),
            ),
        ),
    )

    @Test
    fun newMessagesRoundTripStrictly() {
        for (m in newMessages()) {
            val frame = envelope(m).encode()
            assertEquals(m, Envelope.decode(frame).message, m.typeName)
            assertEquals(frame, Envelope.decode(frame).encode(), m.typeName)
            // Unknown fields are refused (at the top of the body).
            val withExtra = if ("\"data\":{}" in frame) frame.replace("\"data\":{}", "\"data\":{\"extra\":1}") else frame.replace("\"data\":{", "\"data\":{\"extra\":1,")
            assertTrue(withExtra != frame, m.typeName)
            assertFailsWith<DecodeException.Invalid>(m.typeName) { Envelope.decode(withExtra) }
        }
    }

    private fun frame(type: String, data: String) = """{"v":1,"id":"1","type":"$type","from":"web","data":$data}"""

    @Test
    fun newMessageLimits() {
        Envelope.decode(frame("log_tail", """{"game":"mc1","lines":1}"""))
        for (n in listOf("0", "501", "-1", "1.5")) assertFailsWith<DecodeException.Invalid>(n) { Envelope.decode(frame("log_tail", """{"game":"mc1","lines":$n}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("log_lines", """{"game":"mc1","lines":["${"a".repeat(2001)}"]}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("log_lines", """{"game":"mc1","lines":[${List(501) { "\"a\"" }.joinToString(",")}]}""")) }
        val games = List(MAX_LIST_LEN + 1) { """{"id":"g$it","kind":"minecraft","state":"running"}""" }.joinToString(",")
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("games", """{"games":[$games]}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("games_list", """{"x":1}""")) }
        // link_remove: the account must fit the platform; only game platforms exist.
        Envelope.decode(frame("link_remove", """{"discord_id":"1","platform":"minecraft","account":"069a79f4-44e9-4726-a5be-fca90e38aaf5"}"""))
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("link_remove", """{"discord_id":"1","platform":"minecraft","account":"$steam"}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("link_remove", """{"discord_id":"1","platform":"discord","account":"1"}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("link_remove", """{"discord_id":"1","platform":"steam","account":"$steam"}""")) }
        assertFailsWith<DecodeException.Invalid> { Envelope.decode(frame("my_data", """{}""")) }
    }

    @Test
    fun webCapabilityPolicy() {
        assertEquals(
            setOf(Capability.SERVER_READ, Capability.SERVER_CONTROL, Capability.LINK_CONFIRM, Capability.LINK_REMOVE),
            Capability.entries.filter { it.allowedFor(ClientKind.WEB) }.toSet(),
        )
        assertFalse(Capability.CONSOLE.allowedFor(ClientKind.WEB))
        assertEquals(Origin.WEB, Origin.forKind(ClientKind.WEB))
        for (kind in ClientKind.entries) assertEquals(kind == ClientKind.WEB, Capability.LINK_REMOVE.allowedFor(kind), "$kind")
        // The bot may read too (`/server setup` lists the games).
        for (kind in ClientKind.entries) assertEquals(kind == ClientKind.WEB || kind == ClientKind.BOT, Capability.SERVER_READ.allowedFor(kind), "$kind")
        assertFalse(Capability.SERVER_READ.allowedFor(ClientKind.POLARCRAFT))
    }

    @Test
    fun newMessagesNeedTheirCapabilityAndAreRefusedForEveryOtherKind() {
        val gl = Message.GamesListMsg(GamesList)
        val tail = Message.LogTailMsg(LogTail(GameId("mc1"), 5))
        val rm = Message.LinkRemoveMsg(LinkRemove(web, LinkPlatform.MINECRAFT, Line.of(64, "069a79f4-44e9-4726-a5be-fca90e38aaf5")))
        val md = Message.MyDataMsg(MyData(web))
        for (m in listOf(gl, tail)) {
            assertTrue(m.allowedWith(listOf(Capability.SERVER_READ)))
            assertFalse(m.allowedWith(Capability.entries - Capability.SERVER_READ))
        }
        for (m in listOf(rm, md)) {
            assertTrue(m.allowedWith(listOf(Capability.LINK_REMOVE)))
            assertFalse(m.allowedWith(Capability.entries - Capability.LINK_REMOVE))
        }
        // Per kind: a client of any other kind can never hold the capability, so the message is refused for it.
        for (kind in ClientKind.entries.filter { it != ClientKind.WEB }) {
            val held = Capability.entries.filter { it.allowedFor(kind) }
            // The bot holds `server_read` (`/server setup` lists the games).
            for (m in listOf(gl, tail, rm, md).filter { kind != ClientKind.BOT || it === rm || it === md }) assertFalse(m.allowedWith(held), "${m.typeName} for ${kind.wire}")
        }
        // Manager → web messages are never accepted from a client.
        for (m in newMessages().filter { it.requiredCapability == Required.ManagerOnly }) assertFalse(m.allowedWith(Capability.entries), m.typeName)
    }

    @Test
    fun serverControlStatusAcceptsServerRead() {
        fun sc(a: ControlAction) = Message.ServerControlMsg(ServerControl(GameId("mc1"), a))
        assertTrue(sc(ControlAction.STATUS).allowedWith(listOf(Capability.SERVER_READ)))
        assertTrue(sc(ControlAction.STATUS).allowedWith(listOf(Capability.SERVER_CONTROL)))
        for (a in listOf(ControlAction.START, ControlAction.STOP, ControlAction.RESTART)) {
            assertFalse(sc(a).allowedWith(listOf(Capability.SERVER_READ)), a.wire)
            assertTrue(sc(a).allowedWith(listOf(Capability.SERVER_CONTROL)), a.wire)
        }
        assertFalse(sc(ControlAction.STATUS).allowedWith(listOf(Capability.CONSOLE)))
    }

    // types.rs

    @Test
    fun textLimitsCountCharacters() {
        Text.of(3, "äöü")
        assertFailsWith<FieldError> { Text.of(3, "abcd") }
        Text.of(10, "a\nb\tc")
        assertFailsWith<FieldError> { Text.of(10, "a\u0000b") }
        Text.of(10, "")
        assertEquals("a b", Text.lossy(3, "a\u0007bcdef").value)
    }

    @Test
    fun lineRules() {
        assertFailsWith<FieldError> { Line.of(5, "") }
        assertFailsWith<FieldError> { Line.of(5, "a\nb") }
        Line.of(5, "Alice")
        assertFailsWith<FieldError> { Line.of(5, "Alicia") }
    }

    @Test
    fun ids() {
        DiscordId("80351110224678912")
        for (bad in listOf("", "0", "012", "18446744073709551616", "12a", "-1")) assertFailsWith<FieldError>(bad) { DiscordId(bad) }
        MinecraftUuid("069a79f4-44e9-4726-a5be-fca90e38aaf5")
        for (bad in listOf("069A79F4-44E9-4726-A5BE-FCA90E38AAF5", "069a79f444e94726a5befca90e38aaf5", "069a79f4-44e9-4726-a5be-fca90e38aaf", "069a79f4-44e9-4726-a5be_fca90e38aaf5")) {
            assertFailsWith<FieldError>(bad) { MinecraftUuid(bad) }
        }
        SteamId("76561198000000000")
        for (bad in listOf("7656119800000000", "86561198000000000", "7656119800000000x")) assertFailsWith<FieldError>(bad) { SteamId(bad) }
        LinkCodeStr("0123456789")
        assertFailsWith<FieldError> { LinkCodeStr("123456789") }
        ClientName("mc1-polarcraft")
        assertFailsWith<FieldError> { ClientName("Polar") }
        assertFailsWith<FieldError> { ClientName("a".repeat(33)) }
        MsgId("A-b_9")
        assertFailsWith<FieldError> { MsgId("a b") }
    }

    @Test
    fun tokenIsRedactedAndBounded() {
        assertEquals("Token(<redacted>)", Token("x".repeat(40)).toString())
        assertFailsWith<FieldError> { Token("short") }
        assertFailsWith<FieldError> { Token("x".repeat(257)) }
        assertFailsWith<FieldError> { Token("x".repeat(40) + " ") }
    }

    @Test
    fun moderationValidationNeedsATarget() {
        val m = Message.ModerationMsg(
            Moderation(ModAction.BAN, Identity(), Text.of(512, "r"), null, Issuer(Line.of(64, "M")), Origin.DISCORD),
        )
        assertEquals("target must name at least one account", m.validate())
        assertNull(Message.ModerationMsg((m as Message.ModerationMsg).body.copy(target = discord)).validate())
    }

    @Test
    fun serverCreateRoundTripsAndNeedsItsOwnCapability() {
        val frame = """{"v":1,"id":"a1","from":"polarbot","type":"server_create","data":{"game":"mc2","type":"paper","version":"latest","memory_gb":4,"issuer":{"name":"alice"}}}"""
        val m = Envelope.decode(frame).message as Message.ServerCreateMsg
        assertEquals(frame.replace("""{"name":"alice"}""", """{"name":"alice"}"""), Envelope.decode(frame).encode())
        assertFalse(m.allowedWith(listOf(Capability.SERVER_CONTROL)))
        assertTrue(m.allowedWith(listOf(Capability.SERVER_CREATE)))
        assertFalse(Capability.SERVER_CREATE.allowedFor(ClientKind.WEB))
        assertTrue(Envelope.decode(frame.replace("\"latest\"", "\"1.21.4\"")).message is Message.ServerCreateMsg)
        assertFailsWith<DecodeException> { Envelope.decode(frame.replace("\"latest\"", "\"../x\"")) }
        assertFailsWith<DecodeException> { Envelope.decode(frame.replace("\"memory_gb\":4", "\"memory_gb\":0")) }
    }

    private fun botFrame(type: String, data: String) = """{"v":1,"id":"a1","from":"polarbot","type":"$type","data":$data}"""

    @Test
    fun serverSetAndIconRoundTripValidateAndNeedServerCreate() {
        val set = botFrame("server_set", """{"game":"mc2","version":"1.21.4","channel":"nightly","issuer":{"name":"alice"}}""")
        val m = Envelope.decode(set).message as Message.ServerSetMsg
        assertEquals(set, Envelope.decode(set).encode())
        assertTrue(m.allowedWith(listOf(Capability.SERVER_CREATE)))
        assertFalse(m.allowedWith(listOf(Capability.SERVER_CONTROL)), "the default grant must not change servers")
        assertTrue(Envelope.decode(botFrame("server_set", """{"game":"mc2","channel":"rawhide","issuer":{"name":"a"}}""")).message is Message.ServerSetMsg)
        assertFailsWith<DecodeException> { Envelope.decode(botFrame("server_set", """{"game":"mc2","issuer":{"name":"a"}}""")) }
        assertFailsWith<DecodeException> { Envelope.decode(set.replace("nightly", "beta")) }
        assertFailsWith<DecodeException> { Envelope.decode(set.replace("1.21.4", "../x")) }
        val icon = botFrame("server_icon", """{"game":"mc2","png":"iVBORw0KGgo=","issuer":{"name":"alice"}}""")
        val i = Envelope.decode(icon).message as Message.ServerIconMsg
        assertEquals(icon, Envelope.decode(icon).encode())
        assertTrue(i.allowedWith(listOf(Capability.SERVER_CREATE)))
        assertFalse(i.allowedWith(listOf(Capability.SERVER_CONTROL)))
        val addr = Envelope.decode(botFrame("server_address", """{"game":"mc2","issuer":{"name":"a"}}""")).message
        assertTrue(addr.allowedWith(listOf(Capability.SERVER_CREATE)))
        assertFalse(addr.allowedWith(listOf(Capability.SERVER_CONTROL)))
        assertFailsWith<DecodeException> { Envelope.decode(icon.replace("\"png\":\"iVBORw0KGgo=\"", "\"png\":\"" + "A".repeat(MAX_ICON_CHARS + 1) + "\"")) }
    }

    @Test
    fun serverCreateTakesChannelAndIcon() {
        val c = botFrame("server_create", """{"game":"mc2","type":"paper","version":"latest","memory_gb":4,"issuer":{"name":"a"},"channel":"stable","icon":"AAAA"}""")
        assertEquals(c, Envelope.decode(c).encode())
        assertFailsWith<DecodeException> { Envelope.decode(c.replace("stable", "x")) }
    }

    @Test
    fun serverStatusRichFieldsAreOptionalAndChecked() {
        val old = """{"v":1,"id":"a1","from":"mc2","type":"server_status","data":{"game":"mc2","state":"running"}}"""
        assertEquals(old, Envelope.decode(old).encode())
        val rich = botFrame("server_status", """{"game":"mc2","state":"running","tps1":19.8,"tps5":20.0,"tps15":19.5,"uptime_secs":3600,"version":"1.21.4","player_names":["a","b"],"channel":"stable","icon_hash":"abc"}""")
        val b = (Envelope.decode(rich).message as Message.ServerStatusMsg).body
        assertEquals(19.8, b.tps1)
        assertEquals(listOf("a", "b"), b.playerNames?.map { it.value })
        assertEquals(rich, Envelope.decode(rich).encode())
        val many = (1..51).joinToString(",") { "\"p$it\"" }
        assertFailsWith<DecodeException> { Envelope.decode(rich.replace("\"a\",\"b\"", many)) }
        assertFailsWith<DecodeException> { Envelope.decode(rich.replace("19.8", "\"x\"")) }
    }

    @Test
    fun serverAddressAndStatusAddressAreValidated() {
        for (ok in listOf("play.example.com", "mc1.example.org:25566", "1.2.3.4", "1.2.3.4:25565", "::1", "[2001:db8::1]:25565", "localhost"))
            assertTrue(isValidAddress(ok), ok)
        for (bad in listOf("", "a b", "1.2.3.256", "host:0", "host:65536", "host:", "-a.com", "a..com", "x".repeat(65), "[::1", "a.b.123", "host:1:2"))
            assertFalse(isValidAddress(bad), bad)
        val a = botFrame("server_address", """{"game":"mc2","address":"play.example.com:25565","issuer":{"name":"a"}}""")
        assertEquals(a, Envelope.decode(a).encode())
        assertTrue(Envelope.decode(botFrame("server_address", """{"game":"mc2","issuer":{"name":"a"}}""")).message is Message.ServerAddressMsg)
        assertFailsWith<DecodeException> { Envelope.decode(a.replace("play.example.com", "bad host")) }
        val st = botFrame("server_status", """{"game":"mc2","state":"running","address":"a.b:1"}""")
        assertEquals(st, Envelope.decode(st).encode())
        assertFailsWith<DecodeException> { Envelope.decode(st.replace("a.b:1", "a b")) }
    }

    @Test
    fun serverStatusIgnoresUnknownOptionalFieldsOthersStayStrict() {
        val st = botFrame("server_status", """{"game":"mc2","state":"running","future_field":{"x":1},"address":"a.b"}""")
        val m = (Envelope.decode(st).message as Message.ServerStatusMsg).body
        assertEquals("a.b", m.address?.value)
        assertFailsWith<DecodeException> { Envelope.decode(botFrame("server_status", """{"game":"mc2","state":"running","address":"a b","future_field":1}""")) }
        assertFailsWith<DecodeException> { Envelope.decode(botFrame("server_control", """{"game":"mc2","action":"start","future_field":1}""")) }
    }
}
