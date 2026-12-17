package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReglinkVolumeHoldTest {
    @Test fun thePressStartsTheHoldAndTheBoxRepeatDoesNotRestartIt() {
        val hold = ReglinkVolumeHold()
        assertTrue(hold.press(ReglinkKeys.VOLUME_UP, now = 1_000))
        assertEquals(ReglinkKeys.VOLUME_UP, hold.keyCode)
        // The box's own repeat frame about a second later must not restart the delay.
        assertFalse(hold.press(ReglinkKeys.VOLUME_UP, now = 2_100))
        assertFalse(hold.press(ReglinkKeys.VOLUME_DOWN, now = 2_200))
        assertEquals(ReglinkKeys.VOLUME_UP, hold.keyCode)
    }

    @Test fun theReleaseEndsTheHoldOnce() {
        val hold = ReglinkVolumeHold()
        hold.press(ReglinkKeys.VOLUME_DOWN, now = 1_000)
        assertEquals(ReglinkKeys.VOLUME_DOWN, hold.release())
        assertNull(hold.keyCode)
        assertNull(hold.release())
        // The next press is a new hold.
        assertTrue(hold.press(ReglinkKeys.VOLUME_DOWN, now = 3_000))
    }

    @Test fun aLostReleaseEndsAtTheCap() {
        val hold = ReglinkVolumeHold(maxHoldMillis = 10_000)
        hold.press(ReglinkKeys.VOLUME_UP, now = 1_000)
        assertFalse(hold.expired(10_999))
        assertTrue(hold.expired(11_000))
        assertTrue(hold.release() != null)
        assertFalse(hold.expired(20_000))
    }

    @Test fun anIdleHoldNeverExpires() {
        val hold = ReglinkVolumeHold(maxHoldMillis = 10_000)
        assertFalse(hold.expired(Long.MAX_VALUE / 2))
        assertNull(hold.release())
    }
}
