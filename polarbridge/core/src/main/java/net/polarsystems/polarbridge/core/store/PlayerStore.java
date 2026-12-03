package net.polarsystems.polarbridge.core.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Bans, mutes and Discord ranks known on this server, kept in {@code players.json} in the plugin
 * folder so a ban holds at login even while PolarManager is unreachable. PolarManager stays the
 * source of truth: it sends the sanctions in force whenever a player joins. Expired entries are
 * dropped when read. Personal data: Minecraft UUIDs only; entries go when lifted or expired, and
 * ranks when a player has none left.
 */
public final class PlayerStore {
    /** {@code untilEpochSecs} 0 = until lifted. */
    public record Sanction(long untilEpochSecs, String reason, String by) {
        public boolean activeAt(long nowSecs) {
            return untilEpochSecs == 0 || nowSecs < untilEpochSecs;
        }
    }

    private static final class Data {
        Map<String, Sanction> bans = new HashMap<>();
        Map<String, Sanction> mutes = new HashMap<>();
        Map<String, List<String>> ranks = new HashMap<>();
        /** Players whose Minecraft account is linked to Discord (decides /verify or /unverify). */
        java.util.Set<String> verified = new java.util.HashSet<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;
    private Data data = new Data();

    public PlayerStore(Path file) {
        this.file = file;
    }

    /** Loads the file; a missing file is an empty store, a broken one is moved aside. */
    public synchronized void load() throws IOException {
        if (!Files.exists(file)) {
            data = new Data();
            return;
        }
        try {
            Data loaded = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Data.class);
            data = loaded == null ? new Data() : loaded;
            if (data.bans == null) data.bans = new HashMap<>();
            if (data.mutes == null) data.mutes = new HashMap<>();
            if (data.ranks == null) data.ranks = new HashMap<>();
            if (data.verified == null) data.verified = new java.util.HashSet<>();
        } catch (JsonParseException e) {
            Files.move(file, file.resolveSibling(file.getFileName() + ".broken"),
                    StandardCopyOption.REPLACE_EXISTING);
            data = new Data();
        }
    }

    private void save() {
        try {
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(data), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + file, e);
        }
    }

    public synchronized void ban(UUID player, Sanction s) {
        data.bans.put(player.toString(), s);
        save();
    }

    public synchronized boolean unban(UUID player) {
        boolean had = data.bans.remove(player.toString()) != null;
        if (had) save();
        return had;
    }

    public synchronized Optional<Sanction> ban(UUID player, long nowSecs) {
        return active(data.bans, player, nowSecs);
    }

    public synchronized void mute(UUID player, Sanction s) {
        data.mutes.put(player.toString(), s);
        save();
    }

    public synchronized boolean unmute(UUID player) {
        boolean had = data.mutes.remove(player.toString()) != null;
        if (had) save();
        return had;
    }

    public synchronized Optional<Sanction> mute(UUID player, long nowSecs) {
        return active(data.mutes, player, nowSecs);
    }

    private Optional<Sanction> active(Map<String, Sanction> map, UUID player, long nowSecs) {
        Sanction s = map.get(player.toString());
        if (s == null) return Optional.empty();
        if (s.activeAt(nowSecs)) return Optional.of(s);
        map.remove(player.toString());
        save();
        return Optional.empty();
    }

    public synchronized void setRanks(UUID player, List<String> ranks) {
        if (ranks.isEmpty()) {
            data.ranks.remove(player.toString());
        } else {
            data.ranks.put(player.toString(), List.copyOf(ranks));
        }
        save();
    }

    public synchronized void setVerified(UUID player, boolean verified) {
        if (verified ? data.verified.add(player.toString()) : data.verified.remove(player.toString())) {
            save();
        }
    }

    public synchronized boolean verified(UUID player) {
        return data.verified.contains(player.toString());
    }

    public synchronized List<String> ranks(UUID player) {
        return new ArrayList<>(data.ranks.getOrDefault(player.toString(), List.of()));
    }
}
