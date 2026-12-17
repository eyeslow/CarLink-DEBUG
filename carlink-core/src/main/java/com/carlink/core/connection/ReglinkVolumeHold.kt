package com.carlink.core.connection

/**
 * A held Reglink volume button. The Raise Mazda script turns the box's frames into single steps:
 * the press frame steps once, the box's own repeat frame about a second later steps again, and
 * then nothing arrives until the release, so a five-second hold moves the volume twice.
 *
 * [ReglinkHeadUnit] keeps the key with the stereo and presses that key again on a timer while the
 * hold lasts, so the stereo steps its own volume and draws its own overlay. This class only
 * remembers the press: which key is held, when it started (for the lost-release cap) and when the
 * box's repeat frame must not restart the hold.
 *
 * Pure state, no Android: the handler owns the timer.
 */
internal class ReglinkVolumeHold(private val maxHoldMillis: Long = MAX_HOLD_MILLIS) {
    /** The stereo volume key being held, or null when no volume button is down. */
    var keyCode: Int? = null
        private set

    private var startedAtMillis = 0L

    /**
     * A volume press frame. The first starts a hold and returns true; a repeat frame of the hold
     * already running returns false so it never restarts the timer.
     */
    fun press(keyCode: Int, now: Long): Boolean {
        if (this.keyCode != null) return false
        this.keyCode = keyCode
        startedAtMillis = now
        return true
    }

    /** True when the hold outlasted [maxHoldMillis], e.g. because its release frame was lost. */
    fun expired(now: Long): Boolean =
        keyCode != null && now - startedAtMillis >= maxHoldMillis

    /** Ends the hold; returns the key that was held, or null when none was. */
    fun release(): Int? = keyCode.also { keyCode = null }

    companion object {
        const val MAX_HOLD_MILLIS = 10_000L
    }
}
