package com.carlink.core.connection

import com.carlink.core.settings.ReglinkKeyMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReglinkCanKeysTest {
    private val defaults = ReglinkKeyMap.defaults

    @Test fun theSteeringWheelVoiceByteIsTheDropped08() {
        assertTrue(ReglinkCanKeys.isVoice(0x08))
        assertFalse(ReglinkCanKeys.isVoice(0x00))
        assertFalse(ReglinkCanKeys.isVoice(0x12))
        assertEquals(ReglinkKeys.VOICE, ReglinkCanKeys.rawCode(0x08))
    }

    @Test fun bothPhoneAliasPairsAreAccepted() {
        assertEquals(ReglinkKeys.PHONE, ReglinkCanKeys.phoneCode(0x30))
        assertEquals(ReglinkKeys.HANG_UP, ReglinkCanKeys.phoneCode(0x31))
        assertEquals(ReglinkKeys.PHONE, ReglinkCanKeys.phoneCode(0x17))
        assertEquals(ReglinkKeys.HANG_UP, ReglinkCanKeys.phoneCode(0x18))
        assertNull(ReglinkCanKeys.phoneCode(0x12))
        assertNull(ReglinkCanKeys.phoneCode(0x00))
    }

    @Test fun theReleaseByteIsNotAPress() {
        assertEquals(0x00, ReglinkCanKeys.RELEASE)
        assertFalse(ReglinkCanKeys.isVoice(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.phoneCode(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.rawCode(ReglinkCanKeys.RELEASE))
    }

    @Test fun theVolumeBytesCarryTheStereoSownKeys() {
        assertEquals(ReglinkKeys.VOLUME_UP, ReglinkCanKeys.volumeKey(0x14))
        assertEquals(ReglinkKeys.VOLUME_DOWN, ReglinkCanKeys.volumeKey(0x15))
        assertNull(ReglinkCanKeys.volumeKey(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.volumeKey(ReglinkCanKeys.VOICE_BYTE))
        // The stereo keeps the volume keys by default: CarLink maps neither code to an action.
        assertNull(ReglinkKeys.action(ReglinkKeys.VOLUME_UP, defaults))
        assertNull(ReglinkKeys.action(ReglinkKeys.VOLUME_DOWN, defaults))
    }
}
