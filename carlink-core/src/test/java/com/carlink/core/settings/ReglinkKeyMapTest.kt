package com.carlink.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReglinkKeyMapTest {
    @Test fun nullMeansTheBuiltInDefaults() {
        assertEquals(ReglinkKeyMap.defaults, ReglinkKeyMap.effective(null))
        assertNull(ReglinkKeyMap.decode(null))
        assertEquals(WheelAction.PREVIOUS, ReglinkKeyMap.defaults.entries.first { it.value == 65 }.key)
        assertEquals(WheelAction.NEXT, ReglinkKeyMap.defaults.entries.first { it.value == 66 }.key)
        assertEquals(WheelAction.PLAY, ReglinkKeyMap.defaults.entries.first { it.value == 69 }.key)
        assertEquals(WheelAction.PAUSE, ReglinkKeyMap.defaults.entries.first { it.value == 70 }.key)
        assertEquals(WheelAction.PLAY_PAUSE, ReglinkKeyMap.defaults.entries.first { it.value == 72 }.key)
        assertEquals(WheelAction.VOICE, ReglinkKeyMap.defaults.entries.first { it.value == 21 }.key)
        assertEquals(WheelAction.ANSWER, ReglinkKeyMap.defaults.entries.first { it.value == 22 }.key)
        assertEquals(WheelAction.HANG_UP, ReglinkKeyMap.defaults.entries.first { it.value == 23 }.key)
    }

    @Test fun aStoredMapReplacesTheDefaultsAndRoundTrips() {
        val map = mapOf(WheelAction.VOICE to 40, WheelAction.NEXT to 66)
        assertEquals(map, ReglinkKeyMap.effective(map))
        assertEquals(map, ReglinkKeyMap.decode(ReglinkKeyMap.encode(map)))
    }

    @Test fun assignMovesACodeOffAnyOtherAction() {
        var keys = ReglinkKeyMap.assign(null, WheelAction.VOICE, 40)
        assertEquals(40, keys[WheelAction.VOICE])
        keys = ReglinkKeyMap.assign(keys, WheelAction.ANSWER, 40)
        assertEquals(40, keys[WheelAction.ANSWER])
        assertNull(keys[WheelAction.VOICE])
        // The other defaults are carried into the stored map, so only the changed ones differ.
        assertEquals(66, keys[WheelAction.NEXT])
        assertEquals(ReglinkKeyMap.defaults.size - 1, keys.size)
    }

    @Test fun anExistingDefaultCodeCanBeReassigned() {
        // Volume up (16) is unassigned by default, so it can be learned directly; Next (66) moves.
        val keys = ReglinkKeyMap.assign(null, WheelAction.LEFT, 16)
        assertEquals(16, keys[WheelAction.LEFT])
        val moved = ReglinkKeyMap.assign(keys, WheelAction.HOME, 66)
        assertEquals(66, moved[WheelAction.HOME])
        assertNull(moved[WheelAction.NEXT])
    }

    @Test fun clearLeavesTheButtonToTheStereo() {
        val keys = ReglinkKeyMap.clear(null, WheelAction.NEXT)
        assertNull(keys[WheelAction.NEXT])
        assertEquals(ReglinkKeyMap.defaults.size - 1, keys.size)
    }

    @Test fun emptyTextIsNothingAssignedAndBrokenEntriesAreDropped() {
        assertEquals(emptyMap<WheelAction, Int>(), ReglinkKeyMap.decode(""))
        assertEquals(mapOf(WheelAction.NEXT to 18), ReglinkKeyMap.decode("NEXT=18,ZOOM=5,VOICE=x,ANSWER=0,NEXT=19,NEXT=18"))
        // One code does one thing: the second action claiming it is dropped.
        assertEquals(mapOf(WheelAction.NEXT to 18), ReglinkKeyMap.decode("NEXT=18,VOICE=18"))
    }

    @Test fun knownButtonNamesMatchTheirCodes() {
        assertEquals(ReglinkButton.VOLUME_UP, ReglinkButton.of(16))
        assertEquals(ReglinkButton.VOLUME_DOWN, ReglinkButton.of(17))
        assertEquals(ReglinkButton.MODE, ReglinkButton.of(18))
        assertEquals(ReglinkButton.VOICE, ReglinkButton.of(21))
        assertEquals(ReglinkButton.PHONE, ReglinkButton.of(22))
        assertEquals(ReglinkButton.HANG_UP, ReglinkButton.of(23))
        assertEquals(ReglinkButton.PREVIOUS, ReglinkButton.of(65))
        assertEquals(ReglinkButton.NEXT, ReglinkButton.of(66))
        assertEquals(ReglinkButton.PLAY, ReglinkButton.of(69))
        assertEquals(ReglinkButton.PAUSE, ReglinkButton.of(70))
        assertEquals(ReglinkButton.PLAY_PAUSE, ReglinkButton.of(72))
        assertNull(ReglinkButton.of(99))
    }
}
