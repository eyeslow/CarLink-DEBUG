package com.carlink.core.connection

/**
 * Raw Raise/Reglink Mazda CAN key frames (the `raise_mazda` script): data type `0x12`, first data
 * byte is the key. The stock script maps Next/Prev/Vol/Phone but drops the steering-wheel voice
 * byte `0x08`; CarLink reads the same frames through the exported CANBox callback.
 *
 * The voice byte and the two phone aliases become actions here. The volume bytes do not: the key
 * stays with the stereo, and CarLink only watches the frames to know when the button is held.
 * The script already turns the other bytes into normal Reglink keys, so mapping them raw would act
 * twice.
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
     * that key again, so the stereo keeps its overlay and step size.
     */
    fun volumeKey(byte: Int): Int? = when (byte) {
        VOLUME_UP_BYTE -> ReglinkKeys.VOLUME_UP
        VOLUME_DOWN_BYTE -> ReglinkKeys.VOLUME_DOWN
        else -> null
    }

    /** Both the byte this unit sends (0x30/0x31) and the script's other aliases (0x17/0x18). */
    fun phoneAction(byte: Int): ReglinkKeyAction? = when (byte) {
        PHONE_A, PHONE_B -> ReglinkKeyAction.ANSWER
        HANGUP_A, HANGUP_B -> ReglinkKeyAction.HANG_UP
        else -> null
    }
}
