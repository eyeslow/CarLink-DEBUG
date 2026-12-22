package com.carlink.core.connection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One Reglink press reported by both the stock script and the raw Mazda CANBox acts once. */
class ReglinkPressDedupTest {
    private val dedup = ReglinkPressDedup()

    @Test fun rawFirstSwallowsTheScriptsDownAndUpAndTheNextPressWorks() {
        assertTrue(dedup.rawPress(22, 1_000))
        assertFalse(dedup.scriptDown(22, 1_005))
        assertFalse(dedup.scriptUp(22, 1_050))
        dedup.rawRelease()
        assertTrue(dedup.rawPress(22, 1_200))
    }

    @Test fun scriptFirstSwallowsTheRawFrameUntilTheNextScriptPress() {
        assertTrue(dedup.scriptDown(22, 1_000))
        assertFalse(dedup.rawPress(22, 1_005))
        assertTrue(dedup.scriptUp(22, 1_050))
        // Within the duplicate window the raw frame belongs to neither new press; the script delivers it.
        assertFalse(dedup.rawPress(22, 1_200))
        assertTrue(dedup.scriptDown(22, 1_200))
        assertTrue(dedup.scriptUp(22, 1_250))
    }

    @Test fun aHeldRawPressIgnoresItsRepeatFramesUntilTheRelease() {
        assertTrue(dedup.rawPress(21, 1_000))
        assertFalse(dedup.rawPress(21, 2_000))
        dedup.rawRelease()
        assertTrue(dedup.rawPress(21, 2_050))
    }

    @Test fun scriptHoldAndUpAreConsumedWhenTheRawPathOwnsThePress() {
        assertTrue(dedup.rawPress(23, 1_000))
        assertFalse(dedup.scriptDown(23, 1_005))
        assertFalse(dedup.scriptHold(23, 1_400))
        assertFalse(dedup.scriptUp(23, 1_500))
        dedup.rawRelease()
        // Once that script UP has been consumed, a new script press works at once.
        assertTrue(dedup.scriptDown(23, 1_550))
    }

    @Test fun aStaleSwallowFlagDoesNotEatANewScriptPress() {
        // Raw voice press: the Mazda script drops the byte, so no script UP ever clears the flag.
        assertTrue(dedup.rawPress(21, 1_000))
        assertFalse(dedup.scriptDown(21, 1_010))
        dedup.rawRelease()
        assertTrue(dedup.scriptDown(21, 1_600))
        assertTrue(dedup.scriptUp(21, 1_650))
    }

    @Test fun codesAreDedupedSeparately() {
        assertTrue(dedup.rawPress(21, 1_000))
        assertTrue(dedup.scriptDown(22, 1_005))
        assertTrue(dedup.scriptUp(22, 1_050))
    }

    @Test fun resetForgetsAPressInFlight() {
        assertTrue(dedup.rawPress(22, 1_000))
        dedup.reset()
        assertTrue(dedup.rawPress(22, 1_005))
    }
}
