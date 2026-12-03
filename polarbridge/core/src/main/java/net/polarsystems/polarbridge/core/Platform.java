package net.polarsystems.polarbridge.core;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** What a platform adapter provides; the core does everything else. Scheduling methods run on the game's main/global thread. */
public interface Platform {
    record Person(UUID id, String name) {}

    interface Task {
        void cancel();
    }

    /** Who ran a command; {@code id} is null for the console. */
    interface Sender {
        String name();

        UUID id();

        void send(Msg msg);
    }

    interface Config {
        String string(String path, String def);

        boolean bool(String path, boolean def);

        List<String> strings(String path);
    }

    /** "bukkit", "velocity", "fabric", "neoforge"; goes into the hello's software string. */
    String name();

    /** The adapter's own version. */
    String version();

    Logger log();

    /** Holds players.json and polarmanager.token. */
    Path dataDir();

    Config config();

    void reloadConfig();

    void sync(Runnable r);

    Task syncLater(Runnable r, long millis);

    Task syncRepeat(Runnable r, long delayMillis, long periodMillis);

    Collection<Person> online();

    int maxPlayers();

    /** Ticks per second over 1, 5 and 15 minutes (fewer values are fine); null when the platform has none (a proxy). */
    default double[] tps() { return null; }

    /** The game's own version (for example 1.21.4); null when unknown. */
    default String gameVersion() { return null; }

    /** A player by online name, UUID string or cached name; empty if unknown. */
    Optional<Person> find(String arg);

    void send(UUID id, Msg msg);

    void kick(UUID id, Msg reason);

    void broadcast(Msg msg);

    boolean has(UUID id, String permission);

    /** Replaces the permission nodes granted from Discord ranks; empty clears them. */
    void setPermissions(UUID id, Collection<String> nodes);

    /** Removes every operator and returns their names; platforms without operators return nothing. */
    default List<String> deopAll() {
        return List.of();
    }

    /** Runs a console command, feeding its output lines to {@code out}; false if the command is unknown. */
    boolean console(String command, Consumer<String> out);
}
