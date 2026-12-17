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

    @Test fun theReleaseByteIsNotAPress() {
        assertEquals(0x00, ReglinkCanKeys.RELEASE)
        assertFalse(ReglinkCanKeys.isVoice(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.phoneAction(ReglinkCanKeys.RELEASE))
    }

    @Test fun theVolumeBytesCarryTheStereoSownKeys() {
        assertEquals(ReglinkKeys.VOLUME_UP, ReglinkCanKeys.volumeKey(0x14))
        assertEquals(ReglinkKeys.VOLUME_DOWN, ReglinkCanKeys.volumeKey(0x15))
        assertNull(ReglinkCanKeys.volumeKey(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.volumeKey(ReglinkCanKeys.VOICE_BYTE))
        // The stereo keeps the volume keys: CarLink maps neither code to an action.
        assertNull(ReglinkKeys.action(ReglinkKeys.VOLUME_UP))
        assertNull(ReglinkKeys.action(ReglinkKeys.VOLUME_DOWN))
    }
}
