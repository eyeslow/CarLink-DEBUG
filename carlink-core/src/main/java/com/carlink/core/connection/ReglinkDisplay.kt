package com.carlink.core.connection

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.carlink.core.core.Engine
import com.carlink.core.detect.KnownPhones
import com.carlink.core.diagnostics.EventLog
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.hud.CarPlayCallCard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow

/**
 * Drives the red dot-matrix display of a Reglink Raise Mazda head unit (`0x07`, 12 columns, one
 * byte per column) while CarLink's own UI is in front or a projection session runs.
 *
 * The display is a separate, write-only binding to the vendor service: it never registers a key
 * client outside a session and does not touch [ReglinkHeadUnit]'s steering-wheel path. Writes go
 * through `ICANBoxService.write` (transaction 4) only on a Raise Mazda CANBox (decoder `mazda` or
 * the known CMENZX80 unit, box type `raise`); every other Reglink box is left alone.
 */
internal object ReglinkDisplay {
    private const val TAG = "CarLink-ReglinkDisplay"
    private const val PACKAGE = "com.reglink.services"
    private const val ACTION = "com.reglink.action.DroidCarService"
    private const val BINDER_CANBOX = "CANBox"
    private const val DROID_DESCRIPTOR = "com.reglink.services.IDroidService"
    private const val CANBOX_DESCRIPTOR = "com.reglink.services.canbox.ICANBoxService"
    private const val TRANSACTION_GET_SERVICE = 2
    private const val TRANSACTION_CANBOX_WRITE = 4
    private const val TRANSACTION_CANBOX_TYPE = 6
    private const val TRANSACTION_CANBOX_DECODER = 10
    private const val DISPLAY_TYPE = 0x07
    private const val RECONNECT_MILLIS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var app: Context? = null
    @Volatile private var knownPhones: KnownPhones? = null
    @Volatile private var hostVisible = false
    @Volatile private var projectionVisible = false
    @Volatile private var sessionState: SessionState = SessionState.Idle
    @Volatile private var bannerUntil = 0L
    private var stateJob: Job? = null

    // All binding fields are touched on the main thread only.
    private var connection: ServiceConnection? = null
    @Volatile private var displayCanBox: IBinder? = null
    private var notRaise = false

    // Ticker state: the thread fields are main-thread, the step is the display thread's.
    @Volatile private var tickerToken = 0
    @Volatile private var displayThread: HandlerThread? = null
    @Volatile private var displayHandler: Handler? = null
    private var animationKey = ""
    private var step = 0

    private val reconnect = Runnable {
        if (shouldRun() && !notRaise && connection == null) bind()
    }

    /** Installs the display on a Reglink head unit; a no-op everywhere else. Main thread. */
    fun install(context: Context) {
        if (app != null) return
        val application = context.applicationContext
        if (!ReglinkHeadUnit.present(application)) return
        app = application
        knownPhones = KnownPhones(application)
    }

    /** Follows the session state; call once from [Connection]. */
    fun observe(context: Context, state: StateFlow<SessionState>) {
        install(context)
        if (app == null) return
        stateJob?.cancel()
        stateJob = scope.launch {
            state.collect { next -> onSessionState(next) }
        }
    }

    /** CarLink's own UI came in front (true) or left (false). */
    fun setHostVisible(context: Context, visible: Boolean) {
        install(context)
        if (app == null) return
        main.post {
            hostVisible = visible
            updateBinding()
        }
    }

    /** A CarPlay or Android Auto projection screen was resumed (true) or paused (false). */
    fun setProjectionVisible(visible: Boolean) {
        if (app == null) return
        projectionVisible = visible
    }

    private fun onSessionState(state: SessionState) {
        val previous = sessionState
        sessionState = state
        val wasConnected = (previous as? SessionState.Active)?.phase == SessionState.Phase.Connected
        val nowConnected = (state as? SessionState.Active)?.phase == SessionState.Phase.Connected
        if (nowConnected && !wasConnected) {
            val active = state as SessionState.Active
            bannerUntil = SystemClock.uptimeMillis() + ReglinkDisplayModel.connectedBannerMillis()
        } else if (!nowConnected) {
            bannerUntil = 0L
        }
        if (state !is SessionState.Active || state.request.engine != Engine.ANDROID_AUTO) {
            ReglinkNowPlaying.clearAa()
        }
        updateBinding()
    }

