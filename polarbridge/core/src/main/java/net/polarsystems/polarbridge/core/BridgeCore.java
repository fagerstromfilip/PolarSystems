package net.polarsystems.polarbridge.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.polarsystems.polarbridge.core.Msg.Color;
import net.polarsystems.polarbridge.core.Platform.Person;
import net.polarsystems.polarbridge.core.net.ManagerClient;
import net.polarsystems.polarbridge.core.proto.Protocol;
import net.polarsystems.polarbridge.core.proto.Protocol.Envelope;
import net.polarsystems.polarbridge.core.store.PlayerStore;
import net.polarsystems.polarbridge.core.store.PlayerStore.Sanction;

/**
 * PolarBridge's platform-neutral logic: connects a game server to PolarManager. Chat both ways,
 * joins and leaves, {@code /link}, moderation that follows a person across Discord, Minecraft and
 * Stormworks (enforced at login from {@code players.json}), Discord ranks as permissions, a status
 * heartbeat and a console host. An adapter feeds it events and implements {@link Platform}.
 */
public final class BridgeCore implements ManagerClient.Handler {
    private static final List<String> CAPABILITIES = List.of(
            "chat", "presence", "moderate", "link_request", "server_status", "console_host");

    private final Platform p;
    private final Commands commands;
    private ManagerClient client;
    private PlayerStore store;
    private Platform.Task statusTask;
    private Platform.Task opTask;
    private volatile boolean enabled;
    private static final String RUNNING = "running.flag";
    private boolean crashed;
    private boolean startReported;
    /** The game id from PolarManager's welcome; null until connected once. */
    private volatile String game;
    /** Ids of our own link requests → the player who asked. */
    private final Map<String, UUID> pendingLinks = new ConcurrentHashMap<>();

    public BridgeCore(Platform platform) {
        this.p = platform;
        this.commands = new Commands(this, platform);
    }

    public void start() {
        enabled = true;
        store = new PlayerStore(p.dataDir().resolve("players.json"));
        try {
            store.load();
        } catch (IOException e) {
            p.log().severe("cannot read players.json: " + e.getMessage());
        }
        crashed = Files.exists(p.dataDir().resolve(RUNNING));
        try {
            Files.writeString(p.dataDir().resolve(RUNNING), "");
        } catch (IOException e) {
            p.log().warning("cannot write " + RUNNING + ": " + e.getMessage());
        }
        connect();
        statusTask = p.syncRepeat(() -> sendStatus("running"), 10_000, 30_000);
        sweepOps();
        opTask = p.syncRepeat(this::sweepOps, 5_000, 5_000);
    }

    private boolean allowOp() {
        return p.config().bool("allow_op", false);
    }

    /** True if {@code command} would make an operator and this server has no operators ({@code allow_op: false}). */
    public boolean opBlocked(String command) {
        if (!allowOp() && Ops.isOpCommand(command)) {
            p.log().warning("blocked: " + command.strip());
            return true;
        }
        return false;
    }

    /** No operators unless {@code allow_op: true}: whoever holds the status is demoted and it is logged. */
    private void sweepOps() {
        if (!allowOp()) {
            p.deopAll().forEach(n -> p.log().warning("operator status removed from " + n + " (allow_op is false)"));
        }
    }

    public void stop() {
        enabled = false;
        if (statusTask != null) {
            statusTask.cancel();
        }
        if (opTask != null) {
            opTask.cancel();
        }
        if (client != null) {
            event("server_stop", null, null, "");
            sendStatus("stopping");
            client.stop();
            client = null;
        }
        p.online().forEach(pl -> p.setPermissions(pl.id(), List.of()));
        try {
            Files.deleteIfExists(p.dataDir().resolve(RUNNING)); // a clean stop; if it is still there at the next start, we crashed
        } catch (IOException e) {
            p.log().warning("cannot remove " + RUNNING + ": " + e.getMessage());
        }
    }

    /** (Re)connects with the current config; {@code /polarcraft reload}. */
    public void reload() {
        connect();
    }

    private void connect() {
        if (client != null) {
            client.stop();
        }
        p.reloadConfig();
        String url = p.config().string("manager.url", "ws://127.0.0.1:8080/v1/ws");
        String name = p.config().string("manager.client", "mc1");
        URI uri = URI.create(url);
        if (!"ws".equals(uri.getScheme()) || !Hosts.isLoopback(uri.getHost())) {
            p.log().severe("manager.url must be ws:// on 127.0.0.1/localhost (PolarManager is loopback only); not connecting");
            client = null;
            return;
        }
        client = new ManagerClient(uri, name,
                () -> TokenFile.read(p.dataDir().resolve("polarmanager.token")),
                CAPABILITIES, "polarbridge-" + p.name() + "/" + p.version(), this, p.log());
        client.start();
    }

