package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyFolderTest {
    @TempDir
    Path plugins;

    private Path write(String dir, String name, String text) throws Exception {
        Path d = Files.createDirectories(plugins.resolve(dir));
        return Files.writeString(d.resolve(name), text);
    }

    @Test
    void movesTheWholeFolderWhenTheNewOneIsMissing() throws Exception {
        write("PolarCraft", "polarmanager.token", "old-token");
        LegacyFolder.merge(plugins.resolve("PolarCraft"), plugins.resolve("PolarBridge"));
        assertEquals("old-token", Files.readString(plugins.resolve("PolarBridge/polarmanager.token")));
        assertFalse(Files.exists(plugins.resolve("PolarCraft")));
    }

    @Test
    void mergesWhenAFreshTokenWasWrittenToTheNewFolderFirst() throws Exception {
        write("PolarCraft", "config.yml", "old-config");
        write("PolarCraft", "players.json", "{}");
        write("PolarBridge", "polarmanager.token", "new-token"); // delivered by the installer before the first start
        LegacyFolder.merge(plugins.resolve("PolarCraft"), plugins.resolve("PolarBridge"));
        assertEquals("new-token", Files.readString(plugins.resolve("PolarBridge/polarmanager.token")));
        assertEquals("old-config", Files.readString(plugins.resolve("PolarBridge/config.yml")));
        assertTrue(Files.exists(plugins.resolve("PolarBridge/players.json")));
        assertFalse(Files.exists(plugins.resolve("PolarCraft")), "emptied, so removed");
    }

    @Test
    void filesTheNewFolderAlreadyHasWinAndTheOldOnesStay() throws Exception {
        write("PolarCraft", "polarmanager.token", "stale");
        write("PolarBridge", "polarmanager.token", "current");
        LegacyFolder.merge(plugins.resolve("PolarCraft"), plugins.resolve("PolarBridge"));
        assertEquals("current", Files.readString(plugins.resolve("PolarBridge/polarmanager.token")));
        assertEquals("stale", Files.readString(plugins.resolve("PolarCraft/polarmanager.token")));
    }

    @Test
    void nothingToDoWithoutAnOldFolder() throws Exception {
        LegacyFolder.merge(plugins.resolve("PolarCraft"), plugins.resolve("PolarBridge"));
        assertFalse(Files.exists(plugins.resolve("PolarBridge")));
    }
}
