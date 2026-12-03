package net.polarsystems.polarbridge.core.net;

import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.polarsystems.polarbridge.core.proto.Protocol;
import net.polarsystems.polarbridge.core.proto.Protocol.Envelope;
import net.polarsystems.polarbridge.core.proto.Protocol.ProtocolException;

/**
 * The WebSocket connection to PolarManager ({@code GET /v1/ws}): {@code hello} first, then
 * {@code welcome}; answers {@code ping}; reconnects with exponential backoff (1 s .. 60 s, with
 * jitter; 5 min after a refused token) and drops a connection that has been silent for three
 * heartbeats. No Bukkit in here, so it is tested on its own; {@link Handler} callbacks run on the
 * client's own thread.
 */
public final class ManagerClient {
    /** What the plugin does with the connection's events. */
    public interface Handler {
        void onWelcome(JsonObject welcome);

        void onMessage(Envelope envelope);

        void onDisconnected(String reason);
    }

    /** Messages kept for a reconnect while offline (moderation, link requests). */
    private static final int OUTBOX_CAP = 256;

    private final URI uri;
    private final String name;
    private final Supplier<String> token;
    private final List<String> capabilities;
    private final String software;
    private final Handler handler;
    private final Logger log;
    private final HttpClient http;
    private final ScheduledExecutorService timer;
    private final Backoff backoff = new Backoff(Duration.ofSeconds(1), Duration.ofSeconds(60));
    private final AtomicLong nextId = new AtomicLong(1);
    private final Deque<Envelope> outbox = new ArrayDeque<>();

    private final Object lock = new Object();
    private WebSocket socket;
    private boolean ready;
    private boolean stopped;
    private CompletableFuture<?> sendChain = CompletableFuture.completedFuture(null);
    private volatile long lastHeardMs;
    private volatile int heartbeatSecs = 30;
    private volatile String lastError = "not connected yet";
    /** The last login was refused; stays the reported reason until a login succeeds. */
    private volatile boolean tokenRefused;

