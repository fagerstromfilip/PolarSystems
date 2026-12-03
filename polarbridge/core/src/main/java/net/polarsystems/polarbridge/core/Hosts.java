package net.polarsystems.polarbridge.core;

/** PolarManager is loopback only; PolarCraft refuses any other address. */
final class Hosts {
    private Hosts() {}

    static boolean isLoopback(String host) {
        return host != null
                && (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("[::1]") || host.equals("::1"));
    }
}
