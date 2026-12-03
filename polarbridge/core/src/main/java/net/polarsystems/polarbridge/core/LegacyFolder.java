package net.polarsystems.polarbridge.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The data folder was {@code plugins/PolarCraft/} before the rename to PolarBridge. Moves everything from {@code old}
 * into {@code dir}: the folder itself when {@code dir} does not exist, else each file {@code dir} lacks (so a token
 * written to the new folder before the first start, or an older config in the old one, are both kept); the old folder
 * is removed once empty. Files {@code dir} already has win and stay in {@code old}.
 */
public final class LegacyFolder {
    private LegacyFolder() {}

    public static void merge(Path old, Path dir) throws IOException {
        if (!Files.isDirectory(old)) return;
        if (!Files.exists(dir)) {
            Files.move(old, dir);
            return;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(old)) {
            for (Path f : files) {
                Path target = dir.resolve(f.getFileName());
                if (!Files.exists(target)) Files.move(f, target);
            }
        }
        try {
            Files.deleteIfExists(old); // only succeeds when empty
        } catch (java.nio.file.DirectoryNotEmptyException ignored) {
            // something stayed (the new folder had its own copy): leave the old folder for the owner
        }
    }
}
