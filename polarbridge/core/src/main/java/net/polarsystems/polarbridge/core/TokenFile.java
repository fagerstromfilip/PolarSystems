package net.polarsystems.polarbridge.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

/**
 * Reads the PolarManager token from {@code plugins/PolarBridge/polarmanager.token}
 * (written by {@code deploy/polarmanager/install.sh}). The file must be a regular file, not a
 * symlink, readable by its owner only (mode 0600 or 0400), and hold 32..256 printable ASCII
 * characters. Errors never contain the token.
 */
public final class TokenFile {
    private static final Set<PosixFilePermission> ALLOWED =
            EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);

    private TokenFile() {}

    public static String read(Path path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(path + " is missing (run deploy/polarmanager/install.sh)");
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(path + " must be a regular file, not a link");
        }
        try {
            Set<PosixFilePermission> perms;
            try {
                perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
            } catch (UnsupportedOperationException e) {
                perms = null; // not a POSIX file system (development on Windows)
            }
            if (perms != null && !ALLOWED.containsAll(perms)) {
                throw new IllegalStateException(path + " must be readable by its owner only (chmod 600)");
            }
            String token = Files.readString(path, StandardCharsets.UTF_8).strip();
            if (token.length() < 32 || token.length() > 256
                    || !token.chars().allMatch(c -> c >= 0x21 && c <= 0x7e)) {
                throw new IllegalStateException(path + " does not hold a valid token");
            }
            return token;
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + path + ": " + e.getClass().getSimpleName());
        }
    }
}
