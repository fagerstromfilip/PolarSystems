package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OpsTest {
    @Test
    void opCommandsAreRecognisedEverywhere() {
        for (String c : new String[] {"op x", "/op x", "  OP x", "minecraft:op x", "/MINECRAFT:OP x", "essentials:op x", "execute run bukkit:op x",
                "execute as @a run op x", "execute at @s run minecraft:op x", "return run op x", "execute run execute run op x"}) {
            assertTrue(Ops.isOpCommand(c), c);
        }
        for (String c : new String[] {"deop x", "say op", "give x op", "whitelist add op", "time set day", "opx y", ""}) {
            assertFalse(Ops.isOpCommand(c), c);
        }
    }

    @Test
    void ranksCannotGrantOperatorNodes() {
        assertFalse(Ops.grantable("*"));
        assertFalse(Ops.grantable("Minecraft.Command.OP"));
        assertFalse(Ops.grantable("bukkit.command.op.give"));
        for (String n : new String[] {"minecraft", "minecraft.command", "bukkit.command.op", "minecraft.command.*", "minecraft.*", " Minecraft.Command "}) {
            assertFalse(Ops.grantable(n), n);
        }
        assertTrue(Ops.grantable("polarcraft.tool.give"));
    }

    private static Tools.Result t(String tool, String self, String... a) {
        return Tools.build(tool, a, self);
    }

    @Test
    void toolsBuildPlainVanillaCommands() {
        assertEquals("gamemode creative Alex", t("gamemode", "Alex", "Creative").command());
        assertEquals("gamemode survival Bo", t("gamemode", null, "survival", "Bo").command());
        assertEquals("tp Alex Bo", t("tp", "Alex", "Bo").command());
        assertEquals("tp Alex 1 -2.5 3", t("tp", "Alex", "1", "-2.5", "3").command());
        assertEquals("give Bo diamond 5", t("give", null, "Bo", "DIAMOND", "5").command());
        assertEquals("give Bo minecraft:stone", t("give", null, "Bo", "minecraft:stone").command());
        assertEquals("time set noon", t("time", null, "set", "NOON").command());
        assertEquals("weather rain 60", t("weather", null, "rain", "60").command());
        assertEquals("whitelist add Bo", t("whitelist", null, "add", "Bo").command());
    }

    @Test
    void toolsRejectInjectionAndEscalation() {
        assertNotNull(t("gamemode", null, "creative").error()); // the console must name a player
        assertNotNull(t("gamemode", "A", "creative", "@a").error());
        assertNotNull(t("gamemode", "A", "creative", "Bo run op").error());
        assertNotNull(t("give", null, "Bo", "command_block").error());
        assertNotNull(t("give", null, "Bo", "minecraft:chain_command_block").error());
        assertNotNull(t("give", null, "Bo", "stone{Enchantments:[]}").error());
        assertNotNull(t("give", null, "Bo", "stone", "0").error());
        assertNotNull(t("tp", "A", "~", "~", "~").error());
        assertNotNull(t("tp", "A", "@a").error());
        assertNotNull(t("time", null, "set", "day run op x").error());
        assertNotNull(t("whitelist", null, "add", "Bo\nop Bo").error());
        assertNotNull(t("op", null, "Bo").error());
        assertNotNull(t("", null).error());
        assertNull(t("time", null, "add", "20").error());
    }
}
