package net.polarsystems.polarbridge.core;

import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Durations as typed in commands: {@code 30m}, {@code 2h}, {@code 1d12h}, {@code 1w}. */
public final class Durations {
    private static final Pattern PART = Pattern.compile("(\\d{1,6})([smhdw])");

    private Durations() {}

    /** Seconds, or empty if {@code s} is not a duration. */
    public static OptionalLong parse(String s) {
        if (s == null || s.isEmpty()) {
            return OptionalLong.empty();
        }
        Matcher m = PART.matcher(s.toLowerCase());
        long total = 0;
        int end = 0;
        while (m.find()) {
            if (m.start() != end) {
                return OptionalLong.empty();
            }
            end = m.end();
            long n = Long.parseLong(m.group(1));
            total += n * switch (m.group(2)) {
                case "s" -> 1;
                case "m" -> 60;
                case "h" -> 3600;
                case "d" -> 86400;
                default -> 7 * 86400;
            };
        }
        if (end != s.length() || total <= 0) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(total);
    }

    /** {@code 1d 2h}, {@code 45m}, {@code 30s}: the two largest units. */
    public static String format(long secs) {
        long[] sizes = {7 * 86400, 86400, 3600, 60, 1};
        String[] units = {"w", "d", "h", "m", "s"};
        StringBuilder out = new StringBuilder();
        int parts = 0;
        for (int i = 0; i < sizes.length && parts < 2; i++) {
            long n = secs / sizes[i];
            if (n > 0) {
                if (!out.isEmpty()) {
                    out.append(' ');
                }
                out.append(n).append(units[i]);
                secs -= n * sizes[i];
                parts++;
            }
        }
        return out.isEmpty() ? "0s" : out.toString();
    }
}
