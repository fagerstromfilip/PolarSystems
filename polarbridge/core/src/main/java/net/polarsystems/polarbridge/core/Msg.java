package net.polarsystems.polarbridge.core;

import java.util.ArrayList;
import java.util.List;

/** A chat message independent of the platform's text API: coloured parts, one may copy text on click. */
public record Msg(List<Part> parts) {
    public enum Color { RED, GREEN, GRAY, GOLD, BLUE, AQUA, YELLOW, WHITE }

    /** {@code copy}: text a click copies to the clipboard (where the platform supports it), else null. */
    public record Part(String text, Color color, String copy) {}

    public static Msg of(String text, Color color) {
        return new Msg(List.of(new Part(text, color, null)));
    }

    public Msg then(String text, Color color) {
        return thenCopy(text, color, null);
    }

    public Msg thenCopy(String text, Color color, String copy) {
        List<Part> all = new ArrayList<>(parts);
        all.add(new Part(text, color, copy));
        return new Msg(List.copyOf(all));
    }

    public String plain() {
        StringBuilder sb = new StringBuilder();
        parts.forEach(p -> sb.append(p.text()));
        return sb.toString();
    }
}
