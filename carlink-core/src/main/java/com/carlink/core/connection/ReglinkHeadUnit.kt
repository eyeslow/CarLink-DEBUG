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
import com.carlink.core.settings.ReglinkKeyMap
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeys
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import com.shilapi.xcertplay.airplay.CarPlayMediaButton

/**
 * A Reglink head unit (`com.reglink.services`; MTK6580, CMENZX80-U1, …) sends its steering-wheel
 * and panel buttons as proprietary Reglink key codes, not as Android key events. `reglink_services`
 * exposes an exported `DroidCarService` (no permission) whose `Key` service takes background key
 * clients; the stock CarPlay/AA glue in `reglink3rdsdkhost` is one such client.
 *
 * [ReglinkHeadUnit] registers as one only while CarLink has a projection session and acts on each
 * code the driver has mapped to a [WheelAction] ([ReglinkKeyMap], Settings › Car › Steering-wheel
 * buttons, Reglink buttons tab).
 * Codes absent from the map return false, so the head unit keeps its normal behaviour. Next/Previous
 * long press seeks; volume stays with the stereo and is repeated while held unless the driver mapped
 * those codes to something else. The mapping is read at session start, so a change applies from the
 * next connection.
 */
internal class ReglinkHeadUnit private constructor(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var engine: Engine? = null
    @Volatile private var keyMap: Map<WheelAction, Int> = ReglinkKeyMap.defaults
    private var connection: ServiceConnection? = null
    private var keyService: IBinder? = null
    private var keyClient: IBinder? = null
    private var callback: Binder? = null
    private var canBoxService: IBinder? = null
    private var canBoxCallback: Binder? = null

    /** The Next/Previous seek currently held on the engine, released on key-up or session end. */
    @Volatile private var heldSeek: HeldSeek? = null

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

    /** No session: unregister and unbind. With a session: read the driver's mapping and bind if needed. */
    fun engaged(engine: Engine?) {
        this.engine = engine
        if (engine == null) {
            releaseHeldSeek()
            stopVolumeHold()
            disconnect()
        } else {
            keyMap = runCatching { UnifiedSettingsStore(app).load().reglinkKeys }.getOrNull()
                ?.let { ReglinkKeyMap.effective(it) } ?: ReglinkKeyMap.defaults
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
            app.bindService(Intent(REGLINK_SERVICE_ACTION).setPackage(REGLINK_PACKAGE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            connection = null
            note("bind failed")
        }
    }

    private fun attach(service: IBinder) {
        if (engine == null) { disconnect(); return }
        val key = runCatching { service.reglinkGetService(REGLINK_BINDER_KEY) }.getOrNull()
        if (key != null) {
            val cb = KeyCallback()
            val client = runCatching { key.reglinkRegister(cb) }.getOrNull()
            if (client != null) {
                keyService = key
                keyClient = client
                callback = cb
                runCatching { key.linkToDeath(deathRecipient, 0) }
                runCatching { client.reglinkSetId(REGLINK_CLIENT_ID) }
                runCatching { client.reglinkEnableBackground(true) }
            } else {
                note("Key callback refused")
            }
        } else {
            note("no Key binder")
        }
        val canBox = runCatching { service.reglinkGetService(REGLINK_BINDER_CANBOX) }.getOrNull()
        // The raw voice/phone bytes below are the Raise Mazda protocol's. Other Reglink CANBox
        // protocols may use type 0x12 differently, so listen only on a Mazda decoder (or this
        // known CMENZX80 unit when the decoder name is not readable).
        val mazda = canBox?.reglinkCanBoxDecoder()?.contains("mazda", ignoreCase = true) == true ||
            Build.DISPLAY.contains("CMENZX80", ignoreCase = true)
        if (canBox != null && mazda) registerCanBox(canBox)
        note("services attached")
    }

    private fun registerCanBox(canBox: IBinder) {
        if (canBoxCallback != null) return
        val cb = CanBoxCallback()
        if (canBox.reglinkRegisterCanBox(cb)) {
            canBoxService = canBox
            canBoxCallback = cb
        } else {
            note("CANBox callback refused")
        }
    }

    private fun unregisterCanBox() {
        val canBox = canBoxService
        val cb = canBoxCallback
        if (canBox != null && cb != null) runCatching { canBox.reglinkUnregisterCanBox(cb) }
        canBoxService = null
        canBoxCallback = null
    }

    private fun lost(why: String) {
        if (connection == null) return
        releaseHeldSeek()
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
        stopVolumeHold()
        unregisterCanBox()
        val key = keyService
        val cb = callback
        if (key != null && cb != null) runCatching { key.reglinkUnregister(cb) }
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
            if (code != REGLINK_KEY_CALLBACK_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(REGLINK_CALLBACK_DESCRIPTOR)
            val event = readReglinkEvent(data)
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
            if (code == REGLINK_CANBOX_CALLBACK_STATE) { // connection state
                data.enforceInterface(REGLINK_CANBOX_CALLBACK_DESCRIPTOR)
                data.readInt()
                reply?.writeNoException()
                return true
            }
            if (code != REGLINK_CANBOX_CALLBACK_FRAME) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(REGLINK_CANBOX_CALLBACK_DESCRIPTOR)
            if (data.readInt() != 0) {
                val type = data.readInt()
                val payload = data.createByteArray()
                if (payload != null && payload.isNotEmpty()) main.post { onCanFrame(type, payload) }
            }
            reply?.writeNoException()
            return true
        }
    }

    /**
     * Called on the Binder thread. Decide and answer at once; the engine work is posted to the main
     * thread. Next/Previous wait for the release so a tap is one click and a hold a seek; voice is a
     * plain single press (Siri / the Assistant, no hold or double-press gestures); the navigation
     * actions keep their down/up pair for the engines. Any other long press is left to the head unit.
     */
    private fun onKey(event: ReglinkEvent): Boolean {
        val action = ReglinkKeys.action(event.code, keyMap) ?: return false
        val engine = engine ?: return false
        val now = SystemClock.uptimeMillis()
        // The stock script also turns the phone aliases into 22/23. If the raw CAN path handled
        // that press first, consume the duplicate; if the script got there first, the raw path
        // sees lastInternalPhoneAt and does nothing.
        if (event.action == REGLINK_ACTION_DOWN &&
            (event.code == ReglinkKeys.PHONE || event.code == ReglinkKeys.HANG_UP)) {
            if (now - lastRawPhoneAt <= CAN_DEDUP_MILLIS && lastRawPhoneCode == event.code) return true
            lastInternalPhoneAt = now
            lastInternalPhoneCode = event.code
        }
        // The raw voice byte (Mazda) and the script path can both report the same press.
        if (event.action == REGLINK_ACTION_DOWN && event.code == ReglinkKeys.VOICE) {
            if (now - lastRawVoiceAt <= CAN_DEDUP_MILLIS) return true
            lastInternalVoiceAt = now
        }
        val shortPress = event.holdTime == 0
        when (event.action) {
            REGLINK_ACTION_DOWN -> {
                when (action) {
                    // Wait for the release: a tap becomes one click, a hold becomes a seek.
                    WheelAction.PREVIOUS, WheelAction.NEXT -> Unit
                    WheelAction.VOICE -> main.post { deliverVoice(engine) }
                    WheelAction.LEFT, WheelAction.RIGHT, WheelAction.UP, WheelAction.DOWN,
                    WheelAction.SELECT, WheelAction.BACK, WheelAction.HOME ->
                        main.post { sendNavigation(engine, action, down = true) }
                    WheelAction.CARLINK -> main.post { toggleCarLinkPanel() }
                    // Android Auto keys are an explicit down/up pair; CarPlay takes one HID press on release.
                    else -> if (engine == Engine.ANDROID_AUTO) main.post { sendAap(action, down = true) }
                }
                return true
            }
            REGLINK_ACTION_UP -> {
                val seek = heldSeek
                if (seek != null && seek.action == action) {
                    heldSeek = null
                    main.post { stopSeek(seek) }
                    return true
                }
                when (action) {
                    WheelAction.PREVIOUS, WheelAction.NEXT -> main.post {
                        if (engine == Engine.ANDROID_AUTO) {
                            sendAap(action, down = true)
                            sendAap(action, down = false)
                        } else {
                            deliverCarPlay(action, shortPress)
                        }
                    }
                    WheelAction.VOICE, WheelAction.CARLINK -> Unit
                    WheelAction.LEFT, WheelAction.RIGHT, WheelAction.UP, WheelAction.DOWN,
                    WheelAction.SELECT, WheelAction.BACK, WheelAction.HOME ->
                        main.post { sendNavigation(engine, action, down = false) }
                    else -> main.post { deliver(engine, action, shortPress) }
                }
                return true
            }
            REGLINK_ACTION_HOLD -> {
                if (action == WheelAction.PREVIOUS || action == WheelAction.NEXT) {
                    if (event.holdTime >= SEEK_HOLD_MILLIS && heldSeek == null) {
                        val seek = HeldSeek(engine, action)
                        heldSeek = seek
                        main.post { startSeek(seek) }
                    }
                    return true // replace the stereo's own no-op MediaHub fast_forward command
                }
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
        // Volume stays with the stereo (its own repeat) only while the driver has not mapped that code.
        ReglinkCanKeys.volumeKey(byte)?.let { code ->
            if (ReglinkKeys.action(code, keyMap) == null) startVolumeHold(code)
        }
        ReglinkCanKeys.phoneCode(byte)?.let(::handleRawPhone)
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
        return key.reglinkSendKey(code, REGLINK_ACTION_DOWN) && key.reglinkSendKey(code, REGLINK_ACTION_UP)
    }

    /**
     * The stock script drops the voice byte, so this raw frame is the only press CarPlay sees.
     * The wheel voice button is Reglink code 21, so it follows whatever the driver assigned there;
     * a single press opens Siri (CarPlay) or the Assistant (Android Auto), with no long or double press.
     */
    private fun handleRawVoice(down: Boolean) {
        if (!down) return
        val engine = engine ?: return
        val action = ReglinkKeys.action(ReglinkKeys.VOICE, keyMap) ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastInternalVoiceAt <= CAN_DEDUP_MILLIS) return
        if (now - lastRawVoiceAt <= CAN_DEDUP_MILLIS) return
        lastRawVoiceAt = now
        deliverPress(engine, action)
    }

    /** The raw phone byte aliases resolve to Reglink code 22 (Phone) or 23 (Hang up). */
    private fun handleRawPhone(code: Int) {
        val engine = engine ?: return
        val action = ReglinkKeys.action(code, keyMap) ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastInternalPhoneAt <= CAN_DEDUP_MILLIS && lastInternalPhoneCode == code) return
        if (now - lastRawPhoneAt <= CAN_DEDUP_MILLIS && lastRawPhoneCode == code) return
        lastRawPhoneAt = now
        lastRawPhoneCode = code
        deliverPress(engine, action)
    }

    /** One complete press of [action], for the raw CAN path (which has no key-up event). */
    private fun deliverPress(engine: Engine, action: WheelAction) {
        when (action) {
            WheelAction.VOICE -> deliverVoice(engine)
            WheelAction.CARLINK -> toggleCarLinkPanel()
            WheelAction.LEFT, WheelAction.RIGHT, WheelAction.UP, WheelAction.DOWN,
            WheelAction.SELECT, WheelAction.BACK, WheelAction.HOME -> {
                sendNavigation(engine, action, down = true)
                sendNavigation(engine, action, down = false)
            }
            else -> when (engine) {
                Engine.CARPLAY -> deliverCarPlay(action, shortPress = true)
                Engine.ANDROID_AUTO -> {
                    sendAap(action, down = true)
                    sendAap(action, down = false)
                }
            }
        }
    }

    /** A single press of the voice button: Siri on CarPlay, the Assistant on Android Auto. */
    private fun deliverVoice(engine: Engine) {
        when (engine) {
            Engine.CARPLAY -> if (!CarPlayHostIntegration.requestSiri()) note("VOICE not sent to CarPlay")
            Engine.ANDROID_AUTO -> app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
                .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_VOICE))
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
                val index = if (seek.action == WheelAction.NEXT) CarPlayMediaButton.FAST_FORWARD else CarPlayMediaButton.REWIND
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

    private fun seekKeyCode(action: WheelAction): Int =
        if (action == WheelAction.NEXT) KeyEvent.KEYCODE_MEDIA_FAST_FORWARD else KeyEvent.KEYCODE_MEDIA_REWIND

    private fun deliver(engine: Engine, action: WheelAction, shortPress: Boolean) {
        when (engine) {
            Engine.CARPLAY -> deliverCarPlay(action, shortPress)
            Engine.ANDROID_AUTO -> sendAap(action, down = false)
        }
    }

    private fun deliverCarPlay(action: WheelAction, shortPress: Boolean) {
        if (!shortPress) return
        val sent = when (action) {
            WheelAction.PREVIOUS -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PREVIOUS)
            WheelAction.NEXT -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.NEXT)
            WheelAction.PLAY_PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY_PAUSE)
            WheelAction.PLAY -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PLAY)
            WheelAction.PAUSE -> CarPlayHostIntegration.sendMediaButton(CarPlayMediaButton.PAUSE)
            WheelAction.ANSWER -> deliverAnswer()
            WheelAction.HANG_UP -> CarPlayHostIntegration.endCall()
            else -> false
        }
        if (!sent) note("$action not sent to CarPlay")
    }

    /** CarPlay's knob HID: wheel turns step the focus, select and back are momentary button states. */
    private fun sendNavigation(engine: Engine, action: WheelAction, down: Boolean) {
        when (engine) {
            Engine.CARPLAY -> when (action) {
                WheelAction.LEFT, WheelAction.UP ->
                    if (down) requestCarPlayKnob(AirPlayKnobState(wheel = -1), momentary = true)
                WheelAction.RIGHT, WheelAction.DOWN ->
                    if (down) requestCarPlayKnob(AirPlayKnobState(wheel = 1), momentary = true)
                WheelAction.SELECT -> requestCarPlayKnob(AirPlayKnobState(select = down), momentary = false)
                WheelAction.BACK -> requestCarPlayKnob(AirPlayKnobState(back = down), momentary = false)
                WheelAction.HOME -> if (down) {
                    if (!CarPlayHostIntegration.requestCarPlayHome()) note("HOME not sent to CarPlay")
                }
                else -> Unit
            }
            Engine.ANDROID_AUTO -> sendAapKey(action.autoKeyCode, down)
        }
    }

    private fun requestCarPlayKnob(state: AirPlayKnobState, momentary: Boolean) {
        if (!CarPlayHostIntegration.requestKnob(state, momentary)) note("knob not sent to CarPlay")
    }

    /** Opens or closes CarLink's floating panel (the same broadcast the learned CarLink wheel button sends). */
    private fun toggleCarLinkPanel() {
        app.sendBroadcast(Intent(WheelKeys.CONTROLS_KEY_ACTION).setPackage(app.packageName))
    }

    private fun sendAap(action: WheelAction, down: Boolean) {
        if (!action.forPhone || action == WheelAction.VOICE) return
        sendAapKey(action.autoKeyCode, down)
    }

    private fun sendAapKey(keyCode: Int, down: Boolean) {
        app.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(app.packageName)
            .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
            .putExtra(AaProtocol.EXTRA_KEY_CODE, keyCode)
            .putExtra(AaProtocol.EXTRA_KEY_DOWN, down))
    }

    private fun note(message: String) {
        Log.i(TAG, message)
        EventLog.add("CarLink", "Reglink SWC: $message")
    }

    private data class HeldSeek(val engine: Engine, val action: WheelAction)

    companion object {
        private const val TAG = "CarLink-Reglink"
        private const val RECONNECT_MILLIS = 1_000L
        private const val SEEK_HOLD_MILLIS = 600L
        private const val CAN_DEDUP_MILLIS = 2_000L

        /** A held volume button: first extra press after 500 ms, then one every 180 ms. */
        private const val VOLUME_REPEAT_START_MILLIS = 500L
        private const val VOLUME_REPEAT_MILLIS = 180L

        /** The iPhone's Phone app, on its recent-calls list (what other CarPlay cars' TEL key opens). */
        private const val CARPLAY_PHONE_URL = "mobilephone-recents://"

        /**
         * A Reglink head unit: `com.reglink.services` is installed as a system app (or its system
         * update) with the system UID. A user-installed package with that name is not enough.
         */
        fun present(context: Context): Boolean = runCatching {
            val info = context.packageManager.getApplicationInfo(REGLINK_PACKAGE, 0)
            info.uid == Process.SYSTEM_UID &&
                info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        }.getOrDefault(false)

        fun createIfPresent(context: Context): ReglinkHeadUnit? =
            if (present(context)) ReglinkHeadUnit(context.applicationContext) else null
    }
}
