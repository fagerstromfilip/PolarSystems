package net.polarsystems.polarbridge.core.proto;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The Polar protocol, version 1, as PolarCraft speaks it. The Rust crate {@code polar-proto} is
 * the reference; {@code kt/polar-proto/schema/polar-protocol-v1.json} its schema. Every
 * frame is one JSON envelope {@code {"v":1,"id":..,"type":..,"from":..,"data":{..}}} of at most
 * 64 KiB. The shared fixtures ({@code src/test/resources/protocol-fixtures.json}) are decoded by
 * both sides' tests.
 */
public final class Protocol {
    public static final int VERSION = 1;
    public static final int MAX_FRAME_BYTES = 64 * 1024;
    public static final String MANAGER = "polarmanager";
    public static final int MAX_CHAT_CHARS = 2000;
    public static final int MAX_REASON_CHARS = 512;
    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_EVENT_CHARS = 256;
    public static final int MAX_CONSOLE_OUTPUT_CHARS = 8192;
    public static final long MAX_DURATION_SECS = 10L * 365 * 24 * 3600;

    public static final Set<String> TYPES = Set.of(
            "hello", "welcome", "error", "ping", "pong", "chat", "scan_report", "player_join",
            "player_leave", "moderation", "moderation_result", "link_request", "link_code",
            "link_confirm", "link_result", "unlink", "ranks_update", "server_control",
            "server_status", "console_command", "console_output");

    private static final Pattern MSG_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern CLIENT_NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern MC_UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private Protocol() {}

    /** A frame that could not be decoded; the message never echoes values. */
    public static final class ProtocolException extends Exception {
        public ProtocolException(String message) {
            super(message);
        }
    }

    /** One frame. {@code data} is the message body for {@code type}. */
    public record Envelope(String id, String from, String type, JsonObject data) {
        public String encode() {
            JsonObject o = new JsonObject();
            o.addProperty("v", VERSION);
            o.addProperty("id", id);
            o.addProperty("type", type);
            o.addProperty("from", from);
            o.add("data", data);
            String text = GSON.toJson(o);
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_FRAME_BYTES) {
                throw new IllegalArgumentException("frame too large");
            }
            return text;
        }

