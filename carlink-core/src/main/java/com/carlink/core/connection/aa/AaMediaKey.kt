package com.carlink.core.connection.aa

import android.content.Context
import android.content.Intent

/**
 * One standard Android key for the running Android Auto session, sent from the main process.
 *
 * [AaProtocol] is internal to carlink-core; this is the public way the app (the Mode source cycle
 * and the Reglink Next/Previous long press) reaches it.
 */
object AaMediaKey {
    fun send(context: Context, keyCode: Int, down: Boolean) {
        context.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setPackage(context.packageName)
            .putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_KEY)
            .putExtra(AaProtocol.EXTRA_KEY_CODE, keyCode)
            .putExtra(AaProtocol.EXTRA_KEY_DOWN, down))
    }
}
