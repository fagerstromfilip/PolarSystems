package net.polarsystems.polarbridge.core;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import net.polarsystems.polarbridge.core.Msg.Color;
import net.polarsystems.polarbridge.core.Platform.Person;
import net.polarsystems.polarbridge.core.Platform.Sender;
import net.polarsystems.polarbridge.core.proto.Protocol;
import net.polarsystems.polarbridge.core.store.PlayerStore.Sanction;

/**
 * {@code /verify}, {@code /unverify}, the moderation commands and {@code /polarcraft status|reload}.
 * Moderation is applied here at once and sent to PolarManager, which stores it and enforces it
 * wherever the player is linked (kept for the next connection while it is unreachable).
 */
public final class Commands {
    public static final String LINK = "polarcraft.link";
    /** Granted by the core by state: an unverified player holds only {@code VERIFY}, a verified one only {@code UNVERIFY}. */
    public static final String VERIFY = "polarcraft.verify";
    public static final String UNVERIFY = "polarcraft.unverify";
    public static final String MODERATE = "polarcraft.moderate";
    public static final String ADMIN = "polarcraft.admin";

    /** {@code players}: the first argument is a player name (for tab completion). */
    public record Spec(String name, String description, String permission, boolean players) {}

    public static final List<Spec> ALL = List.of(
            new Spec("verify", "Link your Minecraft account to Discord", VERIFY, false),
            new Spec("unverify", "Unlink your Minecraft account from Discord", UNVERIFY, false),
            new Spec("ban", "Ban a player everywhere they are linked", MODERATE, true),
            new Spec("tempban", "Ban a player for a while (30m, 2h, 7d)", MODERATE, true),
            new Spec("kick", "Kick a player", MODERATE, true),
            new Spec("warn", "Warn a player", MODERATE, true),
            new Spec("mute", "Mute a player (optionally for a while)", MODERATE, true),
            new Spec("unmute", "Lift a mute", MODERATE, true),
            new Spec("unban", "Lift a ban everywhere", MODERATE, true),
            new Spec("polarcraft", "PolarBridge status and reload", ADMIN, false),
            new Spec("polartool", "Admin tools instead of /op: gamemode, tp, give, time, weather, whitelist", LINK, true),
            new Spec("polar", "Help for what you can do (/polar help [topic])", LINK, false));

    private final BridgeCore core;
    private final Platform p;

    Commands(BridgeCore core, Platform p) {
        this.core = core;
        this.p = p;
    }

    public void run(Sender sender, String name, String[] args) {
        switch (name) {
            case "verify" -> link(sender);
            case "unverify" -> unlink(sender);
            case "polarcraft" -> admin(sender, args);
            case "polartool" -> tool(sender, args);
            case "polar" -> Help.lines(args.length > 1 && args[0].equalsIgnoreCase("help") ? args[1] : null,
                    perm -> sender.id() == null || p.has(sender.id(), perm)).forEach(l -> say(sender, l, Color.AQUA));
            default -> moderate(sender, name, args);
        }
    }

    private static void say(Sender to, String text, Color color) {
        to.send(Msg.of(text, color));
    }

    private void link(Sender s) {
        if (s.id() == null) {
            say(s, "Only players can link an account.", Color.RED);
        } else if (!core.connected()) {
            say(s, "Linking is not available right now, try again in a minute.", Color.RED);
        } else {
            core.requestLink(s.id(), s.name());
            say(s, "Getting your link code...", Color.GRAY);
        }
    }

    private void unlink(Sender s) {
        if (s.id() == null) {
            say(s, "Only players can unlink an account.", Color.RED);
        } else if (!core.connected()) {
            say(s, "Unlinking is not available right now, try again in a minute.", Color.RED);
        } else {
            core.send("unlink", Protocol.unlink(s.id()), false);
            core.verified(s.id(), false);
            say(s, "Your Minecraft account is unlinked from Discord.", Color.GREEN);
        }
    }