        /** Decodes one frame: size, then version, then the envelope's fields. */
        public static Envelope decode(String text) throws ProtocolException {
            if (text.getBytes(StandardCharsets.UTF_8).length > MAX_FRAME_BYTES) {
                throw new ProtocolException("frame too large");
            }
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(text);
            } catch (JsonParseException e) {
                throw new ProtocolException("malformed JSON");
            }
            if (!parsed.isJsonObject()) {
                throw new ProtocolException("not a JSON object");
            }
            JsonObject o = parsed.getAsJsonObject();
            JsonElement v = o.get("v");
            if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()
                    || v.getAsDouble() != VERSION) {
                throw new ProtocolException("unsupported protocol version");
            }
            if (o.size() != 5) {
                throw new ProtocolException("unexpected envelope fields");
            }
            String id = string(o, "id").orElseThrow(() -> new ProtocolException("missing id"));
            String from = string(o, "from").orElseThrow(() -> new ProtocolException("missing from"));
            String type = string(o, "type").orElseThrow(() -> new ProtocolException("missing type"));
            if (!MSG_ID.matcher(id).matches() || !CLIENT_NAME.matcher(from).matches()) {
                throw new ProtocolException("invalid id or from");
            }
            if (!TYPES.contains(type)) {
                throw new ProtocolException("unknown message type");
            }
            JsonElement data = o.get("data");
            if (data == null || !data.isJsonObject()) {
                throw new ProtocolException("data must be an object");
            }
            return new Envelope(id, from, type, data.getAsJsonObject());
        }
    }

    // --- field helpers ---------------------------------------------------------------------

    public static Optional<String> string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            return Optional.empty();
        }
        return Optional.of(e.getAsString());
    }

    public static Optional<Long> number(JsonObject o, String key) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            return Optional.empty();
        }
        return Optional.of(e.getAsLong());
    }

    public static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && e.getAsBoolean();
    }

    public static Optional<JsonObject> object(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? Optional.of(e.getAsJsonObject()) : Optional.empty();
    }

    /** The Minecraft account in an identity object, if it names one. */
    public static Optional<UUID> minecraft(JsonObject identity) {
        return string(identity, "minecraft")
                .filter(s -> MC_UUID.matcher(s).matches())
                .map(UUID::fromString);
    }

    /** Cuts to {@code max} code points and replaces control characters (except LF/TAB if
     * {@code keepLines}) with spaces, the way {@code Text::lossy} does. */
    public static String clean(String s, int max, boolean keepLines) {
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < s.length() && count < max; ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean control = Character.isISOControl(cp);
            if (control && !(keepLines && (cp == '\n' || cp == '\t'))) {
                cp = ' ';
            }
            out.appendCodePoint(cp);
            count++;
        }
        return out.toString();
    }

    /** A display name: one line, 1..64 characters. */
    public static String name(String s) {
        String n = clean(s, MAX_NAME_CHARS, false);
        return n.isEmpty() ? "?" : n;
    }

    // --- builders (bodies of what PolarCraft sends) -----------------------------------------

    public static JsonObject identity(UUID minecraft) {
        JsonObject o = new JsonObject();
        o.addProperty("minecraft", minecraft.toString());
        return o;
    }

    public static JsonObject hello(String token, List<String> capabilities, String software) {
        JsonObject d = new JsonObject();
        d.addProperty("kind", "polarcraft");
        d.addProperty("token", token);
        JsonArray caps = new JsonArray();
        capabilities.forEach(caps::add);
        d.add("capabilities", caps);
        d.addProperty("software", software);
        return d;
    }

    public static JsonObject ts(long ts) {
        JsonObject d = new JsonObject();
        d.addProperty("ts", ts);
        return d;
    }

    public static JsonObject chat(String game, UUID author, String authorName, String text) {
        JsonObject d = new JsonObject();
        d.addProperty("origin", "minecraft");
        d.addProperty("game", game);
        d.add("author", identity(author));
        d.addProperty("author_name", name(authorName));
        d.addProperty("text", clean(text, MAX_CHAT_CHARS, true));
        return d;
    }

    public static JsonObject presence(String game, UUID player, String name) {
        JsonObject d = new JsonObject();
        d.addProperty("game", game);
        d.add("player", identity(player));
        d.addProperty("name", name(name));
        return d;
    }

    /** A {@code game_event}; {@code player} and {@code name} may be null. The kind is cut to [a-z0-9_]{1,32}. */
    public static JsonObject gameEvent(String game, String kind, UUID player, String name, String text) {
        JsonObject d = new JsonObject();
        d.addProperty("game", game);
        String k = kind.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        d.addProperty("kind", k.isEmpty() ? "event" : k.substring(0, Math.min(32, k.length())));
        if (player != null) {
            d.add("player", identity(player));
        }
        if (name != null) {
            d.addProperty("name", name(name));
        }
        d.addProperty("text", clean(text, MAX_EVENT_CHARS, false));
        return d;
    }

    /**
     * A moderation action taken here. {@code issuer} is null for the console. Durations are
     * clamped to the protocol's range; ban/kick/warn/unban/unmute take none.
     */
    public static JsonObject moderation(String action, UUID target, String reason, Long durationSecs,
                                        String issuerName, UUID issuer, String game) {
        JsonObject d = new JsonObject();
        d.addProperty("action", action);
        d.add("target", identity(target));
        d.addProperty("reason", clean(reason, MAX_REASON_CHARS, false));
        if (durationSecs != null && (action.equals("tempban") || action.equals("mute"))) {
            d.addProperty("duration_secs", Math.max(1, Math.min(MAX_DURATION_SECS, durationSecs)));
        }
        JsonObject is = new JsonObject();
        is.addProperty("name", name(issuerName));
        if (issuer != null) {
            is.add("identity", identity(issuer));
        }
        d.add("issuer", is);
        d.addProperty("origin", "minecraft");
        d.addProperty("game", game);
        return d;
    }

    public static JsonObject linkRequest(String game, UUID player, String name) {
        return presence(game, player, name);
    }

    public static JsonObject unlink(UUID player) {
        JsonObject d = new JsonObject();
        d.add("account", identity(player));
        return d;
    }

    public static JsonObject serverStatus(String game, String state, int players, int maxPlayers) {
        JsonObject d = new JsonObject();
        d.addProperty("game", game);
        d.addProperty("state", state);
        d.addProperty("players", players);
        d.addProperty("max_players", maxPlayers);
        return d;
    }

    /** The heartbeat with what the Discord status embed shows; every extra is left out when null. */
    public static JsonObject serverStatus(String game, String state, int players, int maxPlayers, double[] tps, long uptimeSecs, String version, List<String> names) {
        JsonObject d = serverStatus(game, state, players, maxPlayers);
        String[] keys = {"tps1", "tps5", "tps15"};
        for (int i = 0; tps != null && i < Math.min(tps.length, 3); i++) {
            if (!Double.isNaN(tps[i]) && !Double.isInfinite(tps[i])) {
                d.addProperty(keys[i], Math.round(Math.min(tps[i], 20.0) * 100.0) / 100.0);
            }
        }
        if (uptimeSecs > 0) {
            d.addProperty("uptime_secs", uptimeSecs);
        }
        String v = version == null ? "" : clean(version, 32, false);
        if (!v.isEmpty()) {
            d.addProperty("version", v);
        }
        JsonArray arr = new JsonArray();
        for (String n : names.subList(0, Math.min(names.size(), 50))) {
            arr.add(clean(n, MAX_NAME_CHARS, false));
        }
        if (arr.size() > 0) {
            d.add("player_names", arr); // like every extra: absent, not empty (a 0.7.x manager refuses fields it doesn't know)
        }
        return d;
    }

    public static JsonObject consoleOutput(String game, String refId, String output) {
        JsonObject d = new JsonObject();
        d.addProperty("game", game);
        d.addProperty("ref_id", refId);
        d.add("output", new JsonPrimitive(clean(output, MAX_CONSOLE_OUTPUT_CHARS, true)));
        return d;
    }
}