    public ManagerClient(URI uri, String name, Supplier<String> token, List<String> capabilities,
                         String software, Handler handler, Logger log) {
        this.uri = uri;
        this.name = name;
        this.token = token;
        this.capabilities = List.copyOf(capabilities);
        this.software = software;
        this.handler = handler;
        this.log = log;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "PolarCraft-manager");
            t.setDaemon(true);
            return t;
        });
        this.http = HttpClient.newBuilder().executor(timer).connectTimeout(Duration.ofSeconds(10)).build();
    }

    public void start() {
        timer.execute(this::connect);
        timer.scheduleAtFixedRate(this::watchdog, 5, 5, TimeUnit.SECONDS);
    }

    public void stop() {
        WebSocket ws;
        synchronized (lock) {
            stopped = true;
            ready = false;
            ws = socket;
            socket = null;
        }
        if (ws != null) {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").orTimeout(2, TimeUnit.SECONDS)
                    .exceptionally(e -> null).join();
        }
        timer.shutdownNow();
    }

    public boolean isReady() {
        synchronized (lock) {
            return ready;
        }
    }

    public String status() {
        return isReady() ? "connected to " + uri : "disconnected (" + lastError + ")";
    }

    /**
     * Sends a message and returns its id. While disconnected it is kept for the next connection
     * if {@code keep} (oldest dropped beyond 256), otherwise dropped.
     */
    public String send(String type, JsonObject data, boolean keep) {
        Envelope env = new Envelope("c" + nextId.getAndIncrement(), name, type, data);
        synchronized (lock) {
            if (ready && socket != null) {
                write(socket, env);
            } else if (keep) {
                if (outbox.size() >= OUTBOX_CAP) {
                    outbox.pollFirst();
                }
                outbox.addLast(env);
            }
        }
        return env.id();
    }

    // Called with `lock` held: frames go out one at a time, in order (java.net.http allows
    // only one outstanding sendText).
    private void write(WebSocket ws, Envelope env) {
        String text;
        try {
            text = env.encode();
        } catch (IllegalArgumentException e) {
            log.warning("PolarManager: dropped an oversized " + env.type());
            return;
        }
        sendChain = sendChain.thenCompose(x -> ws.sendText(text, true)).exceptionally(e -> null);
    }

    private volatile boolean warnedUnknown;

    private void connect() {
        synchronized (lock) {
            if (stopped || socket != null) {
                return;
            }
        }
        String tok;
        try {
            tok = token.get();
        } catch (RuntimeException e) {
            lastError = e.getMessage();
            log.warning("PolarManager: " + e.getMessage() + "; retrying in 5 min");
            schedule(Duration.ofMinutes(5));
            return;
        }
        http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, new Listener(tok))
                .whenComplete((ws, err) -> {
                    if (err != null) {
                        lastError = "cannot reach " + uri;
                        retry();
                    }
                });
    }

    private void retry() {
        synchronized (lock) {
            if (stopped) {
                return;
            }
        }
        schedule(backoff.next());
    }

    private void schedule(Duration delay) {
        if (!timer.isShutdown()) {
            timer.schedule(this::connect, delay.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void watchdog() {
        WebSocket ws;
        synchronized (lock) {
            ws = socket;
        }
        if (ws != null && System.currentTimeMillis() - lastHeardMs > 3L * heartbeatSecs * 1000) {
            log.warning("PolarManager: silent for three heartbeats, reconnecting");
            ws.abort();
            closed(ws, "heartbeat timeout");
        }
    }

    private void closed(WebSocket ws, String reason) {
        boolean wasReady;
        synchronized (lock) {
            if (socket != ws) {
                return;
            }
            wasReady = ready;
            socket = null;
            ready = false;
            sendChain = CompletableFuture.completedFuture(null);
        }
        if (!tokenRefused) {
            lastError = reason;
        }
        if (wasReady) {
            handler.onDisconnected(reason);
        }
        retry();
    }

    private void handle(WebSocket ws, String text) {
        lastHeardMs = System.currentTimeMillis();
        Envelope env;
        try {
            env = Envelope.decode(text);
        } catch (ProtocolException e) {
            log.warning("PolarManager: undecodable frame (" + e.getMessage() + ")");
            return;
        }
        switch (env.type()) {
            case "welcome" -> {
                heartbeatSecs = Protocol.number(env.data(), "heartbeat_secs").map(Long::intValue)
                        .filter(s -> s > 0).orElse(30);
                synchronized (lock) {
                    if (socket != ws) {
                        return;
                    }
                    ready = true;
                    while (!outbox.isEmpty()) {
                        write(ws, outbox.pollFirst());
                    }
                }
                backoff.reset();
                tokenRefused = false;
                lastError = "";
                log.info("PolarManager: connected as " + name);
                handler.onWelcome(env.data());
            }
            case "ping" -> send("pong", Protocol.ts(Protocol.number(env.data(), "ts").orElse(0L)), false);
            case "pong" -> { }
            case "error" -> {
                String code = Protocol.string(env.data(), "code").orElse("?");
                String message = Protocol.string(env.data(), "message").orElse("");
                if (code.equals("auth_failed")) {
                    tokenRefused = true;
                    lastError = "token refused";
                    log.severe("PolarManager refused the token (polarmanager.token); retrying in 5 min");
                    backoff.penalize(Duration.ofMinutes(5));
                } else if (code.equals("unknown_type") && !warnedUnknown) {
                    warnedUnknown = true; // an older PolarManager without game_event answers each one; say it once
                    log.warning("PolarManager does not know a message type we sent (" + message + "); further ones are not logged");
                } else if (!code.equals("unknown_type")) {
                    log.warning("PolarManager error " + code + ": " + message);
                }
                handler.onMessage(env);
            }
            default -> handler.onMessage(env);
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final String helloToken;
        private final StringBuilder partial = new StringBuilder();

        Listener(String helloToken) {
            this.helloToken = helloToken;
        }

        @Override
        public void onOpen(WebSocket ws) {
            synchronized (lock) {
                if (stopped) {
                    ws.abort();
                    return;
                }
                socket = ws;
                ready = false;
                lastHeardMs = System.currentTimeMillis();
                write(ws, new Envelope("c" + nextId.getAndIncrement(), name, "hello",
                        Protocol.hello(helloToken, capabilities, software)));
            }
            ws.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            partial.append(data);
            if (partial.length() > Protocol.MAX_FRAME_BYTES) {
                partial.setLength(0);
                ws.abort();
                closed(ws, "oversized frame");
                return null;
            }
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                try {
                    handle(ws, text);
                } catch (RuntimeException e) {
                    log.log(Level.WARNING, "PolarManager: handling a message failed", e);
                }
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            closed(ws, "closed by PolarManager (" + statusCode + ")");
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            closed(ws, "connection error");
        }
    }
}
