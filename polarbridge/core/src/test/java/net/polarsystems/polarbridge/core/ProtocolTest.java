package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.polarsystems.polarbridge.core.proto.Protocol;
import net.polarsystems.polarbridge.core.proto.Protocol.Envelope;
import net.polarsystems.polarbridge.core.proto.Protocol.ProtocolException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PolarCraft's frames against the fixtures that kt/polar-proto decodes strictly. */
class ProtocolTest {
    static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    static final UUID ADMIN = UUID.fromString("11111111-2222-4333-8444-555555555555");
    static JsonObject fixtures;

    @BeforeAll
    static void load() throws Exception {
        fixtures = JsonParser.parseString(Files.readString(Path.of(System.getProperty("polarbridge.fixtures"))))
                .getAsJsonObject();
    }

    private static void same(String fixture, String id, String type, JsonObject data) {
        String encoded = new Envelope(id, "mc1", type, data).encode();
        assertEquals(fixtures.get(fixture), JsonParser.parseString(encoded), fixture);
    }

    @Test
    void richStatusCarriesTpsUptimeVersionAndNames() {
        var d = Protocol.serverStatus("mc1", "running", 2, 20, new double[] {19.987, 25.0}, 90, "1.21.4", List.of("Alex", "Steve"));
        org.junit.jupiter.api.Assertions.assertEquals(19.99, d.get("tps1").getAsDouble());
        org.junit.jupiter.api.Assertions.assertEquals(20.0, d.get("tps5").getAsDouble(), "capped at 20");
        org.junit.jupiter.api.Assertions.assertFalse(d.has("tps15"));
        org.junit.jupiter.api.Assertions.assertEquals(90, d.get("uptime_secs").getAsLong());
        org.junit.jupiter.api.Assertions.assertEquals("1.21.4", d.get("version").getAsString());
        org.junit.jupiter.api.Assertions.assertEquals(2, d.getAsJsonArray("player_names").size());
        var bare = Protocol.serverStatus("sw", "running", 0, 8, null, 5, null, List.of());
        org.junit.jupiter.api.Assertions.assertFalse(bare.has("tps1") || bare.has("version"));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("game", "state", "players", "max_players", "uptime_secs"), bare.keySet(), "only what there is");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("game", "state", "players", "max_players"), Protocol.serverStatus("sw", "running", 0, 8, null, 0, null, List.of()).keySet());
    }

    @Test
    void outgoingFramesMatchTheFixtures() {
        same("hello", "h1", "hello", Protocol.hello("0123456789abcdef".repeat(4),
                List.of("chat", "presence", "moderate", "link_request", "server_status", "console_host"),
                "polarcraft/0.4.0"));
        same("pong", "c3", "pong", Protocol.ts(1700000000000L));
        same("chat_out", "c4", "chat", Protocol.chat("mc1", NOTCH, "Notch", "hello world"));
        same("join", "c6", "player_join", Protocol.presence("mc1", NOTCH, "Notch"));
        same("leave", "c7", "player_leave", Protocol.presence("mc1", NOTCH, "Notch"));
        same("tempban_out", "c8", "moderation",
                Protocol.moderation("tempban", NOTCH, "griefing", 3600L, "Admin", ADMIN, "mc1"));
        same("kick_out_console", "c9", "moderation",
                Protocol.moderation("kick", NOTCH, "No reason given", 60L, "Console", null, "mc1"));
        same("link_request", "c13", "link_request", Protocol.linkRequest("mc1", NOTCH, "Notch"));
        same("unlink", "c16", "unlink", Protocol.unlink(NOTCH));
        same("status", "c18", "server_status", Protocol.serverStatus("mc1", "running", 3, 20));
        same("console_output", "c20", "console_output",
                Protocol.consoleOutput("mc1", "m19", "There are 3 of a max of 20 players online"));
    }

    @Test
    void everyFixtureDecodes() throws ProtocolException {
        for (String name : fixtures.keySet()) {
            Envelope env = Envelope.decode(fixtures.get(name).toString());
            assertTrue(Protocol.TYPES.contains(env.type()), name);
        }
        Envelope ban = Envelope.decode(fixtures.get("ban_in").toString());
        assertEquals(NOTCH, Protocol.object(ban.data(), "target").flatMap(Protocol::minecraft).orElseThrow());
        Envelope code = Envelope.decode(fixtures.get("link_code").toString());
        assertEquals("0123456789", Protocol.string(code.data(), "code").orElseThrow());
        Envelope welcome = Envelope.decode(fixtures.get("welcome").toString());
        assertEquals("mc1", Protocol.string(welcome.data(), "game").orElseThrow());
    }

    @Test
    void decodingIsStrictAboutTheEnvelope() {
        String ok = fixtures.get("ping").toString();
        assertThrows(ProtocolException.class, () -> Envelope.decode(ok.replace("\"v\":1", "\"v\":2")));
        assertThrows(ProtocolException.class, () -> Envelope.decode(ok.replace("\"ping\"", "\"teleport\"")));
        assertThrows(ProtocolException.class, () -> Envelope.decode(ok.replace("\"m2\"", "\"a b\"")));
        assertThrows(ProtocolException.class, () -> Envelope.decode(ok.replace("{\"v\"", "{\"x\":1,\"v\"")));
        assertThrows(ProtocolException.class, () -> Envelope.decode("[1]"));
        assertThrows(ProtocolException.class, () -> Envelope.decode("{"));
        assertThrows(ProtocolException.class, () -> Envelope.decode("x".repeat(Protocol.MAX_FRAME_BYTES + 1)));
    }

    @Test
    void textIsCleanedLikeTextLossy() {
        assertEquals("a b", Protocol.clean("a\u0007b", 10, false));
        assertEquals("a\nb", Protocol.clean("a\nb", 10, true));
        assertEquals("a b", Protocol.clean("a\nb", 10, false));
        assertEquals("äö", Protocol.clean("äöü", 2, false));
        assertEquals("😀", Protocol.clean("😀😀", 1, false));
        assertEquals("?", Protocol.name(""));
        assertEquals(64, Protocol.name("x".repeat(100)).length());
        // Durations of actions that take none are left out; long ones clamped.
        assertFalse(Protocol.moderation("ban", NOTCH, "r", 60L, "A", null, "mc1").has("duration_secs"));
        assertEquals(Protocol.MAX_DURATION_SECS, Protocol.moderation("mute", NOTCH, "r", Long.MAX_VALUE, "A", null, "mc1")
                .get("duration_secs").getAsLong());
    }
}
