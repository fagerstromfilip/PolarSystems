package net.polarsystems.polarbridge.core;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** What is reported as a {@code game_event} and how it is worded; never credentials. */
public final class Events {
    /** Commands that carry a password, a code or a private message; their first word (case-insensitive, without a namespace). */
    static final Set<String> SECRET = Set.of(
            "login", "l", "log", "register", "reg", "changepassword", "changepass", "cp", "unregister", "unreg", "auth", "authme",
            "2fa", "totp", "passwd", "password", "setpassword", "setpass", "resetpassword", "captcha", "createaccount",
            "link", "verify", "msg", "tell", "w", "whisper", "pm", "m", "r", "reply", "t", "dm", "mail", "email", "pass", "pw", "changepw",
            "nlogin", "premium", "emsg", "etell", "ewhisper", "epm", "er", "ereply", "teammsg", "tm");

    private Events() {}

    /** "/cmd args" for a typed command, or empty when it is blank or its first word is on the denylist. */
    public static Optional<String> command(String raw) {
        String s = raw == null ? "" : raw.strip();
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        s = s.strip();
        if (s.isEmpty()) {
            return Optional.empty();
        }
        int sp = 0;
        while (sp < s.length() && !Character.isWhitespace(s.charAt(sp))) {
            sp++;
        }
        String word = s.substring(0, sp).toLowerCase(Locale.ROOT);
        word = word.substring(word.lastIndexOf(':') + 1);
        return SECRET.contains(word) ? Optional.empty() : Optional.of("/" + s);
    }

    /** Text without legacy colour codes. */
    public static String plain(String s) {
        return s == null ? "" : s.replaceAll("§[0-9a-fk-orA-FK-Or]", "");
    }

    /** "story/mine_stone" becomes "Mine stone"; null for recipe unlocks (not worth reporting). */
    public static String advancementTitle(String key) {
        if (key == null || key.startsWith("recipes/") || key.contains(":recipes/")) {
            return null;
        }
        String last = key.substring(key.lastIndexOf('/') + 1).replace('_', ' ').strip();
        return last.isEmpty() ? null : Character.toUpperCase(last.charAt(0)) + last.substring(1);
    }

    /** Dimension ids as "overworld -> the_nether" (namespace dropped). */
    public static String dimension(String from, String to) {
        return from.substring(from.lastIndexOf(':') + 1) + " -> " + to.substring(to.lastIndexOf(':') + 1);
    }
}
