package com.carlink.core.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.EventLog
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.airplay.CarPlayMediaButton

/**
 * A Reglink head unit (`com.reglink.services`; MTK6580, CMENZX80-U1, …) sends its steering-wheel
 * and panel buttons as proprietary Reglink key codes, not as Android key events. `reglink_services`
 * exposes an exported `DroidCarService` (no permission) whose `Key` service takes background key
 * clients; the stock CarPlay/AA glue in `reglink3rdsdkhost` is one such client.
 *
 * [ReglinkHeadUnit] registers as one only while CarLink has a projection session, translates the
 * projection-relevant codes to the standard keys each engine already handles, and consumes exactly
 * those. Volume, power, source, radio/navigation and the stereo's own app keys return false, so the
 * head unit keeps its normal behaviour.
 */
internal class ReglinkHeadUnit private constructor(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var engine: Engine? = null
    private var connection: ServiceConnection? = null
    private var keyService: IBinder? = null
    private var keyClient: IBinder? = null
    private var callback: Binder? = null
    private var canBoxService: IBinder? = null
    private var canBoxCallback: Binder? = null

    /** The pending single Mode press, cancelled by a second press inside the double-press window. */
    private var pendingModeTap: Runnable? = null
    private var lastModeTapAt = 0L

    /** The Next/Previous seek currently held on the engine, released on key-up or session end. */
    @Volatile private var heldSeek: HeldSeek? = null

    /**
     * The Siri button's CarPlay gestures: a tap opens Siri (after the double-press window), a hold
     * opens the navigation screen, and a double press opens the now-playing screen.
     */
    private var pendingVoiceTap: Runnable? = null
    private var voiceHold: Runnable? = null
    private var voiceDown = false
    /** Swallows the repeat frames of a press already answered by a hold or a double press. */
    private var voiceIgnoreUntil = 0L

    /** A held volume button: CarLink presses the stereo's own volume key again on a timer. */
    private val volumeHold = ReglinkVolumeHold()
    private var volumeRepeat: Runnable? = null

    /** Raw-CAN voice/phone dedup, so the script and the raw fallback never act twice. */
    @Volatile private var lastRawPhoneAt = 0L
    @Volatile private var lastRawPhoneCode = 0
    @Volatile private var lastInternalPhoneAt = 0L
    @Volatile private var lastInternalPhoneCode = 0
    @Volatile private var lastRawVoiceAt = 0L
    @Volatile private var lastInternalVoiceAt = 0L

    /** No session: unregister and unbind. With a session: bind if not already bound. */
    fun engaged(engine: Engine?) {
        this.engine = engine
        if (engine == null) {
            cancelModeTap()
            cancelVoiceGestures()
            releaseHeldSeek()
            stopVolumeHold()
            disconnect()
        } else {
            connect()
        }
    }

    private fun connect() {
        if (engine == null || connection != null) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) = attach(service)
            override fun onServiceDisconnected(name: ComponentName?) = lost("disconnected")
            override fun onBindingDied(name: ComponentName?) = lost("binding died")
            override fun onNullBinding(name: ComponentName?) = lost("null binding")
        }
        connection = conn
        val bound = runCatching {
            app.bindService(Intent(ACTION).setPackage(PACKAGE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            connection = null
            note("bind failed")
        }
    }

    private fun attach(service: IBinder) {
        if (engine == null) { disconnect(); return }
        val key = runCatching { service.getService(BINDER_KEY) }.getOrNull()
        if (key != null) {
            val cb = KeyCallback()
            val client = runCatching { key.register(cb) }.getOrNull()
            if (client != null) {
                keyService = key
                keyClient = client
                callback = cb
                runCatching { key.linkToDeath(deathRecipient, 0) }
                runCatching { client.setId(CLIENT_ID) }
                runCatching { client.enableBackground(true) }
            } else {
                note("Key callback refused")
            }
        } else {
            note("no Key binder")
        }
        val canBox = runCatching { service.getService(BINDER_CANBOX) }.getOrNull()
        // The raw voice/phone bytes below are the Raise Mazda protocol's. Other Reglink CANBox
        // protocols may use type 0x12 differently, so listen only on a Mazda decoder (or this
        // known CMENZX80 unit when the decoder name is not readable).
        val mazda = canBox?.canBoxDecoder()?.contains("mazda", ignoreCase = true) == true ||
            Build.DISPLAY.contains("CMENZX80", ignoreCase = true)
        if (canBox != null && mazda) registerCanBox(canBox)
        note("services attached")
    }

    private fun registerCanBox(canBox: IBinder) {
        if (canBoxCallback != null) return
        val cb = CanBoxCallback()
        val reply = runCatching {
            canBox.transactCall(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_REGISTER) { writeStrongBinder(cb) }
        }.getOrNull()
        val registered = reply != null
        reply?.recycle()
        if (registered) {
            canBoxService = canBox
            canBoxCallback = cb
        } else {
            note("CANBox callback refused")
        }
    }

    private fun unregisterCanBox() {
        val canBox = canBoxService
        val cb = canBoxCallback
        if (canBox != null && cb != null) {
            runCatching {
                canBox.transactCall(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_UNREGISTER) { writeStrongBinder(cb) }?.recycle()
            }
        }
        canBoxService = null
        canBoxCallback = null
    }

    private fun lost(why: String) {
        if (connection == null) return
        releaseHeldSeek()
        cancelVoiceGestures()
        stopVolumeHold()
        unregisterCanBox()
        note(why)
        keyService = null
        keyClient = null
        callback = null
        val conn = connection
        connection = null
        if (conn != null) runCatching { app.unbindService(conn) }
        if (engine != null) main.postDelayed({ connect() }, RECONNECT_MILLIS)
    }

    private fun disconnect() {
        releaseHeldSeek()
        cancelVoiceGestures()
        stopVolumeHold()
        unregisterCanBox()
        val key = keyService
        val cb = callback
        if (key != null && cb != null) runCatching { key.unregister(cb) }
        if (key != null) runCatching { key.unlinkToDeath(deathRecipient, 0) }
        keyService = null
        keyClient = null
        callback = null
        val conn = connection
        connection = null
        if (conn != null) runCatching { app.unbindService(conn) }
    }

    private val deathRecipient = IBinder.DeathRecipient {
        main.post {
            releaseHeldSeek()
            cancelVoiceGestures()
            stopVolumeHold()
            unregisterCanBox()
            note("service died")
            keyService = null
            keyClient = null
            callback = null
            if (engine != null) {
                val conn = connection
                connection = null
                if (conn != null) runCatching { app.unbindService(conn) }
                main.postDelayed({ connect() }, RECONNECT_MILLIS)
            }
        }
    }

    private inner class KeyCallback : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != TRANSACTION_KEY_CALLBACK) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK_DESCRIPTOR)
            val event = readEvent(data)
            val handled = event != null && onKey(event)
            if (reply != null) {
                reply.writeNoException()
                reply.writeInt(if (handled) 1 else 0)
            }
            return true
        }
    }

    private inner class CanBoxCallback : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == 2) { // connection state
                data.enforceInterface(CANBOX_CALLBACK_DESCRIPTOR)
                data.readInt()
                reply?.writeNoException()
                return true
            }
            if (code != 1) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CANBOX_CALLBACK_DESCRIPTOR)
            if (data.readInt() != 0) {
                val type = data.readInt()
                val payload = data.createByteArray()
                if (payload != null && payload.isNotEmpty()) main.post { onCanFrame(type, payload) }
            }
            reply?.writeNoException()
            return true
        }
    }

    /** Reads `com.reglink.parcel.KeyEvent.writeToParcel()`; null for an empty event. */
    private fun readEvent(data: Parcel): ReglinkEvent? {
        if (data.readInt() == 0) return null
        val code = data.readInt()
        val action = data.readByte().toInt() and 0xFF
        data.readLong() // timestamp
        data.readInt() // handleCount
        data.readByte() // from
        val holdTime = data.readInt()
        data.readInt() // modelKey
        data.readString() // stringKey
        return ReglinkEvent(code, action, holdTime)
    }

    /**
     * Called on the Binder thread. Decide and answer at once; the engine work is posted to the main
     * thread. A Next/Previous hold becomes an engine seek; other long presses are left to the head
     * unit.
     */
    private fun onKey(event: ReglinkEvent): Boolean {
        val action = ReglinkKeys.action(event.code) ?: return false
        val engine = engine ?: return false
        // The stock script also turns the phone aliases into 22/23. If the raw CAN path handled
        // that press first, consume the duplicate; if the script got there first, the raw path
        // sees lastInternalPhoneAt and does nothing.
        val now = SystemClock.uptimeMillis()
        if (action == ReglinkKeyAction.ANSWER || action == ReglinkKeyAction.HANG_UP) {
            val code = if (action == ReglinkKeyAction.ANSWER) ReglinkKeys.PHONE else ReglinkKeys.HANG_UP
            if (now - lastRawPhoneAt <= CAN_DEDUP_MILLIS && lastRawPhoneCode == code) return true
            lastInternalPhoneAt = now
            lastInternalPhoneCode = code
        }
        // Only the press is deduped: a release must still reach the gesture that the other path
        // started, or a tap would never open Siri.
        if (action == ReglinkKeyAction.VOICE && event.action == ACTION_DOWN) {
            if (now - lastRawVoiceAt <= CAN_DEDUP_MILLIS) return true
            lastInternalVoiceAt = now
        }
        // Mode is CarLink's own only where the host can handle it; otherwise the stereo's own
        // modeSwitch must keep it.
        if (action == ReglinkKeyAction.MODE &&
            !runCatching { CarLinkCore.config.host.canHandleModeKey(app) }.getOrDefault(false)) {
            return false
        }
        val shortPress = event.holdTime == 0
        when (event.action) {
            ACTION_DOWN -> {
                // Next/Previous wait for the release: a tap becomes one click, a hold becomes a seek.
                if (action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) return true
                // The Siri button waits for its release, its hold and a possible second press.
                if (action == ReglinkKeyAction.VOICE && engine == Engine.CARPLAY) {
                    main.post { voicePress() }
                    return true
                }
                // Android Auto keys are an explicit down/up pair; CarPlay takes one HID press.
                if (engine == Engine.ANDROID_AUTO && action.forEngineKey()) main.post { sendAap(action, down = true) }
                return true
            }
            ACTION_UP -> {
                val seek = heldSeek
                if (seek != null && seek.action == action) {
                    heldSeek = null
                    main.post { stopSeek(seek) }
                    return true
                }
                if ((action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) &&
                    engine == Engine.ANDROID_AUTO) {
                    main.post {
                        sendAap(action, down = true)
                        sendAap(action, down = false)
                    }
                    return true
                }
                if (action == ReglinkKeyAction.VOICE && engine == Engine.CARPLAY) {
                    main.post { voiceRelease() }
                    return true
                }
                if (action == ReglinkKeyAction.MODE && shortPress) main.post { onModeTap() }
                else main.post { deliver(engine, action, shortPress) }
                return true
            }
            ACTION_HOLD -> {
                if (action == ReglinkKeyAction.PREVIOUS || action == ReglinkKeyAction.NEXT) {
                    if (event.holdTime >= SEEK_HOLD_MILLIS && heldSeek == null) {
                        val seek = HeldSeek(engine, action)
                        heldSeek = seek
                        main.post { startSeek(seek) }
                    }
                    return true // replace the stereo's own no-op MediaHub fast_forward command
                }
                // A hold is not the first half of a double press: let the stereo's own mute run and
                // drop any pending single source cycle.
                if (action == ReglinkKeyAction.MODE) main.post { cancelModeTap(); lastModeTapAt = 0L }
                return false
            }
            else -> return false
        }
    }

    /** A raw Raise Mazda CAN frame: the voice byte, its release, the phone aliases and volume timing. */
    private fun onCanFrame(type: Int, payload: ByteArray) {
        if (type != ReglinkCanKeys.TYPE || payload.isEmpty()) return
        val byte = payload[0].toInt() and 0xFF
        if (ReglinkCanKeys.isVoice(byte)) {
            handleRawVoice(down = true)
            return
        }
        if (byte == ReglinkCanKeys.RELEASE) {
            handleRawVoice(down = false)
            stopVolumeHold()
            return
        }
        ReglinkCanKeys.volumeKey(byte)?.let(::startVolumeHold)
        ReglinkCanKeys.phoneAction(byte)?.let(::handleRawPhone)
    }

    /**
     * The box sends one press frame and one repeat frame, and the stock script turns each into a
     * single step, so a long hold barely moves the volume. The key stays with the stereo: CarLink
     * presses the stereo's own volume key again on a timer, so the stereo steps its own volume and
     * draws its own overlay.
     */
    private fun startVolumeHold(keyCode: Int) {
        if (!volumeHold.press(keyCode, SystemClock.uptimeMillis())) return
        note("volume hold ${if (keyCode == ReglinkKeys.VOLUME_UP) "up" else "down"}")
        scheduleVolumeRepeat(VOLUME_REPEAT_START_MILLIS)
    }

    private fun scheduleVolumeRepeat(delayMillis: Long) {
        volumeRepeat?.let { main.removeCallbacks(it) }
        val step = Runnable {
            volumeRepeat = null
            val key = volumeHold.keyCode ?: return@Runnable
            if (volumeHold.expired(SystemClock.uptimeMillis())) {
                volumeHold.release()
                note("volume hold stopped after ${ReglinkVolumeHold.MAX_HOLD_MILLIS / 1_000} s")
                return@Runnable
            }
            if (!injectVolumeKey(key)) {
                volumeHold.release()
                note("volume hold stopped: KeyService refused the key")
                return@Runnable
            }
            scheduleVolumeRepeat(VOLUME_REPEAT_MILLIS)
        }
        volumeRepeat = step
        main.postDelayed(step, delayMillis)
    }

    private fun stopVolumeHold() {
        volumeHold.release() ?: return
        volumeRepeat?.let { main.removeCallbacks(it) }
        volumeRepeat = null
        note("volume hold ended")
    }

    /** One down/up press of the stereo's own volume key through its KeyService, as the script does. */
    private fun injectVolumeKey(code: Int): Boolean {
        val key = keyService ?: return false
        return key.sendKey(code, ACTION_DOWN) && key.sendKey(code, ACTION_UP)
    }

    /**
     * The stock script drops the voice byte, so this raw frame is the only press CarPlay sees.
     * A release byte ends it; Android Auto keeps one Assistant per press and takes no gestures.
     */
    private fun handleRawVoice(down: Boolean) {
        val engine = engine ?: return
        if (engine == Engine.ANDROID_AUTO) {
            if (!down) return
            val now = SystemClock.uptimeMillis()
            if (now - lastInternalVoiceAt <= CAN_DEDUP_MILLIS) return
            if (now - lastRawVoiceAt <= CAN_DEDUP_MILLIS) return
            lastRawVoiceAt = now
            deliver(engine, ReglinkKeyAction.VOICE, shortPress = true)
            return
        }
        if (down) {
            val now = SystemClock.uptimeMillis()
            if (now - lastInternalVoiceAt <= CAN_DEDUP_MILLIS) return
            if (now - lastRawVoiceAt <= CAN_DEDUP_MILLIS) return
            lastRawVoiceAt = now
            voicePress()
        } else {
            voiceRelease()
        }
    }

    /**
     * CarPlay's Siri button has three gestures: a tap opens the CarPlay home screen, a hold opens
     * Siri, and a double press opens the now-playing screen (the car's Home and Media buttons).
     */
    private fun voicePress() {
        if (engine != Engine.CARPLAY) return
        val now = SystemClock.uptimeMillis()
        if (now < voiceIgnoreUntil) return
        val pending = pendingVoiceTap
        if (pending != null) {
            main.removeCallbacks(pending)
            pendingVoiceTap = null
            cancelVoiceHold()
            // Swallow any repeat frames until the release; the release re-arms the button.
            voiceIgnoreUntil = Long.MAX_VALUE
            openCarPlayScreen(CARPLAY_MEDIA_URL, "Media")
            return
        }
        if (voiceDown) return // a repeat of the frame for the press already being timed
        voiceDown = true
        cancelVoiceHold()
        val hold = Runnable {
            voiceHold = null
            if (!voiceDown) return@Runnable
            voiceDown = false
            // Swallow any repeat frames until the release; the release re-arms the button.
            voiceIgnoreUntil = Long.MAX_VALUE
            if (!CarPlayHostIntegration.requestSiri()) note("Siri not sent")
        }
        voiceHold = hold
        main.postDelayed(hold, VOICE_HOLD_MILLIS)
    }

    private fun voiceRelease() {
        // A release re-arms the raw path: the next press is a new press, not a duplicate of the
        // one that just ended. Without this the 2 s cross-path dedup swallows a double press.
        lastRawVoiceAt = 0L
        cancelVoiceHold()
        if (!voiceDown) {
            // The release of a press already answered by a hold or a double press: its repeat
            // frames are over, so the next real press may act at once.
            voiceIgnoreUntil = 0L
            return
        }
        voiceDown = false
        // Wait out the double-press window before pressing CarPlay's Home button; a second press
        // replaces it with the now-playing screen.
        val tap = Runnable {
            pendingVoiceTap = null
            if (!CarPlayHostIntegration.requestCarPlayHome()) note("Home not sent")
        }
        pendingVoiceTap = tap
        main.postDelayed(tap, DOUBLE_PRESS_MILLIS)
    }

    private fun cancelVoiceHold() {
        voiceHold?.let { main.removeCallbacks(it) }
        voiceHold = null
    }

    private fun cancelVoiceGestures() {
        pendingVoiceTap?.let { main.removeCallbacks(it) }
        pendingVoiceTap = null
        cancelVoiceHold()
        voiceDown = false
        voiceIgnoreUntil = 0L
    }

    private fun openCarPlayScreen(url: String, label: String) {
        if (engine != Engine.CARPLAY) return
        if (!CarPlayHostIntegration.requestCarPlayScreen(url)) {
            note("$label not sent to CarPlay")
        } else {
            note("$label shortcut sent to CarPlay")
        }
    }

    private fun handleRawPhone(action: ReglinkKeyAction) {
        val engine = engine ?: return
        val code = if (action == ReglinkKeyAction.ANSWER) ReglinkKeys.PHONE else ReglinkKeys.HANG_UP
        val now = SystemClock.uptimeMillis()
        if (now - lastInternalPhoneAt <= CAN_DEDUP_MILLIS && lastInternalPhoneCode == code) return
        if (now - lastRawPhoneAt <= CAN_DEDUP_MILLIS && lastRawPhoneCode == code) return
        lastRawPhoneAt = now
        lastRawPhoneCode = code
        when (engine) {
            Engine.CARPLAY -> {
                val sent = if (action == ReglinkKeyAction.ANSWER) deliverAnswer() else CarPlayHostIntegration.endCall()
                if (!sent) note("$action not sent to CarPlay")
            }
            Engine.ANDROID_AUTO -> {
                sendAap(action, down = true)
                sendAap(action, down = false)
            }
        }
    }

    /**
     * The wheel's accept key: answer the ringing call (hook switch), or, when the iPhone has no
     * call at all, open its recent calls in CarPlay. True when CarPlay took the action.
     */
    private fun deliverAnswer(): Boolean =
        if (CarPlayHostIntegration.callActive()) {
            CarPlayHostIntegration.answerCall()
        } else if (CarPlayHostIntegration.requestCarPlayScreen(CARPLAY_PHONE_URL)) {
            note("no call: Phone recents sent to CarPlay")
            true
        } else {
            false
        }

    /** Presses Fast Forward/Rewind on the active engine for a Next/Previous long press. */
    private fun startSeek(seek: HeldSeek) {
        if (heldSeek !== seek) return // released before this posted press ran
        when (seek.engine) {
            Engine.CARPLAY -> {
                val index = if (seek.action == ReglinkKeyAction.NEXT) CarPlayMediaButton.FAST_FORWARD else CarPlayMediaButton.REWIND
                if (!CarPlayHostIntegration.holdMediaButton(index)) note("CarPlay seek not sent")
            }
            Engine.ANDROID_AUTO -> sendAapKey(seekKeyCode(seek.action), down = true)
        }
    }

    /** Releases the key [startSeek] pressed. */
    private fun stopSeek(seek: HeldSeek) {
        when (seek.engine) {
            Engine.CARPLAY -> if (!CarPlayHostIntegration.releaseMediaButton()) note("CarPlay seek release not sent")
            Engine.ANDROID_AUTO -> sendAapKey(seekKeyCode(seek.action), down = false)
        }
    }

    private fun releaseHeldSeek() {
        val seek = heldSeek ?: return
        heldSeek = null
        stopSeek(seek)
    }

    private fun seekKeyCode(action: ReglinkKeyAction): Int =
        if (action == ReglinkKeyAction.NEXT) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND

    /**
     * One short Mode press runs the source cycle; a second inside [DOUBLE_PRESS_MILLIS] cancels
     * that and toggles the floating button instead. Runs on the main thread.
     */
    private fun onModeTap() {
        val now = SystemClock.uptimeMillis()
        if (now - lastModeTapAt <= DOUBLE_PRESS_MILLIS) {
            cancelModeTap()
            lastModeTapAt = 0L
            runCatching { CarLinkCore.config.host.onFloatingSwitcherToggle(app) }
            return
        }
        lastModeTapAt = now
        val single = Runnable {
            pendingModeTap = null
            lastModeTapAt = 0L
            runCatching { CarLinkCore.config.host.onModeKey(app) }
        }
        pendingModeTap = single
        main.postDelayed(single, DOUBLE_PRESS_MILLIS)
    }

    private fun cancelModeTap() {
        pendingModeTap?.let { main.removeCallbacks(it) }
        pendingModeTap = null
    }

    private fun deliver(engine: Engine, action: ReglinkKeyAction, shortPress: Boolean) {
        when (action) {
            ReglinkKeyAction.MODE -> return
            ReglinkKeyAction.VOICE -> {
                if (engine == Engine.ANDROID_AUTO && shortPress) {
                    app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
                        .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_VOICE))
                }
                return
            }
            else -> Unit
        }
        if (engine == Engine.CARPLAY) {
            if (!shortPress) return
            val sent = when (action) {
                ReglinkKeyAction.PREVIOUS -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PREVIOUS)
                ReglinkKeyAction.NEXT -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.NEXT)
                ReglinkKeyAction.PLAY_PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
                ReglinkKeyAction.PLAY -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY)
                ReglinkKeyAction.PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PAUSE)
                ReglinkKeyAction.ANSWER -> deliverAnswer()
                ReglinkKeyAction.HANG_UP -> CarPlayHostIntegration.endCall()
                ReglinkKeyAction.VOICE, ReglinkKeyAction.MODE -> false
            }
            if (!sent) note("$action not sent to CarPlay")
        } else {
            sendAap(action, down = false)
        }
    }

    private fun sendAap(action: ReglinkKeyAction, down: Boolean) {
        val keyCode = ReglinkKeys.androidKeyCode(action) ?: return
        sendAapKey(keyCode, down)
    }

    private fun sendAapKey(keyCode: Int, down: Boolean) {
        app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
            .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
            .putExtra(AaProtocol.EXTRA_KEY_CODE, keyCode)
            .putExtra(AaProtocol.EXTRA_KEY_DOWN, down))
    }

    private fun ReglinkKeyAction.forEngineKey(): Boolean = ReglinkKeys.androidKeyCode(this) != null

    private fun note(message: String) {
        Log.i(TAG, message)
        EventLog.add("CarLink", "Reglink SWC: $message")
    }

    private data class ReglinkEvent(val code: Int, val action: Int, val holdTime: Int)
    private data class HeldSeek(val engine: Engine, val action: ReglinkKeyAction)

    companion object {
        private const val TAG = "CarLink-Reglink"
        private const val PACKAGE = "com.reglink.services"
        private const val ACTION = "com.reglink.action.DroidCarService"
        private const val CLIENT_ID = "carlink"
        private const val RECONNECT_MILLIS = 1_000L
        private const val DOUBLE_PRESS_MILLIS = 400L
        private const val SEEK_HOLD_MILLIS = 600L
        private const val VOICE_HOLD_MILLIS = 600L
        private const val CAN_DEDUP_MILLIS = 2_000L

        /** A held volume button: first extra press after 500 ms, then one every 180 ms. */
        private const val VOLUME_REPEAT_START_MILLIS = 500L
        private const val VOLUME_REPEAT_MILLIS = 180L

        /** The screen CarPlay's own Media shortcut button opens. */
        private const val CARPLAY_MEDIA_URL = "nowplaying://"

        /** The iPhone's Phone app, on its recent-calls list (what other CarPlay cars' TEL key opens). */
        private const val CARPLAY_PHONE_URL = "mobilephone-recents://"

        private const val ACTION_DOWN = 1
        private const val ACTION_UP = 3
        private const val ACTION_HOLD = 5

        private const val BINDER_KEY = "Key"
        private const val BINDER_CANBOX = "CANBox"
        private const val DROID_DESCRIPTOR = "com.reglink.services.IDroidService"
        private const val KEY_DESCRIPTOR = "com.reglink.services.IKeyService"
        private const val CLIENT_DESCRIPTOR = "com.reglink.services.IKeyClient"
        private const val CALLBACK_DESCRIPTOR = "com.reglink.services.IKeyCallback"
        private const val CANBOX_DESCRIPTOR = "com.reglink.services.canbox.ICANBoxService"
        private const val CANBOX_CALLBACK_DESCRIPTOR = "com.reglink.services.canbox.ICANBoxCallback"

        private const val TRANSACTION_GET_SERVICE = 2
        private const val TRANSACTION_REGISTER = 5
        private const val TRANSACTION_UNREGISTER = 6
        private const val TRANSACTION_SET_ID = 1
        private const val TRANSACTION_ENABLE_BACKGROUND = 4
        private const val TRANSACTION_KEY_CALLBACK = 1
        private const val TRANSACTION_KEY_SEND = 1
        private const val TRANSACTION_CANBOX_REGISTER = 1
        private const val TRANSACTION_CANBOX_UNREGISTER = 2
        private const val TRANSACTION_CANBOX_DECODER = 10

        /**
         * A Reglink head unit: `com.reglink.services` is installed as a system app (or its system
         * update) with the system UID. A user-installed package with that name is not enough.
         */
        fun present(context: Context): Boolean = runCatching {
            val info = context.packageManager.getApplicationInfo(PACKAGE, 0)
            info.uid == Process.SYSTEM_UID &&
                info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)

        fun createIfPresent(context: Context): ReglinkHeadUnit? =
            if (present(context)) ReglinkHeadUnit(context.applicationContext) else null

        private fun IBinder.getService(name: String): IBinder? = transactCall(DROID_DESCRIPTOR, TRANSACTION_GET_SERVICE) {
            writeString(name)
        }?.let { reply ->
            try {
                reply.readStrongBinder()
            } finally {
                reply.recycle()
            }
        }

        private fun IBinder.canBoxDecoder(): String? =
            transactCall(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_DECODER) {}?.let { reply ->
                try {
                    reply.readString()
                } finally {
                    reply.recycle()
                }
            }

        private fun IBinder.register(callback: IBinder): IBinder? =
            transactCall(KEY_DESCRIPTOR, TRANSACTION_REGISTER) { writeStrongBinder(callback) }?.let { reply ->
                try {
                    reply.readStrongBinder()
                } finally {
                    reply.recycle()
                }
            }

        private fun IBinder.unregister(callback: IBinder) {
            transactCall(KEY_DESCRIPTOR, TRANSACTION_UNREGISTER) { writeStrongBinder(callback) }?.recycle()
        }

        private fun IBinder.setId(id: String) {
            transactCall(CLIENT_DESCRIPTOR, TRANSACTION_SET_ID) { writeString(id) }?.recycle()
        }

        private fun IBinder.enableBackground(enabled: Boolean) {
            transactCall(CLIENT_DESCRIPTOR, TRANSACTION_ENABLE_BACKGROUND) {
                writeInt(if (enabled) 1 else 0)
            }?.recycle()
        }

        /**
         * Injects a firmware key the way the model scripts do: the same parcel the Reglink CANBox
         * tester proved on the car (`KeyEvent` presence marker, code, action, `from = 1`).
         */
        private fun IBinder.sendKey(code: Int, action: Int): Boolean {
            val reply = transactCall(KEY_DESCRIPTOR, TRANSACTION_KEY_SEND) {
                writeInt(1) // KeyEvent typed-object presence marker
                writeInt(code)
                writeByte(action.toByte())
                writeLong(System.currentTimeMillis())
                writeInt(0) // handleCount
                writeByte(1) // from: the model scripts' value
                writeInt(0) // holdTime
                writeInt(0) // modelKey
                writeString(null) // stringKey
            } ?: return false
            reply.recycle()
            return true
        }

        /**
         * One synchronous call in the interface's own proxy layout. The returned reply still carries
         * the caller's data (a binder or an int); the caller recycles it.
         */
        private inline fun IBinder.transactCall(
            descriptor: String,
            code: Int,
            write: Parcel.() -> Unit,
        ): Parcel? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(descriptor)
                data.write()
                if (!transact(code, data, reply, 0)) {
                    reply.recycle()
                    null
                } else {
                    reply.readException()
                    reply
                }
            } catch (e: Exception) {
                Log.w(TAG, "Reglink $descriptor/$code failed: ${e.javaClass.simpleName}", e)
                reply.recycle()
                null
            } finally {
                data.recycle()
            }
        }
    }
}