    // --- used by Commands and the adapters ---------------------------------------------------

    public PlayerStore store() {
        return store;
    }

    public String game() {
        return game;
    }

    public String status() {
        return client == null ? "not configured" : client.status();
    }

    public boolean connected() {
        return client != null && client.isReady() && game != null;
    }

    /** Sends to PolarManager; {@code keep}: hold it for the next connection if offline. */
    public void send(String type, JsonObject data, boolean keep) {
        if (client != null) {
            client.send(type, data, keep);
        }
    }

    public void requestLink(UUID id, String name) {
        String ref = client.send("link_request", Protocol.linkRequest(game, id, name), false);
        pendingLinks.put(ref, id);
    }

    public void command(Platform.Sender sender, String name, String[] args) {
        commands.run(sender, name, args);
    }

    public static Msg banMessage(Sanction s, long nowSecs) {
        String until = s.untilEpochSecs() == 0 ? "" : " for " + Durations.format(s.untilEpochSecs() - nowSecs);
        return Msg.of("You are banned" + until + " by " + s.by() + ": " + s.reason(), Color.RED);
    }

    public void notifyStaff(Msg message) {
        for (Person pl : p.online()) {
            if (p.has(pl.id(), Commands.MODERATE)) {
                p.send(pl.id(), message);
            }
        }
        p.log().info(message.plain());
    }

    // --- events from the adapter (any thread) ------------------------------------------------

    /** Bans from anywhere hold at login, from players.json, even while PolarManager is down. */
    public Optional<Msg> loginDenied(UUID id) {
        long now = Instant.now().getEpochSecond();
        return store.ban(id, now).map(s -> banMessage(s, now));
    }

    /** The warning for a server on a non-stable channel (its name ends in -staging, -nightly or -rawhide, as {@code polarmanager server create --channel} names it); empty for stable. */
    public static Optional<String> channelWarning(String serverName) {
        if (serverName == null) return Optional.empty();
        for (String ch : List.of("staging", "nightly", "rawhide")) {
            if (serverName.endsWith("-" + ch)) {
                return Optional.of("This is a " + ch.toUpperCase(java.util.Locale.ROOT) + " test server: it is not stable, things may break and data may be reset.");
            }
        }
        return Optional.empty();
    }

    public void joined(UUID id, String name) {
        sweepOps();
        applyRanks(id);
        channelWarning(game != null ? game : p.config().string("manager.client", "mc1")).ifPresent(w -> p.send(id, Msg.of(w, Color.GOLD)));
        if (game != null && p.config().bool("chat.join_leave", true)) {
            // PolarManager answers with any ban or mute in force for the linked person.
            send("player_join", Protocol.presence(game, id, name), false);
        }
    }

    public void left(UUID id, String name) {
        p.setPermissions(id, List.of());
        if (game != null && p.config().bool("chat.join_leave", true)) {
            send("player_leave", Protocol.presence(game, id, name), false);
        }
    }

    /**
     * Reports something that happened as a {@code game_event} (death, advancement, command, ...); dropped while disconnected
     * or when {@code events.enabled} is off. {@code player} and {@code name} may be null.
     */
    public void event(String kind, UUID player, String name, String text) {
        if (game == null || !p.config().bool("events.enabled", true)) {
            return;
        }
        send("game_event", Protocol.gameEvent(game, kind, player, name, Events.plain(text)), false);
    }

    private long cmdSecond;
    private int cmdCount;

    /** A typed player command ({@code events.commands}); the denylist keeps passwords out and at most 5 a second per server go out. */
    public void playerCommand(UUID player, String name, String raw) {
        if (!p.config().bool("events.commands", true)) {
            return;
        }
        Events.command(raw).ifPresent(text -> {
            synchronized (this) {
                long sec = System.currentTimeMillis() / 1000;
                if (sec != cmdSecond) {
                    cmdSecond = sec;
                    cmdCount = 0;
                }
                if (++cmdCount > 5) {
                    return;
                }
            }
            event("command", player, name, text);
        });
    }

    /** Returns true if the chat message must be cancelled (muted); else relays it to Discord. */
    public boolean chat(UUID id, String name, String text) {
        long now = Instant.now().getEpochSecond();
        Optional<Sanction> mute = store.mute(id, now);
        if (mute.isPresent()) {
            long until = mute.get().untilEpochSecs();
            p.send(id, Msg.of("You are muted" + (until == 0 ? "" : " for " + Durations.format(until - now)) + ".", Color.RED));
            return true;
        }
        if (game != null && p.config().bool("chat.to_discord", true) && !text.isBlank()) {
            send("chat", Protocol.chat(game, id, name, text), false);
        }
        return false;
    }

