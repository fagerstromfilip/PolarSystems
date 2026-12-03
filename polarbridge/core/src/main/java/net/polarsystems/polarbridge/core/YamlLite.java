package net.polarsystems.polarbridge.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The config.yml subset PolarBridge uses (nested {@code key: value} maps, {@code - item} lists,
 * comments, quotes), for platforms without a YAML library (Velocity, Fabric, NeoForge).
 */
public final class YamlLite implements Platform.Config {
    private final Map<String, String> scalars = new HashMap<>();
    private final Map<String, List<String>> lists = new HashMap<>();

    public static YamlLite load(Path file) throws IOException {
        return new YamlLite(Files.readString(file));
    }

    public YamlLite(String text) {
        record Level(int indent, String key) {}
        Deque<Level> stack = new ArrayDeque<>();
        String lastEmpty = null;
        for (String raw : text.split("\r?\n")) {
            String line = raw.stripTrailing();
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            int indent = line.length() - line.stripLeading().length();
            if (t.startsWith("- ")) {
                if (lastEmpty != null) {
                    lists.computeIfAbsent(lastEmpty, k -> new ArrayList<>()).add(value(t.substring(2)));
                }
                continue;
            }
            int colon = t.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            while (!stack.isEmpty() && stack.peek().indent() >= indent) {
                stack.pop();
            }
            StringBuilder path = new StringBuilder();
            stack.descendingIterator().forEachRemaining(l -> path.append(l.key()).append('.'));
            String key = path + t.substring(0, colon).strip();
            String v = t.substring(colon + 1).strip();
            if (v.isEmpty() || v.startsWith("#")) {
                stack.push(new Level(indent, t.substring(0, colon).strip()));
                lastEmpty = key;
            } else {
                scalars.put(key, value(v));
                lastEmpty = null;
            }
        }
    }

    private static String value(String v) {
        v = v.strip();
        if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
            int end = v.indexOf(v.charAt(0), 1);
            return end > 0 ? v.substring(1, end) : v.substring(1);
        }
        int hash = v.indexOf(" #");
        return hash >= 0 ? v.substring(0, hash).strip() : v;
    }

    @Override
    public String string(String path, String def) {
        return scalars.getOrDefault(path, def);
    }

    @Override
    public boolean bool(String path, boolean def) {
        String v = scalars.get(path);
        return v == null ? def : v.equalsIgnoreCase("true");
    }

    @Override
    public List<String> strings(String path) {
        return lists.getOrDefault(path, List.of());
    }
}
