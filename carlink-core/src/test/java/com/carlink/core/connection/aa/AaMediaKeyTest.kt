package com.carlink.core.connection.aa

import android.app.Application
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AaMediaKeyTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test fun sendsOneStandardKeyDownAndUp() {
        AaMediaKey.send(app, KeyEvent.KEYCODE_MEDIA_PAUSE, down = true)
        AaMediaKey.send(app, KeyEvent.KEYCODE_MEDIA_PAUSE, down = false)

        val sent = shadowOf(app).broadcastIntents.takeLast(2)
        assertEquals(2, sent.size)
        assertTrue(sent.all { it.action == AaProtocol.ACTION_COMMAND })
        assertTrue(sent.all { it.getPackage() == app.packageName })
        assertEquals(listOf(true, false), sent.map { it.getBooleanExtra(AaProtocol.EXTRA_KEY_DOWN, true) })
        assertTrue(sent.all { it.getStringExtra(AaProtocol.EXTRA_COMMAND) == AaProtocol.COMMAND_KEY })
        assertTrue(sent.all { it.getIntExtra(AaProtocol.EXTRA_KEY_CODE, -1) == KeyEvent.KEYCODE_MEDIA_PAUSE })
    }
}