    // --- ManagerClient.Handler (on the client's thread) --------------------------------------

    @Override
    public void onWelcome(JsonObject welcome) {
        game = Protocol.string(welcome, "game").orElse(null);
        if (game == null) {
            p.log().severe("PolarManager did not name a game for this client; check its config");
        }
        p.sync(() -> {
            // Tell the Discord side who is on right now.
            for (Person pl : p.online()) {
                send("player_join", Protocol.presence(game, pl.id(), pl.name()), false);
            }
            sendStatus("running");
            if (!startReported) {
                startReported = true;
                if (crashed) {
                    event("server_crash", null, null, "the previous run did not stop cleanly");
                }
                event("server_start", null, null, "");
            }
        });
    }

    @Override
    public void onDisconnected(String reason) {
        p.log().warning("PolarManager disconnected: " + reason + "; reconnecting");
    }

    @Override
    public void onMessage(Envelope env) {
        if (!enabled) {
            return;
        }
        if (env.type().equals("error") && Protocol.string(env.data(), "message").orElse("").contains("unknown field")) {
            plainStatus = true; // an older manager refuses the status extras: send the 4-field status from now on
        }
        p.sync(() -> {
            try {
                apply(env);
            } catch (RuntimeException e) {
                p.log().warning("could not apply " + env.type() + ": " + e);
            }
        });
    }

    private volatile boolean plainStatus;

    private void sendStatus(String state) {
        if (connected()) {
            var names = p.online().stream().map(Platform.Person::name).toList();
            long up = java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
            send("server_status", plainStatus ? Protocol.serverStatus(game, state, names.size(), p.maxPlayers())
                    : Protocol.serverStatus(game, state, names.size(), p.maxPlayers(), p.tps(), up, p.gameVersion(), names), false);
        }
    }

    // --- PolarManager → this server (main thread) --------------------------------------------

    private void apply(Envelope env) {
        JsonObject d = env.data();
        switch (env.type()) {
            case "chat" -> chat(d);
            case "moderation" -> moderation(d);
            case "moderation_result" -> {
                if (!Protocol.bool(d, "ok")) {
                    p.log().warning("PolarManager did not store a moderation action: "
                            + Protocol.string(d, "message").orElse("?"));
                }
            }
            case "link_code" -> linkCode(d);
            case "link_result" -> linkResult(d);
            case "ranks_update" -> Protocol.object(d, "identity").flatMap(Protocol::minecraft)
                    .ifPresent(uuid -> {
                        // The manager names the Discord account only for a linked person: that is the verified state.
                        store.setVerified(uuid, Protocol.object(d, "identity").flatMap(i -> Protocol.string(i, "discord")).isPresent());
                        store.setRanks(uuid, strings(d.get("ranks")));
                        if (p.online().stream().anyMatch(x -> x.id().equals(uuid))) {
                            applyRanks(uuid);
                        }
                    });
            case "console_command" -> console(env.id(), d);
            default -> { }
        }
    }

    private void chat(JsonObject d) {
        if (!p.config().bool("chat.from_discord", true)) {
            return;
        }
        String origin = Protocol.string(d, "origin").orElse("discord");
        String prefix = switch (origin) {
            case "stormworks" -> "[Stormworks] ";
            case "minecraft" -> "[Minecraft] ";
            default -> "[Discord] ";
        };
        Color color = origin.equals("stormworks") ? Color.GOLD : Color.BLUE;
        String name = Protocol.name(Protocol.string(d, "author_name").orElse("?"));
        String text = Protocol.clean(Protocol.string(d, "text").orElse(""), 512, false);
        p.broadcast(Msg.of(prefix, color).then(name, Color.WHITE).then(": " + text, Color.GRAY));
    }

