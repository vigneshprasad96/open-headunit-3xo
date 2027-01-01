package com.andrerinas.openheadunit.main.bento

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import com.andrerinas.openheadunit.main.MainActivity
import com.andrerinas.openheadunit.main.TopwayWheelActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * 2.8.2: a screen opened with NEW_TASK that shares the home's task affinity can end up under a second home,
 * and then never comes back up (drive of 2027-01-01). Each has to have a task of its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [27],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OwnTaskScreensTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun info(screen: Class<out Activity>): ActivityInfo =
        context.packageManager.getActivityInfo(ComponentName(context, screen), 0)

    private val screens = listOf(MoreAppsActivity::class.java, SoundActivity::class.java, BentoRadioActivity::class.java,
        BentoBluetoothActivity::class.java, NowPlayingActivity::class.java, TopwayWheelActivity::class.java)

    @Test fun noneSharesATaskWithTheHomeOrAnother() {
        val all = screens.map { info(it).taskAffinity } + info(MainActivity::class.java).taskAffinity
        assertEquals(all.toString(), all.size, all.toSet().size)
    }

    @Test fun appsAndSoundAreOpenedTheWayRadioIs() {
        val from = Robolectric.buildActivity(Activity::class.java).get()
        fun flags(open: () -> Unit): Int { open(); return shadowOf(from).nextStartedActivity.flags }
        val radio = flags { BentoRadioActivity.open(from) }
        assertTrue(radio and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(radio, flags { MoreAppsActivity.open(from) })
        assertEquals(radio, flags { SoundActivity.open(from) })
        for (screen in listOf(MoreAppsActivity::class.java, SoundActivity::class.java))
            assertEquals(screen.simpleName, ActivityInfo.LAUNCH_SINGLE_TASK, info(screen).launchMode)
    }
}
