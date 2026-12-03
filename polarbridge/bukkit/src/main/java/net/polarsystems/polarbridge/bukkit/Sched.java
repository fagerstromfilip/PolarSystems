package net.polarsystems.polarbridge.bukkit;

import net.polarsystems.polarbridge.core.Platform.Task;
import org.bukkit.entity.Player;

/** Scheduling differs between Bukkit and Folia; everything else in the adapter is shared. */
interface Sched {
    void sync(Runnable r);

    Task later(Runnable r, long millis);

    Task repeat(Runnable r, long delayMillis, long periodMillis);

    /** Runs {@code r} where it may touch the player (the player's region on Folia). */
    void entity(Player p, Runnable r);
}