    private void moderation(JsonObject d) {
        Optional<UUID> target = Protocol.object(d, "target").flatMap(Protocol::minecraft);
        if (target.isEmpty()) {
            return;
        }
        UUID uuid = target.get();
        String action = Protocol.string(d, "action").orElse("");
        String reason = Protocol.clean(Protocol.string(d, "reason").orElse(""), 256, false);
        String by = Protocol.object(d, "issuer").flatMap(i -> Protocol.string(i, "name")).orElse("staff");
        Optional<Long> duration = Protocol.number(d, "duration_secs");
        long now = Instant.now().getEpochSecond();
        Optional<Person> online = p.online().stream().filter(x -> x.id().equals(uuid)).findFirst();
        switch (action) {
            case "ban", "tempban" -> {
                long until = action.equals("tempban") ? now + duration.orElse(0L) : 0;
                Sanction s = new Sanction(until, reason, by);
                store.ban(uuid, s);
                online.ifPresent(o -> p.kick(uuid, banMessage(s, now)));
            }
            case "unban" -> store.unban(uuid);
            case "kick" -> online.ifPresent(o -> p.kick(uuid, Msg.of("Kicked by " + by + ": " + reason, Color.RED)));
            case "warn" -> online.ifPresent(o -> p.send(uuid, Msg.of("You were warned by " + by + ": " + reason, Color.RED)));
            case "mute" -> {
                long until = duration.map(s -> now + s).orElse(0L);
                store.mute(uuid, new Sanction(until, reason, by));
                online.ifPresent(o -> p.send(uuid, Msg.of("You are muted"
                        + (until == 0 ? "" : " for " + Durations.format(until - now)) + ": " + reason, Color.RED)));
            }
            case "unmute" -> {
                if (store.unmute(uuid)) {
                    online.ifPresent(o -> p.send(uuid, Msg.of("You can chat again.", Color.GREEN)));
                }
            }
            default -> { return; }
        }
        String who = online.map(Person::name).orElse(uuid.toString());
        notifyStaff(Msg.of("[PolarBridge] " + by + ": " + action + " " + who
                + (reason.isEmpty() ? "" : " (" + reason + ")"), Color.GRAY));
    }

    private void linkCode(JsonObject d) {
        String ref = Protocol.string(d, "ref_id").orElse("");
        UUID asked = pendingLinks.remove(ref);
        Optional<UUID> player = Protocol.object(d, "player").flatMap(Protocol::minecraft);
        String code = Protocol.string(d, "code").filter(c -> c.matches("\\d{10}")).orElse(null);
        if (code == null || player.isEmpty() || (asked != null && !asked.equals(player.get()))) {
            return;
        }
        long minutes = Math.max(1, Protocol.number(d, "expires_in_secs").orElse(300L) / 60);
        p.send(player.get(), Msg.of("Your link code is ", Color.GREEN)
                .thenCopy(code, Color.AQUA, "/verify code:" + code)
                .then(". In Discord, type /verify code:" + code + " within " + minutes
                        + " min (click the code to copy). Don't share it.", Color.GREEN));
    }

    private void linkResult(JsonObject d) {
        Optional<UUID> uuid = Protocol.object(d, "identity").flatMap(Protocol::minecraft);
        if (uuid.isPresent() && Protocol.bool(d, "ok")) {
            verified(uuid.get(), true);
            p.send(uuid.get(), Msg.of("Your Minecraft account is now linked to Discord.", Color.GREEN));
        }
    }

    private void console(String ref, JsonObject d) {
        String command = Protocol.string(d, "command").orElse("").strip();
        String issuer = Protocol.object(d, "issuer").flatMap(i -> Protocol.string(i, "name")).orElse("?");
        if (command.startsWith("/")) {
            command = command.substring(1);
        }
        p.log().info("console command from " + issuer + " (Discord): " + command);
        if (opBlocked(command)) {
            send("console_output", Protocol.consoleOutput(game, ref, "blocked: this server has no operators (use /polartool and ranks)"), false);
            return;
        }
        List<String> lines = new ArrayList<>();
        boolean known;
        try {
            known = p.console(command, lines::add);
        } catch (RuntimeException e) {
            lines.add("error: " + e.getClass().getSimpleName());
            known = true;
        }
        boolean found = known;
        // Some commands answer a tick later.
        p.syncLater(() -> {
            String out = lines.isEmpty() ? (found ? "(no output)" : "unknown command") : String.join("\n", lines);
            send("console_output", Protocol.consoleOutput(game, ref, out), false);
        }, 100);
    }

    /** Records whether [id] is linked to Discord and refreshes what the player may see (/verify or /unverify). */
    void verified(UUID id, boolean yes) {
        store.setVerified(id, yes);
        if (p.online().stream().anyMatch(x -> x.id().equals(id))) {
            applyRanks(id);
        }
    }

    /** Permissions of the player's Discord ranks ({@code ranks:} in the config), plus the one of /verify or /unverify. */
    private void applyRanks(UUID id) {
        List<String> nodes = new ArrayList<>();
        nodes.add(store.verified(id) ? Commands.UNVERIFY : Commands.VERIFY);
        for (String rank : store.ranks(id)) {
            for (String n : p.config().strings("ranks." + rank.toLowerCase())) {
                if (Ops.grantable(n)) {
                    nodes.add(n);
                } else {
                    p.log().warning("rank " + rank + ": permission " + n + " is not grantable and was ignored");
                }
            }
        }
        p.setPermissions(id, nodes);
    }

    private static List<String> strings(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e instanceof JsonArray arr) {
            for (JsonElement x : arr) {
                if (x.isJsonPrimitive() && x.getAsJsonPrimitive().isString()) {
                    out.add(x.getAsString());
                }
            }
        }
        return out;
    }
}
