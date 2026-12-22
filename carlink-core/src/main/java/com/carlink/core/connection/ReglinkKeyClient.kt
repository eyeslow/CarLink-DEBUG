package com.carlink.core.connection

import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * The binder wire of the Reglink `com.reglink.services` DroidCarService: its Key and CANBox
 * sub-services, the key-event parcel and the model scripts' own transaction layout. Shared by
 * [ReglinkHeadUnit] (session keys) and [ReglinkKeyLearning] (the Settings Learn panel).
 */
internal const val REGLINK_PACKAGE = "com.reglink.services"
internal const val REGLINK_SERVICE_ACTION = "com.reglink.action.DroidCarService"
internal const val REGLINK_CLIENT_ID = "carlink"
internal const val REGLINK_BINDER_KEY = "Key"
internal const val REGLINK_BINDER_CANBOX = "CANBox"

internal const val REGLINK_ACTION_DOWN = 1
internal const val REGLINK_ACTION_UP = 3
internal const val REGLINK_ACTION_HOLD = 5

/** Callback transaction codes and descriptors both clients parse. */
internal const val REGLINK_KEY_CALLBACK_TRANSACTION = 1
internal const val REGLINK_CANBOX_CALLBACK_FRAME = 1
internal const val REGLINK_CANBOX_CALLBACK_STATE = 2
internal const val REGLINK_CALLBACK_DESCRIPTOR = "com.reglink.services.IKeyCallback"
internal const val REGLINK_CANBOX_CALLBACK_DESCRIPTOR = "com.reglink.services.canbox.ICANBoxCallback"

private const val TAG = "CarLink-Reglink"
private const val DROID_DESCRIPTOR = "com.reglink.services.IDroidService"
private const val KEY_DESCRIPTOR = "com.reglink.services.IKeyService"
private const val CLIENT_DESCRIPTOR = "com.reglink.services.IKeyClient"
private const val CANBOX_DESCRIPTOR = "com.reglink.services.canbox.ICANBoxService"

private const val TRANSACTION_GET_SERVICE = 2
private const val TRANSACTION_REGISTER = 5
private const val TRANSACTION_UNREGISTER = 6
private const val TRANSACTION_SET_ID = 1
private const val TRANSACTION_ENABLE_BACKGROUND = 4
private const val TRANSACTION_KEY_SEND = 1
private const val TRANSACTION_CANBOX_REGISTER = 1
private const val TRANSACTION_CANBOX_UNREGISTER = 2
private const val TRANSACTION_CANBOX_DECODER = 10

/** One `com.reglink.parcel.KeyEvent`. */
internal data class ReglinkEvent(val code: Int, val action: Int, val holdTime: Int)

/** Reads `com.reglink.parcel.KeyEvent.writeToParcel()`; null for an empty event. */
internal fun readReglinkEvent(data: Parcel): ReglinkEvent? {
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

internal fun IBinder.reglinkGetService(name: String): IBinder? =
    reglinkTransact(DROID_DESCRIPTOR, TRANSACTION_GET_SERVICE) { writeString(name) }?.let { reply ->
        try {
            reply.readStrongBinder()
        } finally {
            reply.recycle()
        }
    }

internal fun IBinder.reglinkCanBoxDecoder(): String? =
    reglinkTransact(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_DECODER) {}?.let { reply ->
        try {
            reply.readString()
        } finally {
            reply.recycle()
        }
    }

internal fun IBinder.reglinkRegister(callback: IBinder): IBinder? =
    reglinkTransact(KEY_DESCRIPTOR, TRANSACTION_REGISTER) { writeStrongBinder(callback) }?.let { reply ->
        try {
            reply.readStrongBinder()
        } finally {
            reply.recycle()
        }
    }

internal fun IBinder.reglinkUnregister(callback: IBinder) {
    reglinkTransact(KEY_DESCRIPTOR, TRANSACTION_UNREGISTER) { writeStrongBinder(callback) }?.recycle()
}

internal fun IBinder.reglinkSetId(id: String) {
    reglinkTransact(CLIENT_DESCRIPTOR, TRANSACTION_SET_ID) { writeString(id) }?.recycle()
}

internal fun IBinder.reglinkEnableBackground(enabled: Boolean) {
    reglinkTransact(CLIENT_DESCRIPTOR, TRANSACTION_ENABLE_BACKGROUND) {
        writeInt(if (enabled) 1 else 0)
    }?.recycle()
}

internal fun IBinder.reglinkRegisterCanBox(callback: IBinder): Boolean {
    val reply = reglinkTransact(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_REGISTER) {
        writeStrongBinder(callback)
    } ?: return false
    reply.recycle()
    return true
}

internal fun IBinder.reglinkUnregisterCanBox(callback: IBinder) {
    reglinkTransact(CANBOX_DESCRIPTOR, TRANSACTION_CANBOX_UNREGISTER) {
        writeStrongBinder(callback)
    }?.recycle()
}

/**
 * Injects a firmware key the way the model scripts do: the same parcel the Reglink CANBox
 * tester proved on the car (`KeyEvent` presence marker, code, action, `from = 1`).
 */
internal fun IBinder.reglinkSendKey(code: Int, action: Int): Boolean {
    val reply = reglinkTransact(KEY_DESCRIPTOR, TRANSACTION_KEY_SEND) {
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
private inline fun IBinder.reglinkTransact(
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
