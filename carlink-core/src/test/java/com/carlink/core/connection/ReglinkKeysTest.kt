package com.carlink.core.connection

import android.view.KeyEvent
import com.carlink.core.settings.ReglinkKeyMap
import com.carlink.core.settings.WheelAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReglinkKeysTest {
    private val defaults = ReglinkKeyMap.defaults

    @Test fun theDefaultProjectionButtonsMapToStandardActions() {
        assertEquals(WheelAction.PREVIOUS, ReglinkKeys.action(65, defaults))
        assertEquals(WheelAction.NEXT, ReglinkKeys.action(66, defaults))
        assertEquals(WheelAction.PLAY, ReglinkKeys.action(69, defaults))
        assertEquals(WheelAction.PAUSE, ReglinkKeys.action(70, defaults))
        assertEquals(WheelAction.PLAY_PAUSE, ReglinkKeys.action(72, defaults))
        assertEquals(WheelAction.VOICE, ReglinkKeys.action(21, defaults))
        assertEquals(WheelAction.ANSWER, ReglinkKeys.action(22, defaults))
        assertEquals(WheelAction.HANG_UP, ReglinkKeys.action(23, defaults))

        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, WheelAction.PREVIOUS.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_MEDIA_NEXT, WheelAction.NEXT.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY, WheelAction.PLAY.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PAUSE, WheelAction.PAUSE.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, WheelAction.PLAY_PAUSE.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_CALL, WheelAction.ANSWER.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_ENDCALL, WheelAction.HANG_UP.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_VOICE_ASSIST, WheelAction.VOICE.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_SOFT_LEFT, WheelAction.LEFT.autoKeyCode)
        assertEquals(KeyEvent.KEYCODE_DPAD_CENTER, WheelAction.SELECT.autoKeyCode)
    }

    @Test fun theDriversMapDecidesWhichActionACodeDoes() {
        val map = mapOf(WheelAction.NEXT to 18, WheelAction.VOICE to 40)
        assertEquals(WheelAction.NEXT, ReglinkKeys.action(18, map))
        assertEquals(WheelAction.VOICE, ReglinkKeys.action(40, map))
        // A code the driver's map does not name (even a default one) stays with the stereo.
        assertNull(ReglinkKeys.action(65, map))
        // And a code the driver names is consumed even if it is one the stereo uses by default.
        assertNull(ReglinkKeys.action(18, defaults))
    }

    @Test fun modeIsLeftToTheStereoUnlessMapped() {
        // Code 18 stays unmapped by default so the Reglink head unit's own Mode handling receives it.
        assertNull(ReglinkKeys.action(18, defaults))
    }

    @Test fun volumePowerAndTheStereoSownKeysAreLeftAloneByDefault() {
        // Mode, volume, power, Source, Mute, Navi, Music, Radio, Settings, the app keys and the D-pad.
        for (code in listOf(18, 15, 16, 17, 19, 20, 24, 25, 26, 28, 31, 33, 40, 41, 42, 43, 48, 49, 60, 61, 62, 63, 64)) {
            assertNull("$code", ReglinkKeys.action(code, defaults))
        }
        assertNull(ReglinkKeys.action(0, defaults))
        assertNull(ReglinkKeys.action(1000, defaults))
    }

    @Test fun theRawCanBytesResolveToTheirReglinkCodes() {
        assertEquals(ReglinkKeys.VOICE, ReglinkCanKeys.rawCode(ReglinkCanKeys.VOICE_BYTE))
        assertEquals(ReglinkKeys.PHONE, ReglinkCanKeys.rawCode(ReglinkCanKeys.PHONE_A))
        assertEquals(ReglinkKeys.PHONE, ReglinkCanKeys.rawCode(ReglinkCanKeys.PHONE_B))
        assertEquals(ReglinkKeys.HANG_UP, ReglinkCanKeys.rawCode(ReglinkCanKeys.HANGUP_A))
        assertEquals(ReglinkKeys.HANG_UP, ReglinkCanKeys.rawCode(ReglinkCanKeys.HANGUP_B))
        assertEquals(ReglinkKeys.VOLUME_UP, ReglinkCanKeys.rawCode(ReglinkCanKeys.VOLUME_UP_BYTE))
        assertEquals(ReglinkKeys.VOLUME_DOWN, ReglinkCanKeys.rawCode(ReglinkCanKeys.VOLUME_DOWN_BYTE))
        assertNull(ReglinkCanKeys.rawCode(ReglinkCanKeys.RELEASE))
        assertNull(ReglinkCanKeys.rawCode(0x7F))
    }
}
