package net.polarsystems.polarbridge.bukkit;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.function.Consumer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.polarsystems.polarbridge.core.BridgeCore;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/** Paper-only features; only loaded when Paper's classes exist (Spigot never touches this class). */
final class PaperBits implements Listener {
    private final BridgeCore core;

    PaperBits(BridgeCore core) {
        this.core = core;
    }

    static boolean present() {
        try {
            Class.forName("io.papermc.paper.event.player.AsyncChatEvent");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Muted players are stopped here; everything else goes to Discord (scanned there first). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        var p = e.getPlayer();
        if (core.chat(p.getUniqueId(), p.getName(), PlainTextComponentSerializer.plainText().serialize(e.message()))) {
            e.setCancelled(true);
        }
    }

    static OfflinePlayer cached(String name) {
        return Bukkit.getOfflinePlayerIfCached(name);
    }

    /** Runs the command with a console sender that captures its output. */
    static boolean console(String command, Consumer<String> out) {
        CommandSender sender = Bukkit.createCommandSender(c -> out.accept(PlainTextComponentSerializer.plainText().serialize(c)));
        return Bukkit.dispatchCommand(sender, command);
    }
}
