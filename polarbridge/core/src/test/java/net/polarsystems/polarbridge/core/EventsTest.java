package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import net.polarsystems.polarbridge.core.proto.Protocol;
import org.junit.jupiter.api.Test;

class EventsTest {
    @Test
    void credentialCommandsAreNeverReported() {
        for (String c : new String[] {"/login hunter2", "LOGIN x", "/l x", "/authme:login x", "/AuthMe:Register a a", "/reg a a", "/changepassword a b",
                "/cp a b", "/unregister x", "/2fa 123456", "/passwd x", "  /password x", "//login x", "/link", "/msg Bob my pin is 1"}) {
            assertEquals(Optional.empty(), Events.command(c), c);
        }
    }

    @Test
    void otherCommandsAreReportedWithTheirArguments() {
        assertEquals(Optional.of("/home base"), Events.command("/home base"));
        assertEquals(Optional.of("/give Alex stone 3"), Events.command("give Alex stone 3"));
        assertEquals(Optional.of("/loginfo x"), Events.command("/loginfo x"));
        assertEquals(Optional.empty(), Events.command("/"));
    }

    @Test
    void wording() {
        assertEquals("Mine stone", Events.advancementTitle("story/mine_stone"));
        assertNull(Events.advancementTitle("minecraft:recipes/misc/stick"));
        assertEquals("overworld -> the_nether", Events.dimension("minecraft:overworld", "minecraft:the_nether"));
        assertEquals("Steve fell", Events.plain("§cSteve§r fell"));
    }

    @Test
    void gameEventBodyIsCappedAndWellFormed() {
        UUID id = UUID.randomUUID();
        var d = Protocol.gameEvent("mc1", "Death!", id, "Steve", "x".repeat(1000));
        assertEquals("death_", d.get("kind").getAsString());
        assertEquals(256, d.get("text").getAsString().length());
        assertEquals(id.toString(), d.getAsJsonObject("player").get("minecraft").getAsString());
        assertTrue(Protocol.gameEvent("mc1", "server_stop", null, null, "").get("player") == null);
    }
}
