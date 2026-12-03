package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HelpTest {
    private static List<String> as(Set<String> perms, String topic) {
        return Help.lines(topic, perms::contains);
    }

    @Test
    void playerSeesOnlyThePlayerTopic() {
        assertTrue(as(Set.of(), null).get(0).contains("player") && !as(Set.of(), null).get(0).contains("moderator"));
        assertTrue(as(Set.of(), "moderator").get(0).startsWith("No help topic"));
        assertTrue(as(Set.of(), "admin").get(0).startsWith("No help topic"));
        assertTrue(as(Set.of(), "owner").get(0).startsWith("No help topic"));
        assertTrue(as(Set.of(), "player").contains("Player guide"));
    }

    @Test
    void moderatorAddsModeratorButNotAdmin() {
        var perms = Set.of(Commands.MODERATE);
        assertTrue(as(perms, "moderator").contains("Moderator guide"));
        assertTrue(as(perms, "admin").get(0).startsWith("No help topic"));
    }

    @Test
    void adminSeesAllAndPlainTextHasNoMarkdown() {
        var perms = Set.of(Commands.MODERATE, Commands.ADMIN);
        assertEquals(4, Help.TOPICS.size());
        for (var t : Help.TOPICS) {
            var lines = as(perms, t.name());
            assertFalse(lines.isEmpty());
            assertTrue(lines.stream().noneMatch(l -> l.contains("](") || l.contains("`") || l.startsWith("|") || l.startsWith("#")));
        }
        assertTrue(as(Set.of(Commands.MODERATE), "moderator").stream().noneMatch(l -> l.contains("/polarcraft reload")));
    }
}
