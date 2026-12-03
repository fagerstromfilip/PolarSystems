package net.polarsystems.polarbridge.core;

import java.util.Set;

/** PolarBridge-managed servers have no operators: the tools are permission nodes (see {@link Tools}), never {@code /op}. */
public final class Ops {
    /** Nodes a rank may not grant: parents of the op nodes, and everything ending in a wildcard. */
    private static final Set<String> FORBIDDEN_NODES = Set.of("minecraft", "minecraft.command", "bukkit", "bukkit.command");

    private Ops() {}

    /** True for {@code op} (also {@code minecraft:op}) as the command or after any {@code run} (execute, return). */
    public static boolean isOpCommand(String command) {
        String[] t = command.strip().toLowerCase().replaceFirst("^/+", "").split("\\s+");
        for (int i = 0; i < t.length; i++) {
            String w = t[i].substring(t[i].indexOf(':') + 1); // any namespace: minecraft:op, essentials:op
            if (w.equals("op") && (i == 0 || t[i - 1].equals("run"))) {
                return true;
            }
        }
        return false;
    }

    public static boolean grantable(String node) {
        String n = node.strip().toLowerCase();
        return !n.endsWith("*") && !FORBIDDEN_NODES.contains(n) && !n.startsWith("minecraft.command.op") && !n.startsWith("bukkit.command.op");
    }
}
