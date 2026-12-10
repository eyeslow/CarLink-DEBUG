package com.carlink.core.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReglinkCanKeysTest {
    @Test fun theSteeringWheelVoiceByteIsTheDropped08() {
        assertTrue(ReglinkCanKeys.isVoice(0x08))
        assertFalse(ReglinkCanKeys.isVoice(0x00))
        assertFalse(ReglinkCanKeys.isVoice(0x12))
    }

    @Test fun bothPhoneAliasPairsAreAccepted() {
        assertEquals(ReglinkKeyAction.ANSWER, ReglinkCanKeys.phoneAction(0x30))
        assertEquals(ReglinkKeyAction.HANG_UP, ReglinkCanKeys.phoneAction(0x31))
        assertEquals(ReglinkKeyAction.ANSWER, ReglinkCanKeys.phoneAction(0x17))
        assertEquals(ReglinkKeyAction.HANG_UP, ReglinkCanKeys.phoneAction(0x18))
        assertNull(ReglinkCanKeys.phoneAction(0x12))
        assertNull(ReglinkCanKeys.phoneAction(0x00))
    }
}
