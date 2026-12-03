package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import net.polarsystems.polarbridge.core.net.Backoff;
import net.polarsystems.polarbridge.core.store.PlayerStore;
import net.polarsystems.polarbridge.core.store.PlayerStore.Sanction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SupportTest {
    @TempDir
    Path dir;

    private Path token(String content, String perms) throws Exception {
        Path p = dir.resolve("polarmanager.token");
        Files.deleteIfExists(p);
        Files.writeString(p, content);
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString(perms));
        return p;
    }

    @Test
    void tokenFileMustBeOwnerOnlyAndValid() throws Exception {
        String good = "0123456789abcdef".repeat(4);
        assertEquals(good, TokenFile.read(token(good + "\n", "rw-------")));
        assertEquals(good, TokenFile.read(token(good, "r--------")));
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> TokenFile.read(token(good, "rw-r--r--")));
        assertFalse(e.getMessage().contains(good), "the error shows the token");
        assertThrows(IllegalStateException.class, () -> TokenFile.read(token("short", "rw-------")));
        assertThrows(IllegalStateException.class, () -> TokenFile.read(token(good + " x", "rw-------")));
        assertThrows(IllegalStateException.class, () -> TokenFile.read(dir.resolve("missing")));
        Path link = dir.resolve("link.token");
        Files.createSymbolicLink(link, token(good, "rw-------"));
        assertThrows(IllegalStateException.class, () -> TokenFile.read(link));
    }

    @Test
    void durations() {
        assertEquals(OptionalLong.of(1800), Durations.parse("30m"));
        assertEquals(OptionalLong.of(36 * 3600), Durations.parse("1d12h"));
        assertEquals(OptionalLong.of(7 * 86400), Durations.parse("1W"));
        for (String bad : new String[] {"", "m", "10", "5x", "1h 2m", "0m", "h1"}) {
            assertTrue(Durations.parse(bad).isEmpty(), bad);
        }
        assertEquals("1d 2h", Durations.format(86400 + 7200 + 59));
        assertEquals("45m", Durations.format(2700));
        assertEquals("0s", Durations.format(0));
    }

    @Test
    void backoffDoublesWithJitterAndResets() {
        Backoff b = new Backoff(Duration.ofSeconds(1), Duration.ofSeconds(8));
        long[] bases = {1000, 2000, 4000, 8000, 8000};
        for (long base : bases) {
            long ms = b.next().toMillis();
            assertTrue(ms >= base * 0.8 - 1 && ms <= base * 1.2 + 1, base + " -> " + ms);
        }
        b.penalize(Duration.ofMinutes(5));
        assertTrue(b.next().toMillis() >= 240_000);
        b.reset();
        assertTrue(b.next().toMillis() <= 1200);
    }

    @Test
    void storeKeepsSanctionsAcrossReloadsAndExpiresThem() throws Exception {
        UUID u = UUID.randomUUID();
        Path file = dir.resolve("players.json");
        PlayerStore s = new PlayerStore(file);
        s.load();
        s.ban(u, new Sanction(0, "griefing", "Mod"));
        s.mute(u, new Sanction(1000, "spam", "Mod"));
        s.setRanks(u, List.of("admin"));
        PlayerStore again = new PlayerStore(file);
        again.load();
        assertEquals("griefing", again.ban(u, 5000).orElseThrow().reason());
        assertTrue(again.mute(u, 999).isPresent());
        assertTrue(again.mute(u, 1000).isEmpty(), "expired mute");
        assertEquals(List.of("admin"), again.ranks(u));
        assertFalse(again.verified(u));
        again.setVerified(u, true);
        PlayerStore third = new PlayerStore(file);
        third.load();
        assertTrue(third.verified(u), "kept across restarts");
        assertTrue(again.unban(u));
        assertFalse(again.unban(u));
        again.setRanks(u, List.of());
        assertTrue(again.ranks(u).isEmpty());
        Files.writeString(file, "{broken");
        PlayerStore broken = new PlayerStore(file);
        broken.load();
        assertTrue(broken.ban(u, 0).isEmpty());
        assertTrue(Files.exists(dir.resolve("players.json.broken")));
    }

    @Test
    void onlyLoopbackManagers() {
        assertTrue(Hosts.isLoopback("127.0.0.1"));
        assertTrue(Hosts.isLoopback("localhost"));
        assertFalse(Hosts.isLoopback("vpn.polarsystems.net"));
        assertFalse(Hosts.isLoopback(null));
    }
}
