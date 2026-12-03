package net.polarsystems.polarbridge.bukkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.polarsystems.polarbridge.core.BridgeCore;
import net.polarsystems.polarbridge.core.LegacyFolder;
import net.polarsystems.polarbridge.core.Commands;
import net.polarsystems.polarbridge.core.Msg;
import net.polarsystems.polarbridge.core.Platform;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * PolarBridge on Spigot, Paper, Purpur and Folia: one jar. Paper-only code (Adventure chat event,
 * console capture) and Folia schedulers sit in their own classes, loaded only where they exist.
 */
@SuppressWarnings("deprecation")
public final class PolarBridgeBukkit extends JavaPlugin implements Platform {
    private BridgeCore core;
    private Sched sched;
    private boolean paper;
    private final Map<UUID, PermissionAttachment> attachments = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        // Data folder was plugins/PolarCraft/ before the rename: keep token, config and players.json (merged, files already here win).
        Path old = getDataFolder().toPath().resolveSibling("PolarCraft");
        try {
            LegacyFolder.merge(old, getDataFolder().toPath());
        } catch (IOException e) {
            getLogger().warning("could not move " + old + ": " + e.getMessage());
        }
        saveDefaultConfig();
        paper = PaperBits.present();
        sched = classExists("io.papermc.paper.threadedregions.RegionizedServer")
                ? new FoliaSched(this) : new BukkitSched(this);
        core = new BridgeCore(this);
        getServer().getPluginManager().registerEvents(new Listeners(core, !paper), this);
        if (paper) {
            getServer().getPluginManager().registerEvents(new PaperBits(core), this);
        }
        for (Commands.Spec spec : Commands.ALL) {
            PluginCommand cmd = getCommand(spec.name());
            if (cmd != null) {
                cmd.setExecutor((s, c, label, args) -> {
                    core.command(sender(s), spec.name(), args);
                    return true;
                });
                if (spec.players()) {
                    cmd.setTabCompleter((s, c, label, args) -> args.length != 1 ? List.of() : online().stream()
                            .map(Platform.Person::name).filter(n -> n.toLowerCase().startsWith(args[0].toLowerCase())).toList());
                }
            }
        }
        core.start();
    }

    @Override
    public void onDisable() {
        if (core != null) {
            core.stop();
        }
        attachments.values().forEach(PermissionAttachment::remove);
        attachments.clear();
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private Sender sender(CommandSender s) {
        UUID id = s instanceof Player p ? p.getUniqueId() : null;
        return new Sender() {
            @Override
            public String name() {
                return s.getName();
            }

            @Override
            public UUID id() {
                return id;
            }

            @Override
            public void send(Msg msg) {
                if (s instanceof Player p) {
                    deliver(p, msg);
                } else {
                    s.sendMessage(msg.plain());
                }
            }
        };
    }

    /** Colour codes for the APIs that take plain strings (kick screens, login denial). */
    static String legacy(Msg msg) {
        StringBuilder sb = new StringBuilder();
        msg.parts().forEach(part -> sb.append(ChatColor.valueOf(part.color().name())).append(part.text()));
        return sb.toString();
    }

    private void deliver(Player p, Msg msg) {
        BaseComponent[] parts = msg.parts().stream().map(part -> {
            TextComponent t = new TextComponent(part.text());
            t.setColor(ChatColor.valueOf(part.color().name()));
            if (part.copy() != null) {
                t.setClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, part.copy()));
            }
            return (BaseComponent) t;
        }).toArray(BaseComponent[]::new);
        sched.entity(p, () -> p.spigot().sendMessage(parts));
    }

    // --- Platform ----------------------------------------------------------------------------

    @Override
    public String name() {
        return "bukkit";
    }

    @Override
    public String version() {
        return getDescription().getVersion();
    }

    @Override
    public Logger log() {
        return getLogger();
    }

    @Override
    public Path dataDir() {
        return getDataFolder().toPath();
    }

    @Override
    public Config config() {
        return new Config() {
            @Override
            public String string(String path, String def) {
                return getConfig().getString(path, def);
            }

            @Override
            public boolean bool(String path, boolean def) {
                return getConfig().getBoolean(path, def);
            }

            @Override
            public List<String> strings(String path) {
                return getConfig().getStringList(path);
            }
        };
    }

    @Override
    public void reloadConfig() {
        super.reloadConfig();
    }

    @Override
    public void sync(Runnable r) {
        sched.sync(r);
    }

    @Override
    public Task syncLater(Runnable r, long millis) {
        return sched.later(r, millis);
    }

    @Override
    public Task syncRepeat(Runnable r, long delayMillis, long periodMillis) {
        return sched.repeat(r, delayMillis, periodMillis);
    }

    @Override
    public Collection<Platform.Person> online() {
        return Bukkit.getOnlinePlayers().stream().map(p -> new Platform.Person(p.getUniqueId(), p.getName())).toList();
    }

    @Override
    public int maxPlayers() {
        return Bukkit.getMaxPlayers();
    }

    @Override
    public double[] tps() {
        return Bukkit.getTPS(); // Paper API: 1, 5 and 15 minute averages
    }

    @Override
    public String gameVersion() {
        return Bukkit.getMinecraftVersion();
    }

    @Override
    public Optional<Platform.Person> find(String arg) {
        Player online = Bukkit.getPlayerExact(arg);
        OfflinePlayer found = online;
        if (found == null) {
            try {
                found = Bukkit.getOfflinePlayer(UUID.fromString(arg));
            } catch (IllegalArgumentException notUuid) {
                // Never Bukkit.getOfflinePlayer(name): on Spigot it blocks on a Mojang lookup.
                found = paper ? PaperBits.cached(arg) : java.util.Arrays.stream(Bukkit.getOfflinePlayers())
                        .filter(o -> arg.equalsIgnoreCase(o.getName())).findFirst().orElse(null);
            }
        }
        return Optional.ofNullable(found).map(o -> new Platform.Person(o.getUniqueId(),
                o.getName() != null ? o.getName() : o.getUniqueId().toString()));
    }

    @Override
    public void send(UUID id, Msg msg) {
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            deliver(p, msg);
        }
    }

    @Override
    public void kick(UUID id, Msg reason) {
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            sched.entity(p, () -> p.kickPlayer(legacy(reason)));
        }
    }

    @Override
    public void broadcast(Msg msg) {
        Bukkit.getOnlinePlayers().forEach(p -> deliver(p, msg));
        getLogger().info(msg.plain());
    }

    @Override
    public boolean has(UUID id, String permission) {
        Player p = Bukkit.getPlayer(id);
        return p != null && p.hasPermission(permission);
    }

    @Override
    public void setPermissions(UUID id, Collection<String> nodes) {
        Player p = Bukkit.getPlayer(id);
        if (p == null) {
            PermissionAttachment gone = attachments.remove(id);
            if (gone != null) {
                gone.remove();
            }
            return;
        }
        sched.entity(p, () -> {
            PermissionAttachment old = attachments.remove(id);
            if (old != null) {
                old.remove();
            }
            if (nodes.isEmpty() || !p.isOnline()) {
                if (p.isOnline()) {
                    p.updateCommands(); // the client's command tree must follow the lost permissions too
                }
                return;
            }
            PermissionAttachment a = p.addAttachment(this);
            nodes.forEach(n -> a.setPermission(n, true));
            attachments.put(id, a);
            p.updateCommands();
        });
    }

    @Override
    public List<String> deopAll() {
        List<String> names = new java.util.ArrayList<>();
        for (org.bukkit.OfflinePlayer o : Bukkit.getOperators()) {
            names.add(String.valueOf(o.getName()));
            o.setOp(false);
        }
        return names;
    }

    @Override
    public boolean console(String command, Consumer<String> out) {
        // Spigot cannot capture a command's output: it runs, the answer stays in the server console.
        return paper ? PaperBits.console(command, out) : Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
    }
}
