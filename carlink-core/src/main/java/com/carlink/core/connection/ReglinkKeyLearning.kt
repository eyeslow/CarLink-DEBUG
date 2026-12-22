package com.carlink.core.connection

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Settings › Car › Steering-wheel buttons, Reglink buttons tab: binds the Reglink key service for the Learn panel and
 * captures the first button pressed as its Reglink key code. It works with no projection session
 * running, because it is its own short-lived key client.
 *
 * On a Raise Mazda CAN adapter it also listens to the CANBox frames, so the steering-wheel voice
 * byte (which the stock script drops) resolves to its Reglink code and can be learned too.
 */
object ReglinkKeyLearning {
    /** Listens until the first key press, [durationMs], or the returned listener is closed. */
    fun listen(context: Context, durationMs: Long, onCode: (Int) -> Unit): Closeable =
        Session(context.applicationContext, durationMs, onCode).also { it.start() }

    private class Session(
        private val app: Context,
        private val durationMs: Long,
        private val onCode: (Int) -> Unit,
    ) : ServiceConnection, Closeable {
        private val main = Handler(Looper.getMainLooper())
        private val closed = AtomicBoolean(false)
        private val picked = AtomicBoolean(false)
        private var keyService: IBinder? = null
        private var keyCallback: Binder? = null
        private var canBoxService: IBinder? = null
        private var canBoxCallback: Binder? = null
        private var bound = false

        fun start() {
            val intent = Intent(REGLINK_SERVICE_ACTION).setPackage(REGLINK_PACKAGE)
            bound = runCatching { app.bindService(intent, this, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            if (!bound) {
                close()
                return
            }
            main.postDelayed({ close() }, durationMs)
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || closed.get()) return
            val key = runCatching { service.reglinkGetService(REGLINK_BINDER_KEY) }.getOrNull()
            if (key != null) {
                val cb = KeyCallback()
                val client = runCatching { key.reglinkRegister(cb) }.getOrNull()
                if (client != null) {
                    keyService = key
                    keyCallback = cb
                    runCatching { client.reglinkSetId("carlink-learn") }
                    runCatching { client.reglinkEnableBackground(true) }
                }
            }
            val canBox = runCatching { service.reglinkGetService(REGLINK_BINDER_CANBOX) }.getOrNull()
            // Same Mazda filter as the session client: other CANBox protocols may use type 0x12 differently.
            val mazda = canBox?.reglinkCanBoxDecoder()?.contains("mazda", ignoreCase = true) == true ||
                Build.DISPLAY.contains("CMENZX80", ignoreCase = true)
            if (canBox != null && mazda) {
                val cb = CanBoxCallback()
                if (canBox.reglinkRegisterCanBox(cb)) {
                    canBoxService = canBox
                    canBoxCallback = cb
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) = close()
        override fun onBindingDied(name: ComponentName?) = close()
        override fun onNullBinding(name: ComponentName?) = close()

        private fun accept(code: Int) {
            if (code <= 0 || !picked.compareAndSet(false, true)) return
            main.post {
                if (!closed.get()) {
                    onCode(code)
                    close()
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            main.removeCallbacksAndMessages(null)
            val key = keyService
            val keyCb = keyCallback
            if (key != null && keyCb != null) runCatching { key.reglinkUnregister(keyCb) }
            val box = canBoxService
            val boxCb = canBoxCallback
            if (box != null && boxCb != null) runCatching { box.reglinkUnregisterCanBox(boxCb) }
            keyService = null
            keyCallback = null
            canBoxService = null
            canBoxCallback = null
            if (bound) {
                bound = false
                runCatching { app.unbindService(this) }
            }
        }

        /** Answer the KeyService callback: true (handled) for a key we take, false for an empty event. */
        private inner class KeyCallback : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != REGLINK_KEY_CALLBACK_TRANSACTION) return super.onTransact(code, data, reply, flags)
                data.enforceInterface(REGLINK_CALLBACK_DESCRIPTOR)
                val event = readReglinkEvent(data)
                if (event != null) accept(event.code)
                if (reply != null) {
                    reply.writeNoException()
                    reply.writeInt(if (event != null) 1 else 0)
                }
                return true
            }
        }

        private inner class CanBoxCallback : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == REGLINK_CANBOX_CALLBACK_STATE) {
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
                    if (type == ReglinkCanKeys.TYPE && payload != null && payload.isNotEmpty()) {
                        ReglinkCanKeys.rawCode(payload[0].toInt() and 0xFF)?.let(::accept)
                    }
                }
                reply?.writeNoException()
                return true
            }
        }
    }
}