    private void moderate(Sender sender, String action, String[] args) {
        String usage = switch (action) {
            case "tempban" -> "/tempban <player> <duration> [reason]";
            case "mute" -> "/mute <player> [duration] [reason]";
            case "unmute", "unban" -> "/" + action + " <player>";
            default -> "/" + action + " <player> [reason]";
        };
        if (args.length == 0) {
            say(sender, "Usage: " + usage, Color.RED);
            return;
        }
        Optional<Person> found = p.find(args[0]);
        if (found.isEmpty()) {
            say(sender, "No player " + args[0] + " has been on this server; use their UUID.", Color.RED);
            return;
        }
        int rest = 1;
        Long duration = null;
        if (action.equals("tempban") || action.equals("mute")) {
            OptionalLong d = args.length > 1 ? Durations.parse(args[1]) : OptionalLong.empty();
            if (d.isPresent()) {
                duration = d.getAsLong();
                rest = 2;
            } else if (action.equals("tempban")) {
                say(sender, "Usage: " + usage + " (duration like 30m, 2h, 7d)", Color.RED);
                return;
            }
        }
        String reason = args.length > rest ? String.join(" ", Arrays.copyOfRange(args, rest, args.length)) : "No reason given";
        String by = sender.id() != null ? sender.name() : "Console";
        UUID uuid = found.get().id();
        String name = found.get().name();
        long now = Instant.now().getEpochSecond();
        boolean online = p.online().stream().anyMatch(x -> x.id().equals(uuid));
        var store = core.store();
        switch (action) {
            case "ban", "tempban" -> {
                Sanction s = new Sanction(duration == null ? 0 : now + duration, reason, by);
                store.ban(uuid, s);
                if (online) p.kick(uuid, BridgeCore.banMessage(s, now));
            }
            case "kick" -> {
                if (!online) {
                    say(sender, name + " is not online.", Color.RED);
                    return;
                }
                p.kick(uuid, Msg.of("Kicked by " + by + ": " + reason, Color.RED));
            }
            case "warn" -> {
                if (online) p.send(uuid, Msg.of("You were warned by " + by + ": " + reason, Color.RED));
            }
            case "mute" -> {
                store.mute(uuid, new Sanction(duration == null ? 0 : now + duration, reason, by));
                if (online) p.send(uuid, Msg.of("You are muted"
                        + (duration == null ? "" : " for " + Durations.format(duration)) + ": " + reason, Color.RED));
            }
            case "unmute" -> store.unmute(uuid);
            case "unban" -> store.unban(uuid);
            default -> { return; }
        }
        if (core.game() != null) {
            core.send("moderation", Protocol.moderation(action, uuid, reason, duration, by, sender.id(), core.game()), true);
        } else {
            say(sender, "PolarManager has not connected since this server started; applied here only.", Color.YELLOW);
        }
        core.notifyStaff(Msg.of("[PolarBridge] " + by + ": " + action + " " + name
                + (duration == null ? "" : " " + Durations.format(duration)) + " (" + reason + ")", Color.GRAY));
    }

    private void tool(Sender sender, String[] args) {
        String tool = args.length == 0 ? "" : args[0].toLowerCase();
        boolean allowed = sender.id() == null || p.has(sender.id(), ADMIN) || p.has(sender.id(), "polarcraft.tool." + tool);
        if (!allowed && Tools.NAMES.contains(tool)) {
            say(sender, "You do not have permission for /polartool " + tool + ".", Color.RED);
            return;
        }
        var r = Tools.build(tool, Arrays.copyOfRange(args, Math.min(1, args.length), args.length), sender.id() == null ? null : sender.name());
        if (r.error() != null) {
            say(sender, r.error(), Color.RED);
            return;
        }
        core.notifyStaff(Msg.of("[PolarBridge] " + sender.name() + ": " + r.command(), Color.GRAY));
        boolean known = p.console(r.command(), l -> say(sender, l, Color.GRAY));
        say(sender, known ? "Done: " + r.command() : "This server does not know that command.", known ? Color.GREEN : Color.RED);
    }

    private void admin(Sender sender, String[] args) {
        String sub = args.length == 0 ? "status" : args[0].toLowerCase();
        switch (sub) {
            case "status" -> say(sender, "PolarBridge " + p.version() + " (" + p.name() + "): "
                    + core.status() + (core.game() == null ? "" : ", game " + core.game()), Color.AQUA);
            case "reload" -> {
                core.reload();
                say(sender, "PolarBridge: config reloaded, reconnecting.", Color.AQUA);
            }
            default -> say(sender, "Usage: /polarcraft status|reload", Color.RED);
        }
    }
}
