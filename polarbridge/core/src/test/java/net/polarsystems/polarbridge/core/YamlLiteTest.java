package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

class YamlLiteTest {
    @Test
    void readsTheShippedConfigShape() {
        var c = new YamlLite("""
                # comment
                manager:
                  url: "ws://127.0.0.1:8080/v1/ws"
                  client: mc1   # trailing comment
                chat:
                  to_discord: true
                  join_leave: false
                ranks:
                  admin:
                    - "polarcraft.moderate"
                    - other.node
                  moderator:
                    - "polarcraft.moderate"
                """);
        assertEquals("ws://127.0.0.1:8080/v1/ws", c.string("manager.url", "x"));
        assertEquals("mc1", c.string("manager.client", "x"));
        assertEquals("def", c.string("manager.nope", "def"));
        assertEquals(true, c.bool("chat.to_discord", false));
        assertFalse(c.bool("chat.join_leave", true));
        assertEquals(List.of("polarcraft.moderate", "other.node"), c.strings("ranks.admin"));
        assertEquals(List.of("polarcraft.moderate"), c.strings("ranks.moderator"));
        assertEquals(List.of(), c.strings("ranks.none"));
    }
}
