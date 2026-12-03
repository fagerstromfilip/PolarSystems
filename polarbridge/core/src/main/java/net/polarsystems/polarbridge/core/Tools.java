package net.polarsystems.polarbridge.core;

import java.util.List;
import java.util.regex.Pattern;

/**
 * The admin tools people used {@code /op} for, as {@code /polartool <tool> ...} with the node {@code polarcraft.tool.<tool>}
 * ({@code polarcraft.admin} holds them all). Every argument is checked against a strict pattern, then the vanilla command
 * runs from the console: no selectors, NBT or further commands can get through.
 */
public final class Tools {
    public static final List<String> NAMES = List.of("gamemode", "tp", "give", "time", "weather", "whitelist");

    /** A tool's console command, or an error message for the caller. */
    public record Result(String command, String error) {}

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern NUM = Pattern.compile("-?\\d{1,7}(\\.\\d{1,3})?");
    private static final Pattern ITEM = Pattern.compile("[a-z0-9_.-]{1,64}(:[a-z0-9_./-]{1,64})?");
    /** Items that run commands: handing them out would be a way back to operator rights. */
    private static final Pattern BLOCKED_ITEM = Pattern.compile(".*(command_block|structure_block|jigsaw).*");

    private Tools() {}

    /** {@code self}: the sender's own name, null for the console. */
    public static Result build(String tool, String[] a, String self) {
        switch (tool) {
            case "gamemode": {
                if (a.length < 1 || a.length > 2 || !a[0].toLowerCase().matches("survival|creative|adventure|spectator")) {
                    return err("/polartool gamemode <survival|creative|adventure|spectator> [player]");
                }
                String who = a.length == 2 ? a[1] : self;
                return who != null && NAME.matcher(who).matches() ? ok("gamemode " + a[0].toLowerCase() + " " + who) : err("Name a player.");
            }
            case "tp": {
                if (a.length == 4 && NAME.matcher(a[0]).matches() && num(a, 1, 3)) {
                    return ok("tp " + a[0] + " " + a[1] + " " + a[2] + " " + a[3]);
                }
                if (a.length == 3 && self != null && num(a, 0, 2)) {
                    return ok("tp " + self + " " + a[0] + " " + a[1] + " " + a[2]);
                }
                if (a.length == 1 && self != null && NAME.matcher(a[0]).matches()) {
                    return ok("tp " + self + " " + a[0]);
                }
                if (a.length == 2 && NAME.matcher(a[0]).matches() && NAME.matcher(a[1]).matches()) {
                    return ok("tp " + a[0] + " " + a[1]);
                }
                return err("/polartool tp <target> | <player> <target> | <x> <y> <z> | <player> <x> <y> <z>");
            }
            case "give": {
                String item = a.length > 1 ? a[1].toLowerCase() : "";
                if (a.length < 2 || a.length > 3 || !NAME.matcher(a[0]).matches() || !ITEM.matcher(item).matches()) {
                    return err("/polartool give <player> <item> [count]");
                }
                if (BLOCKED_ITEM.matcher(item).matches()) {
                    return err("That item cannot be given.");
                }
                if (a.length == 3 && !a[2].matches("[1-9]\\d{0,3}")) {
                    return err("Count is a number from 1 to 9999.");
                }
                return ok("give " + a[0] + " " + item + (a.length == 3 ? " " + a[2] : ""));
            }
            case "time": {
                boolean word = a.length == 2 && a[0].equalsIgnoreCase("set") && a[1].toLowerCase().matches("day|noon|night|midnight");
                boolean ticks = a.length == 2 && a[0].toLowerCase().matches("set|add") && a[1].matches("\\d{1,9}");
                return word || ticks ? ok("time " + a[0].toLowerCase() + " " + a[1].toLowerCase())
                        : err("/polartool time <set|add> <day|noon|night|midnight|ticks>");
            }
            case "weather": {
                boolean good = a.length >= 1 && a.length <= 2 && a[0].toLowerCase().matches("clear|rain|thunder")
                        && (a.length == 1 || a[1].matches("\\d{1,7}"));
                return good ? ok("weather " + a[0].toLowerCase() + (a.length == 2 ? " " + a[1] : ""))
                        : err("/polartool weather <clear|rain|thunder> [seconds]");
            }
            case "whitelist": {
                if (a.length == 1 && a[0].toLowerCase().matches("on|off|list|reload")) {
                    return ok("whitelist " + a[0].toLowerCase());
                }
                return a.length == 2 && a[0].toLowerCase().matches("add|remove") && NAME.matcher(a[1]).matches()
                        ? ok("whitelist " + a[0].toLowerCase() + " " + a[1])
                        : err("/polartool whitelist <on|off|list|reload> | <add|remove> <player>");
            }
            default:
                return err("Tools: " + String.join(", ", NAMES));
        }
    }

    private static boolean num(String[] a, int from, int to) {
        for (int i = from; i <= to; i++) {
            if (!NUM.matcher(a[i]).matches()) {
                return false;
            }
        }
        return true;
    }

    private static Result ok(String c) {
        return new Result(c, null);
    }

    private static Result err(String m) {
        return new Result(null, m);
    }
}
