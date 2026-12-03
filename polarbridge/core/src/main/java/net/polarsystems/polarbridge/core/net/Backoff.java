package net.polarsystems.polarbridge.core.net;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/** Reconnect delays: doubling from {@code min} up to {@code max}, each with ±20 % jitter so a
 * restart of PolarManager is not met by every client at the same instant. */
public final class Backoff {
    private final Duration min;
    private final Duration max;
    private Duration current;
    private Duration penalty;

    public Backoff(Duration min, Duration max) {
        this.min = min;
        this.max = max;
        this.current = min;
    }

    /** The next delay. */
    public synchronized Duration next() {
        Duration base;
        if (penalty != null) {
            base = penalty;
            penalty = null;
        } else {
            base = current;
            Duration doubled = current.multipliedBy(2);
            current = doubled.compareTo(max) > 0 ? max : doubled;
        }
        double factor = 0.8 + ThreadLocalRandom.current().nextDouble() * 0.4;
        return Duration.ofMillis(Math.max(1, (long) (base.toMillis() * factor)));
    }

    /** Back to {@code min} after a successful connection. */
    public synchronized void reset() {
        current = min;
        penalty = null;
    }

    /** The next delay is {@code delay} (a refused token is not fixed by retrying quickly). */
    public synchronized void penalize(Duration delay) {
        penalty = delay;
    }
}
