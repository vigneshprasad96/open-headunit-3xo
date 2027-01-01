package com.andrerinas.openheadunit.connection.carkey.topway

import android.content.Context
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** One open cut short (the power went) must not switch the car's radio channel off; two in a row must. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class TwUtilOpenGuardTest {

    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("guard", Context.MODE_PRIVATE)
    private fun guard(version: Long = 169) = TwUtilChannel.OpenGuard(prefs, "radio-source", version)

    @Test
    fun oneUnfinishedOpenIsTriedAgain() {
        assertNull(guard().refusal()); guard().opening()
        assertNull(guard().refusal())
    }

    @Test
    fun twoInARowSwitchItOffForThisVersionOnly() {
        repeat(2) { assertNull(guard().refusal()); guard().opening() }
        assertNotNull(guard().refusal())
        assertNotNull(guard().refusal())
        assertNull(guard(version = 170).refusal())
    }

    @Test
    fun anOpenThatFinishesClearsTheCount() {
        repeat(5) {
            assertNull(guard().refusal()); guard().opening() // cut short
            assertNull(guard().refusal()); guard().opening(); guard().finished()
        }
        assertNull(guard().refusal())
    }
}
