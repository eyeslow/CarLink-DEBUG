package com.carlink.core.connection

/**
 * Deduplicates one physical Reglink button press that arrives on two paths: the stock script's
 * KeyService events (DOWN / HOLD / UP) and, on a Raise Mazda adapter, the raw CANBox byte. Both
 * paths resolve to the same Reglink code (voice 21, phone 22, hang up 23), so a press is tracked
 * per code: one path delivers it and the other path's events for that press are consumed.
 *
 * A press ends when the raw CANBox sends its release byte ([rawRelease]) or when the script's UP
 * has been seen ([scriptUp]); a genuine next press right after that is not swallowed. The
 * duplicate window only covers events of the other path trailing the delivered press by a little.
 * Called from the KeyService binder thread and the main thread, so every method is synchronized.
 * Pure, so it is unit tested.
 */
internal class ReglinkPressDedup {
    private class CodeState {
        var scriptActive = false
        var swallowScriptUp = false
        var lastScriptDownAt = 0L
        var rawHeld = false
        var lastRawDeliveredAt = 0L
    }

    private val states = mutableMapOf<Int, CodeState>()

    private fun state(code: Int): CodeState = states.getOrPut(code) { CodeState() }

    private fun recent(at: Long, now: Long): Boolean = at != 0L && now - at <= DUPLICATE_WINDOW_MILLIS

    /** A script DOWN for [code]: false when the raw path already delivered this press (consume it). */
    @Synchronized
    fun scriptDown(code: Int, now: Long): Boolean {
        val s = state(code)
        if (s.rawHeld || recent(s.lastRawDeliveredAt, now)) {
            s.swallowScriptUp = true
            return false
        }
        s.swallowScriptUp = false
        s.scriptActive = true
        s.lastScriptDownAt = now
        return true
    }

    /** A script UP for [code]: false when its DOWN was a duplicate consumed above (consume the UP too). */
    @Synchronized
    fun scriptUp(code: Int, now: Long): Boolean {
        val s = state(code)
        s.scriptActive = false
        if (s.swallowScriptUp) {
            s.swallowScriptUp = false
            s.lastRawDeliveredAt = 0L
            return false
        }
        return true
    }

    /** A script HOLD for [code]: false when the raw path already owns this press. */
    @Synchronized
    fun scriptHold(code: Int, now: Long): Boolean {
        val s = state(code)
        return !(s.swallowScriptUp || s.rawHeld || recent(s.lastRawDeliveredAt, now))
    }

    /** A raw CAN press for [code]: false when the script owns this press or it is a hold repeat. */
    @Synchronized
    fun rawPress(code: Int, now: Long): Boolean {
        val s = state(code)
        if (s.scriptActive || recent(s.lastScriptDownAt, now)) return false
        if (s.rawHeld) return false
        s.rawHeld = true
        s.lastRawDeliveredAt = now
        return true
    }

    /** The box's 0x00 release frame: the held raw button is up, so its next press is a new press. */
    @Synchronized
    fun rawRelease() {
        for (s in states.values) s.rawHeld = false
    }

    /** The session ended: forget any press in flight so the next connection starts clean. */
    @Synchronized
    fun reset() {
        states.clear()
    }

    companion object {
        /** How long a duplicate from the other path can trail the press that was delivered. */
        const val DUPLICATE_WINDOW_MILLIS = 500L
    }
}
