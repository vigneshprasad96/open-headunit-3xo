package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** 2.6.4: the unit check never throws, and every section shows up even where a command cannot run. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = com.andrerinas.openheadunit.App::class,
    shadows = [com.andrerinas.openheadunit.main.ThemedHomeInflateTest.ShadowApp::class],
)
@ConscryptMode(ConscryptMode.Mode.OFF)
class UnitCheckTest {
    @Test fun everySectionIsInTheReport() {
        val report = UnitCheck.report(RuntimeEnvironment.getApplication())
        for (title in UnitCheck.commandTitles()) assertTrue(title, report.contains("===== $title:"))
        assertTrue(report.contains("===== settings about power, sleep, boot and ACC"))
        assertTrue(report.contains("===== the car's own apps: skins"))
    }

    /** The shell accepts the command, and it only reads. */
    @Test fun theSkinCheckIsAValidReadOnlyCommand() {
        val parsed = ProcessBuilder("/bin/sh", "-n", "-c", UnitCheck.skinCommand).redirectErrorStream(true).start()
        assertTrue(parsed.inputStream.bufferedReader().readText(), parsed.waitFor() == 0)
        for (word in listOf("enable", "disable", "install", " rm ", "setprop")) assertTrue(word, word !in UnitCheck.skinCommand)
    }
}
