package net.polarsystems.polarbridge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChannelWarningTest {
    @Test
    void nonStableChannelsWarnWithTheirName() {
        for (String ch : new String[] {"staging", "nightly", "rawhide"}) {
            String w = BridgeCore.channelWarning("mc3-" + ch).orElseThrow();
            assertTrue(w.contains(ch.toUpperCase()) && w.contains("not stable") && w.contains("reset"), w);
        }
    }

    @Test
    void stableShowsNothing() {
        for (String n : new String[] {"mc1", "survival", "staging-hub", "nightly", null}) {
            assertEquals(java.util.Optional.empty(), BridgeCore.channelWarning(n), String.valueOf(n));
        }
    }
}
