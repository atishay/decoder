package com.openipc.decoder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class TelnetRecoveryTest {
    private static TelnetRecovery.Policy policy(boolean enabled) {
        return new TelnetRecovery.Policy(enabled, "10.0.0.5", 23, "root", "secret",
                "reboot", 60, 600);
    }

    @Test public void disabledPolicyNeverReboots() {
        assertFalse(TelnetRecovery.shouldRecover(policy(false), 60_000, 0, -1));
    }

    @Test public void stallWindowMustElapse() {
        assertFalse(TelnetRecovery.shouldRecover(policy(true), 59_999, 0, -1));
        assertTrue(TelnetRecovery.shouldRecover(policy(true), 60_000, 0, -1));
    }

    @Test public void cooldownBlocksRepeatedRecovery() {
        assertFalse(TelnetRecovery.shouldRecover(policy(true), 60_000 + 599_999, 0, 60_000));
        assertTrue(TelnetRecovery.shouldRecover(policy(true), 60_000 + 600_000, 0, 60_000));
    }
}
