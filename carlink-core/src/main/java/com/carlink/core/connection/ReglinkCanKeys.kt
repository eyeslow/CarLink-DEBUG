package com.carlink.core.connection

/**
 * Raw Raise/Reglink Mazda CAN key frames (the `raise_mazda` script): data type `0x12`, first data
 * byte is the key. The stock script maps Next/Prev/Vol/Phone but drops the steering-wheel voice
 * byte `0x08`; CarLink reads the same frames through the exported CANBox callback.
 *
 * The raw bytes resolve to their Reglink key codes ([rawCode]) so the driver's button mapping
 * ([ReglinkKeys.action]) applies to them too. The script also turns the phone aliases and volume
 * bytes into normal Reglink keys, so the raw path only acts where the script drops the press
 * (voice) or where it doubles the same press (the phone aliases, deduplicated in ReglinkHeadUnit).
 */
internal object ReglinkCanKeys {
    const val TYPE = 0x12
    /** Sent when any wheel button is released; it is what ends a held voice press. */
    const val RELEASE = 0x00
    const val VOICE_BYTE = 0x08
    const val PHONE_A = 0x30
    const val HANGUP_A = 0x31
    const val PHONE_B = 0x17
    const val HANGUP_B = 0x18
    const val VOLUME_UP_BYTE = 0x14
    const val VOLUME_DOWN_BYTE = 0x15

    fun isVoice(byte: Int): Boolean = byte == VOICE_BYTE

    /**
     * The stereo's own volume key for a raw volume byte. The script already steps the volume once
     * per frame; CarLink watches the same frames to know how long the button is held and presses
     * that key again, so the stereo keeps its overlay and step size. Only while that code is left
     * unassigned in the driver's map.
     */
    fun volumeKey(byte: Int): Int? = when (byte) {
        VOLUME_UP_BYTE -> ReglinkKeys.VOLUME_UP
        VOLUME_DOWN_BYTE -> ReglinkKeys.VOLUME_DOWN
        else -> null
    }

    /** Both the byte this unit sends (0x30/0x31) and the script's other aliases (0x17/0x18). */
    fun phoneCode(byte: Int): Int? = when (byte) {
        PHONE_A, PHONE_B -> ReglinkKeys.PHONE
        HANGUP_A, HANGUP_B -> ReglinkKeys.HANG_UP
        else -> null
    }

    /** The Reglink key code for any raw key byte CarLink knows (used for both keys and learning). */
    fun rawCode(byte: Int): Int? = when (byte) {
        VOICE_BYTE -> ReglinkKeys.VOICE
        VOLUME_UP_BYTE -> ReglinkKeys.VOLUME_UP
        VOLUME_DOWN_BYTE -> ReglinkKeys.VOLUME_DOWN
        else -> phoneCode(byte)
    }
}
