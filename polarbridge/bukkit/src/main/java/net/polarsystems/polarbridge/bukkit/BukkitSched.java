package net.polarsystems.polarbridge.bukkit;

import net.polarsystems.polarbridge.core.Platform.Task;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

final class BukkitSched implements Sched {
    private final Plugin plugin;

    BukkitSched(Plugin plugin) {
        this.plugin = plugin;
    }

    private static long ticks(long millis) {
        return Math.max(1, millis / 50);
    }

    @Override
    public void sync(Runnable r) {
        Bukkit.getScheduler().runTask(plugin, r);
    }

    @Override
    public Task later(Runnable r, long millis) {
        BukkitTask t = Bukkit.getScheduler().runTaskLater(plugin, r, ticks(millis));
        return t::cancel;
    }

    @Override
    public Task repeat(Runnable r, long delayMillis, long periodMillis) {
        BukkitTask t = Bukkit.getScheduler().runTaskTimer(plugin, r, ticks(delayMillis), ticks(periodMillis));
        return t::cancel;
    }

    @Override
    public void entity(Player p, Runnable r) {
        if (Bukkit.isPrimaryThread()) {
            r.run();
        } else {
            sync(r);
        }
    }
}
