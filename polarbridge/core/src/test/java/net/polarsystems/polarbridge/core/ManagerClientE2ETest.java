package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.polarsystems.polarbridge.core.net.ManagerClient;
import net.polarsystems.polarbridge.core.proto.Protocol;
import net.polarsystems.polarbridge.core.proto.Protocol.Envelope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PolarCraft's {@link ManagerClient} against the real (Kotlin) PolarManager jar
 * ({@code kt/polarmanager/build/libs/polarmanager.jar}, build it with {@code ./gradlew
 * :polarmanager:shadowJar}; skipped when it is missing): login, a link code round trip, a refused token, and reconnecting after
 * PolarManager restarts.
 */
class ManagerClientE2ETest {
    static final String TOKEN = "e2e-mc1-token-0123456789abcdefghijklmnopqrstuv";
    static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @TempDir
    Path dir;
    Process manager;
    ManagerClient client;

    record Event(String kind, Envelope env) {}

    final BlockingQueue<Event> events = new LinkedBlockingQueue<>();

    final ManagerClient.Handler handler = new ManagerClient.Handler() {
        @Override
        public void onWelcome(JsonObject welcome) {
            events.add(new Event("welcome", new Envelope("w", "polarmanager", "welcome", welcome)));
        }

        @Override
        public void onMessage(Envelope env) {
            events.add(new Event("message", env));
        }

        @Override
        public void onDisconnected(String reason) {
            events.add(new Event("disconnected", null));
        }
    };

    @AfterEach
    void stop() {
        if (client != null) client.stop();
        if (manager != null) manager.destroyForcibly();
    }

    static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    Process startManager(int port) throws Exception {
        String bin = System.getProperty("polarcraft.manager", "");
        Assumptions.assumeTrue(!bin.isEmpty() && Files.isRegularFile(Path.of(bin)),
                "build the PolarManager jar first: ./gradlew :polarmanager:shadowJar");
        Path config = dir.resolve("config.toml");
        Files.writeString(config, """
                [server]
                bind = "127.0.0.1:%d"
                heartbeat_secs = 5
                [database]
                path = "%s"
                [log]
                level = "warn"
                [[clients]]
                name = "mc1"
                kind = "polarcraft"
                game = "mc1"
                capabilities = ["chat", "presence", "moderate", "link_request", "server_status", "console_host"]
                token_credential = "client_mc1"
                [[games]]
                id = "mc1"
                kind = "minecraft"
                """.formatted(port, dir.resolve("pm.db").toString().replace("\\", "/")));
        ProcessBuilder pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", bin, "--config", config.toString()).redirectErrorStream(true)
                .redirectOutput(dir.resolve("manager.log").toFile());
        pb.environment().put("POLARMANAGER_CLIENT_MC1", TOKEN);
        pb.environment().remove("CREDENTIALS_DIRECTORY");
        Process p = pb.start();
        for (int i = 0; i < 100; i++) {
            try (Socket probe = new Socket("127.0.0.1", port)) {
                probe.setSoTimeout(100);
                return p;
            } catch (IOException notYet) {
                Thread.sleep(100);
            }
        }
        throw new AssertionError("PolarManager did not start: " + Files.readString(dir.resolve("manager.log")));
    }

    Event next(String kind) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Event e = events.poll(500, TimeUnit.MILLISECONDS);
            if (e != null && e.kind().equals(kind)) return e;
        }
        throw new AssertionError("no " + kind + " event");
    }

    ManagerClient client(int port, String token) {
        return new ManagerClient(URI.create("ws://127.0.0.1:" + port + "/v1/ws"), "mc1", () -> token,
                List.of("chat", "presence", "moderate", "link_request", "server_status", "console_host"),
                "polarcraft/test", handler, Logger.getLogger("e2e"));
    }

    @Test
    void logsInGetsALinkCodeAndReconnectsAfterARestart() throws Exception {
        int port = freePort();
        manager = startManager(port);
        client = client(port, TOKEN);
        client.start();
        Event welcome = next("welcome");
        assertEquals("mc1", Protocol.string(welcome.env().data(), "game").orElseThrow());
        assertTrue(client.isReady());

        String id = client.send("link_request", Protocol.linkRequest("mc1", NOTCH, "Notch"), false);
        Event code = next("message");
        assertEquals("link_code", code.env().type());
        assertEquals(id, Protocol.string(code.env().data(), "ref_id").orElseThrow());
        assertTrue(Protocol.string(code.env().data(), "code").orElseThrow().matches("\\d{10}"));

        // Kept while PolarManager is down, delivered after the reconnect.
        manager.destroy();
        manager.waitFor(10, TimeUnit.SECONDS);
        next("disconnected");
        client.send("link_request", Protocol.linkRequest("mc1", NOTCH, "Notch"), true);
        manager = startManager(port);
        next("welcome");
        Event again = next("message");
        assertEquals("link_code", again.env().type());
    }

    @Test
    void aRefusedTokenNeverGetsIn() throws Exception {
        int port = freePort();
        manager = startManager(port);
        client = client(port, "wrong-token-0123456789abcdefghijklmnopqrstuvwxyz");
        client.start();
        Event error = next("message");
        assertEquals("error", error.env().type());
        assertEquals("auth_failed", Protocol.string(error.env().data(), "code").orElseThrow());
        assertTrue(!client.isReady());
        assertTrue(client.status().contains("token refused"), client.status());
        assertTrue(!Files.readString(dir.resolve("manager.log")).contains("wrong-token"), "token logged");
    }
}