    private fun shouldRun(): Boolean = hostVisible || sessionState is SessionState.Active

    private fun updateBinding() {
        if (app == null || notRaise) {
            main.removeCallbacks(reconnect)
            dropConnection()
            return
        }
        if (shouldRun()) {
            if (connection == null) {
                main.removeCallbacks(reconnect)
                bind()
            }
        } else {
            main.removeCallbacks(reconnect)
            dropConnection()
        }
    }

    private fun bind() {
        val application = app ?: return
        if (connection != null || notRaise || !shouldRun()) return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder) = attach(service)
            override fun onServiceDisconnected(name: ComponentName?) = lost("disconnected")
            override fun onBindingDied(name: ComponentName?) = lost("binding died")
            override fun onNullBinding(name: ComponentName?) = lost("null binding")
        }
        connection = conn
        val bound = runCatching {
            application.bindService(Intent(ACTION).setPackage(PACKAGE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) {
            connection = null
            if (shouldRun()) main.postDelayed(reconnect, RECONNECT_MILLIS)
        }
    }

    private fun attach(service: IBinder) {
        if (connection == null) return
        if (!shouldRun() || notRaise) {
            dropConnection()
            return
        }
        val canBox = runCatching { service.getService(BINDER_CANBOX) }.getOrNull()
        if (canBox == null) {
            lost("display: no CANBox binder")
            return
        }
        val decoder = canBox.canBoxDecoder().orEmpty()
        val boxType = canBox.canBoxType().orEmpty()
        val mazda = decoder.contains("mazda", ignoreCase = true) ||
            Build.DISPLAY.contains("CMENZX80", ignoreCase = true)
        val raise = boxType.contains("raise", ignoreCase = true)
        if (!mazda || !raise) {
            note("display off: not a Raise Mazda CANBox (decoder=${decoder.ifEmpty { "?" }}, box=${boxType.ifEmpty { "?" }})")
            notRaise = true
            dropConnection()
            return
        }
        displayCanBox = canBox
        note("display started (Raise Mazda)")
        startTicker()
    }

    private fun dropConnection() {
        val conn = connection
        connection = null
        displayCanBox = null
        stopTicker()
        if (conn != null) runCatching { app?.unbindService(conn) }
    }

    private fun lost(why: String) {
        if (connection == null && displayCanBox == null) return
        note(why)
        dropConnection()
        if (shouldRun() && !notRaise) {
            main.removeCallbacks(reconnect)
            main.postDelayed(reconnect, RECONNECT_MILLIS)
        }
    }

    private fun startTicker() {
        stopTicker()
        val token = ++tickerToken
        animationKey = ""
        step = 0
        val thread = HandlerThread("carlink-reglink-display").also { it.start() }
        val handler = Handler(thread.looper)
        displayThread = thread
        displayHandler = handler
        handler.post { tick(token, handler) }
    }

    private fun stopTicker() {
        tickerToken++
        displayHandler?.removeCallbacksAndMessages(null)
        val thread = displayThread
        displayThread = null
        displayHandler = null
        if (thread != null) thread.quitSafely()
    }

    private fun tick(token: Int, handler: Handler) {
        if (token != tickerToken) return
        val binder = displayCanBox ?: return
        // Leave the stereo's own display (radio, other apps) alone when CarLink is not in front,
        // e.g. the Reglink Mode cycle's FM Radio step while the paused session stays alive.
        if (!screenInteractive() || !carLinkInFront()) {
            handler.postDelayed({ tick(token, handler) }, ReglinkDisplayModel.SPEED_MILLIS)
            return
        }
        val content = buildContent()
        if (content is ReglinkDisplayContent.Hidden) {
            handler.postDelayed({ tick(token, handler) }, ReglinkDisplayModel.SPEED_MILLIS)
            return
        }
        val key = ReglinkDisplayModel.animationKey(content)
        if (key != animationKey) {
            animationKey = key
            step = 0
        }
        val frame = ReglinkDisplayModel.frame(content, step)
        if (!writeDisplay(binder, frame)) {
            main.post { if (token == tickerToken) lost("display write failed") }
            return
        }
        val count = ReglinkDisplayModel.frameCount(content)
        step = if (count <= 1) 0 else (step + 1) % count
        if (token != tickerToken) return
        handler.postDelayed({ tick(token, handler) }, ReglinkDisplayModel.SPEED_MILLIS)
    }

    private fun buildContent(): ReglinkDisplayContent {
        val active = sessionState as? SessionState.Active
        val session = active?.let { a ->
            ReglinkSession(
                connected = a.phase == SessionState.Phase.Connected,
                deviceName = deviceName(a.request),
                banner = a.phase == SessionState.Phase.Connected && SystemClock.uptimeMillis() < bannerUntil,
            )
        }
        val engine = active?.request?.engine
        val call = if (engine == Engine.CARPLAY) {
            CarPlayHostIntegration.callCard()?.let { card ->
                ReglinkCall(
                    phase = when (card.phase) {
                        CarPlayCallCard.Phase.RINGING -> ReglinkCallPhase.RINGING
                        CarPlayCallCard.Phase.DIALING -> ReglinkCallPhase.DIALING
                        CarPlayCallCard.Phase.ACTIVE -> ReglinkCallPhase.ACTIVE
                    },
                    caller = card.name,
                    activeSinceMillis = card.activeSinceMillis,
                )
            }
        } else null
        val media = when (engine) {
            Engine.CARPLAY -> CarPlayHostIntegration.nowPlaying()?.let {
                ReglinkMedia(it.title, it.artist, it.playing)
            }
            Engine.ANDROID_AUTO -> ReglinkNowPlaying.aa
            else -> null
        }
        return ReglinkDisplayModel.content(session, hostVisible, media, call, System.currentTimeMillis())
    }

    private fun deviceName(request: SessionRequest): String? =
        request.phoneName?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.phoneAddress?.let { knownPhones?.nameOf(it)?.trim()?.takeIf { n -> n.isNotEmpty() } }

    private fun screenInteractive(): Boolean =
        app?.getSystemService(PowerManager::class.java)?.isInteractive != false

    /**
     * True while CarLink's Home or a projection screen is the resumed activity. Home reports its
     * lifecycle, projection activities report through the host's ProjectionVisibility; the process
     * importance check covers any remaining CarLink screen. A foreground service alone is not
     * IMPORTANCE_FOREGROUND, so the stereo radio (Reglink Mode cycle) is left alone.
     */
    private fun carLinkInFront(): Boolean {
        if (hostVisible || projectionVisible) return true
        return appProcessInFront()
    }

    /**
     * Fallback for screens not reported above: `runningAppProcesses` lists our own processes (main
     * and `:aa`); unknown (null/empty list) is treated as in front so the display is not disabled
     * where the ROM hides the list.
     */
    private fun appProcessInFront(): Boolean {
        val application = app ?: return true
        val processes = runCatching {
            application.getSystemService(ActivityManager::class.java)?.runningAppProcesses
        }.getOrNull()
        if (processes.isNullOrEmpty()) return true
        val own = processes.filter {
            it.processName == application.packageName || it.processName.startsWith("${application.packageName}:")
        }
        if (own.isEmpty()) return true
        return own.any { it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
    }

    private fun writeDisplay(binder: IBinder, frame: ByteArray): Boolean {
        val payload = ReglinkDisplayModel.payload(frame)
        val reply = transact(binder, CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_WRITE) {
            writeInt(1) // CANBoxPacket typed-object presence marker
            writeInt(DISPLAY_TYPE)
            writeByteArray(payload)
        } ?: return false
        reply.recycle()
        return true
    }

    private fun IBinder.getService(name: String): IBinder? = transact(this, DROID_DESCRIPTOR, TRANSACTION_GET_SERVICE) {
        writeString(name)
    }?.let { reply ->
        try {
            reply.readStrongBinder()
        } finally {
            reply.recycle()
        }
    }

    private fun IBinder.canBoxDecoder(): String? = transact(this, CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_DECODER) {}?.let { reply ->
        try {
            reply.readString()
        } finally {
            reply.recycle()
        }
    }

    private fun IBinder.canBoxType(): String? = transact(this, CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_TYPE) {}?.let { reply ->
        try {
            reply.readString()
        } finally {
            reply.recycle()
        }
    }

    private fun transact(binder: IBinder, descriptor: String, code: Int, write: Parcel.() -> Unit): Parcel? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(descriptor)
            data.write()
            if (!binder.transact(code, data, reply, 0)) {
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

    private fun note(message: String) {
        Log.i(TAG, message)
        EventLog.add("CarLink", "Reglink display: $message")
    }
}
