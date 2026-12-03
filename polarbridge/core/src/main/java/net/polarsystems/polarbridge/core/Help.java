package net.polarsystems.polarbridge.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * {@code /polar help [topic]}: the role guides of the manual (docs/site/src/guide, copied into the jar at build time),
 * shown only for the permissions the caller has. {@code owner} is shown with {@code polarcraft.admin}.
 */
public final class Help {
    /** topic -> permission needed ({@code null}: everyone). */
    record Topic(String name, String permission) {}

    static final List<Topic> TOPICS = List.of(
            new Topic("player", null),
            new Topic("moderator", Commands.MODERATE),
            new Topic("admin", Commands.ADMIN),
            new Topic("owner", Commands.ADMIN));

    private Help() {}

    /** The lines to show; {@code has} says whether the caller holds a permission node. */
    public static List<String> lines(String topic, Predicate<String> has) {
        List<String> allowed = TOPICS.stream().filter(t -> t.permission() == null || has.test(t.permission()))
                .map(Topic::name).toList();
        if (topic == null || topic.isBlank()) {
            return List.of("PolarBridge help. Topics: " + String.join(", ", allowed) + ". Use /polar help <topic>.");
        }
        String t = topic.toLowerCase();
        if (!allowed.contains(t)) {
            return List.of("No help topic " + topic + ". Topics: " + String.join(", ", allowed) + ".");
        }
        return plain(resource(t));
    }

    private static String resource(String topic) {
        try (InputStream in = Help.class.getResourceAsStream("/guide/" + topic + ".md")) {
            return in == null ? "(guide missing)" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(guide unreadable)";
        }
    }

    /** Markdown to chat lines: no headings marks, links, backticks, table rules; table rows become "a: b". */
    static List<String> plain(String md) {
        List<String> out = new ArrayList<>();
        for (String raw : md.split("\n")) {
            String s = raw.replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replace("`", "").replace("*", "");
            if (s.matches("\\s*\\|[-| :]+\\|\\s*")) continue;
            if (s.startsWith("|")) {
                String[] cells = s.substring(1).split("\\|");
                s = String.join(": ", java.util.Arrays.stream(cells).map(String::trim).toList());
            } else {
                s = s.replaceFirst("^#+\\s*", "");
            }
            if (!s.isBlank()) out.add(s);
        }
        return out;
    }
}
