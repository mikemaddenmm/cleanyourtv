package com.gathin.tvhome;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.tv.TvInputManager;
import org.junit.Test;

public class CecFollowTest {
    private static final int ON = TvInputManager.INPUT_STATE_CONNECTED;
    private static final int STANDBY = TvInputManager.INPUT_STATE_CONNECTED_STANDBY;
    private static final long NOW = 100_000;

    @Test public void aCecDeviceWakingWhileTheTvIsOnOpens() {
        assertTrue(CecFollow.shouldOpen(STANDBY, ON, true, true, NOW, 0, null));
        assertTrue(CecFollow.shouldOpen(null, ON, true, true, NOW, 0, null));
    }

    @Test public void onlyCecDevicesThatBecomeConnected() {
        assertFalse(CecFollow.shouldOpen(STANDBY, ON, false, true, NOW, 0, null));
        assertFalse(CecFollow.shouldOpen(ON, ON, true, true, NOW, 0, null));
        assertFalse(CecFollow.shouldOpen(ON, STANDBY, true, true, NOW, 0, null));
    }

    @Test public void leavesTheWakeToTheFirmware() {
        assertFalse(CecFollow.shouldOpen(STANDBY, ON, true, false, NOW, 0, null));
        assertFalse(CecFollow.shouldOpen(STANDBY, ON, true, true, NOW, NOW - 5_000, null));
    }

    @Test public void onceInTheRepeatWindow() {
        assertFalse(CecFollow.shouldOpen(STANDBY, ON, true, true, NOW, 0, NOW - 2_000));
        assertTrue(CecFollow.shouldOpen(STANDBY, ON, true, true, NOW, 0, NOW - CecFollow.REPEAT_MS));
    }
}
