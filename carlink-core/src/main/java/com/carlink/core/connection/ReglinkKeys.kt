package com.carlink.core.connection

import com.carlink.core.settings.WheelAction

/**
 * The steering-wheel and panel keys of a Reglink head unit (`com.reglink.services`, e.g. the
 * MTK6580 CMENZX80-U1). They are **not** Android key events: `KeyService` dispatches these
 * proprietary codes to registered key clients. [ReglinkHeadUnit] turns each code the driver has
 * mapped to a [WheelAction] into the standard key each engine already handles.
 *
 * The named codes come from `com.reglink.common.KeyCodes`; the default assignment lives in
 * [com.carlink.core.settings.ReglinkKeyMap]. A code absent from the map is left to the stereo
 * (volume, power, source, Mode and its own app keys unless the driver maps them).
 */
internal object ReglinkKeys {
    const val PREVIOUS = 65
    const val NEXT = 66
    const val PLAY = 69
    const val PAUSE = 70
    const val PLAY_PAUSE = 72
    const val VOICE = 21
    const val PHONE = 22
    const val HANG_UP = 23

    /** The stereo's own volume keys, repeated by CarLink while held when they stay unassigned. */
    const val VOLUME_UP = 16
    const val VOLUME_DOWN = 17

    /** The action assigned to a Reglink code, or null when the stereo keeps that button. */
    fun action(code: Int, keys: Map<WheelAction, Int>): WheelAction? =
        keys.entries.firstOrNull { it.value == code }?.key
}
