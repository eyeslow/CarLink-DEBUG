package com.carlink.core.connection

/**
 * Raw Raise/Reglink Mazda CAN key frames (the `raise_mazda` script): data type `0x12`, first data
 * byte is the key. The stock script maps Next/Prev/Vol/Phone but drops the steering-wheel voice
 * byte `0x08`; CarLink reads the same frames through the exported CANBox callback.
 *
 * Only the voice byte and the two phone aliases are mapped here. The script already turns the other
 * bytes into normal Reglink keys, so mapping them raw would act twice.
 */
internal object ReglinkCanKeys {
    const val TYPE = 0x12
    const val VOICE_BYTE = 0x08
    const val PHONE_A = 0x30
    const val HANGUP_A = 0x31
    const val PHONE_B = 0x17
    const val HANGUP_B = 0x18

    fun isVoice(byte: Int): Boolean = byte == VOICE_BYTE

    /** Both the byte this unit sends (0x30/0x31) and the script's other aliases (0x17/0x18). */
    fun phoneAction(byte: Int): ReglinkKeyAction? = when (byte) {
        PHONE_A, PHONE_B -> ReglinkKeyAction.ANSWER
        HANGUP_A, HANGUP_B -> ReglinkKeyAction.HANG_UP
        else -> null
    }
}
