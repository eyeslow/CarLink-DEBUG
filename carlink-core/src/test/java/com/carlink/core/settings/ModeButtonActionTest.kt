package com.carlink.core.settings

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ModeButtonActionTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun clear() {
        app.getSharedPreferences("carlink", 0).edit().clear().commit()
    }

    @Test fun defaultsToCarLinksSourceCycle() {
        assertEquals(ModeButtonAction.SOURCE_CYCLE, CarLinkPreferences(app).modeButtonAction)
    }

    @Test fun storesAndReadsAppSwitcher() {
        CarLinkPreferences(app).modeButtonAction = ModeButtonAction.APP_SWITCHER
        assertEquals(ModeButtonAction.APP_SWITCHER, CarLinkPreferences(app).modeButtonAction)
    }

    @Test fun anUnreadableValueFallsBackToTheCycle() {
        app.getSharedPreferences("carlink", 0).edit().putString("mode_button_action", "DELOREAN").commit()
        assertEquals(ModeButtonAction.SOURCE_CYCLE, CarLinkPreferences(app).modeButtonAction)
    }
}
