package com.andrerinas.openheadunit.utils

import com.shilapi.xcertplay.CarPlaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.8.1: the logs are detailed with nothing set, and a level the user picks still wins. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [27, 29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DetailedLogsDefaultTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun detailedWithNothingSet() {
        val settings = Settings(context)
        assertEquals(LogExporter.LogLevel.DEBUG, settings.exporterLogLevel)
        AppLog.init(settings, context)
        assertTrue(AppLog.LOG_DEBUG)
        assertFalse("not the per-frame lines", AppLog.LOG_VERBOSE)
        assertTrue(CarPlaySettings.debugLogs(context))
    }

    @Test fun detailedBeforeTheSettingsCanBeRead() {
        AppLog.init(null, context)
        assertTrue(AppLog.LOG_DEBUG)
    }

    @Test fun aChosenLevelStays() {
        val settings = Settings(context)
        settings.exporterLogLevel = LogExporter.LogLevel.WARNING
        try {
            AppLog.init(Settings(context), context)
            assertFalse(AppLog.LOG_DEBUG)
        } finally {
            settings.exporterLogLevel = LogExporter.LogLevel.DEBUG
            AppLog.init(settings, context)
        }
    }
}
