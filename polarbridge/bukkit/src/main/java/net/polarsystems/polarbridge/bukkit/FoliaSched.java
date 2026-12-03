package net.polarsystems.polarbridge.bukkit;

import net.polarsystems.polarbridge.core.Platform.Task;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Folia: the global region for server-wide work, the player's own scheduler for player work. */
final class FoliaSched implements Sched {
    private final Plugin plugin;

    FoliaSched(Plugin plugin) {
        this.plugin = plugin;
    }

    private static long ticks(long millis) {
        return Math.max(1, millis / 50);
    }

    @Override
    public void sync(Runnable r) {
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> r.run());
    }

    @Override
    public Task later(Runnable r, long millis) {
        var t = Bukkit.getGlobalRegionScheduler().runDelayed(plugin, x -> r.run(), ticks(millis));
        return t::cancel;
    }

    @Override
    public Task repeat(Runnable r, long delayMillis, long periodMillis) {
        var t = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, x -> r.run(), ticks(delayMillis), ticks(periodMillis));
        return t::cancel;
    }

    @Override
    public void entity(Player p, Runnable r) {
        p.getScheduler().run(plugin, t -> r.run(), null);
    }
}
