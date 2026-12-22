package com.carlink.core.settings

/**
 * Reglink head unit (`com.reglink.services`) steering-wheel and panel buttons: the Reglink key
 * code assigned to each [WheelAction], stored in [UnifiedSettings.reglinkKeys]. Reglink keys are
 * proprietary codes the stereo's `KeyService` dispatches to its key clients, not Android key
 * events, so they need their own table next to [WheelKeys].
 *
 * Null in [UnifiedSettings.reglinkKeys] means [defaults] (the built-in mapping). Once the driver
 * edits the Reglink buttons screen the whole map is stored, so an action absent from it is
 * deliberately left to the stereo. Any code the key service reports can be assigned, including
 * volume, Mode and the stereo's own keys: CarLink then consumes that press for the assigned
 * action. Pure, so it is unit tested.
 */
object ReglinkKeyMap {
    /** The built-in map: the projection keys CarLink handled before the driver could remap them. */
    val defaults: Map<WheelAction, Int> = mapOf(
        WheelAction.PREVIOUS to 65,
        WheelAction.NEXT to 66,
        WheelAction.PLAY to 69,
        WheelAction.PAUSE to 70,
        WheelAction.PLAY_PAUSE to 72,
        WheelAction.VOICE to 21,
        WheelAction.ANSWER to 22,
        WheelAction.HANG_UP to 23,
    )

    /** [keys] when stored, else [defaults]. */
    fun effective(keys: Map<WheelAction, Int>?): Map<WheelAction, Int> = keys ?: defaults

    /** [keys] with [code] for [action]; a code belongs to one action, so it leaves any other. */
    fun assign(keys: Map<WheelAction, Int>?, action: WheelAction, code: Int): Map<WheelAction, Int> =
        effective(keys).filterValues { it != code } + (action to code)

    /** [keys] without an assignment for [action]: the button goes back to the stereo. */
    fun clear(keys: Map<WheelAction, Int>?, action: WheelAction): Map<WheelAction, Int> =
        effective(keys) - action

    fun encode(keys: Map<WheelAction, Int>): String =
        keys.entries.joinToString(",") { "${it.key.name}=${it.value}" }

    /**
     * Unknown actions and broken entries (another version, a hand edit) are dropped, and so are
     * duplicate actions or codes so one button never does two things. A null text (never edited)
     * stays null and means [defaults]; an empty text is a map with nothing assigned.
     */
    fun decode(text: String?): Map<WheelAction, Int>? {
        if (text == null) return null
        val result = linkedMapOf<WheelAction, Int>()
        for (entry in text.split(',')) {
            val parts = entry.split('=')
            if (parts.size != 2) continue
            val action = WheelAction.entries.firstOrNull { it.name == parts[0] } ?: continue
            val code = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: continue
            if (action in result || result.containsValue(code)) continue
            result[action] = code
        }
        return result
    }
}

/** The named Reglink key codes (`com.reglink.common.KeyCodes`) the Settings sheet labels. */
enum class ReglinkButton(val code: Int) {
    VOLUME_UP(16),
    VOLUME_DOWN(17),
    MODE(18),
    VOICE(21),
    PHONE(22),
    HANG_UP(23),
    PREVIOUS(65),
    NEXT(66),
    PLAY(69),
    PAUSE(70),
    PLAY_PAUSE(72),
    ;

    companion object {
        fun of(code: Int): ReglinkButton? = entries.firstOrNull { it.code == code }
    }
}
