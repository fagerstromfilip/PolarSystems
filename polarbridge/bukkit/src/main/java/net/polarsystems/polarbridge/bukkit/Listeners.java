package net.polarsystems.polarbridge.bukkit;

import net.polarsystems.polarbridge.core.BridgeCore;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import net.polarsystems.polarbridge.core.Events;
import org.bukkit.event.player.PlayerQuitEvent;

/** Login checks, joins and leaves (every Bukkit-family server); chat only where Paper's event is missing (Spigot). */
@SuppressWarnings("deprecation")
final class Listeners implements Listener {
    private final BridgeCore core;
    private final boolean legacyChat;

    Listeners(BridgeCore core, boolean legacyChat) {
        this.core = core;
        this.legacyChat = legacyChat;
    }

    /** Bans from anywhere hold at login, from players.json, even while PolarManager is down. */
    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        core.loginDenied(e.getUniqueId()).ifPresent(m ->
                e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, PolarBridgeBukkit.legacy(m)));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        core.joined(e.getPlayer().getUniqueId(), e.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        core.left(e.getPlayer().getUniqueId(), e.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        if (legacyChat && core.chat(e.getPlayer().getUniqueId(), e.getPlayer().getName(), e.getMessage())) {
            e.setCancelled(true);
        }
    }

    /** No /op by players, the console or RCON (RemoteServerCommandEvent is a ServerCommandEvent), checked last so aliases and rewrites are seen; the sweep catches the rest. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerCommand(PlayerCommandPreprocessEvent e) {
        if (core.opBlocked(e.getMessage())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("This server has no operators; ask for a rank with the tools you need.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onConsoleCommand(ServerCommandEvent e) {
        if (core.opBlocked(e.getCommand())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        var p = e.getEntity();
        String m = e.getDeathMessage();
        core.event("death", p.getUniqueId(), p.getName(), m == null || m.isBlank() ? p.getName() + " died" : m);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent e) {
        String title = Events.advancementTitle(e.getAdvancement().getKey().getKey());
        if (title != null) {
            core.event("advancement", e.getPlayer().getUniqueId(), e.getPlayer().getName(), title);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommandEvent(PlayerCommandPreprocessEvent e) {
        core.playerCommand(e.getPlayer().getUniqueId(), e.getPlayer().getName(), e.getMessage());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        core.event("dimension", e.getPlayer().getUniqueId(), e.getPlayer().getName(), Events.dimension(e.getFrom().getName(), e.getPlayer().getWorld().getName()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKick(PlayerKickEvent e) {
        core.event("kick", e.getPlayer().getUniqueId(), e.getPlayer().getName(), e.getReason());
    }
}
