package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.carplay.UnitSkins.Outcome
import com.andrerinas.openheadunit.carplay.UnitSkins.Skin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

class UnitSkinsTest {
    private val pack = Skin.RADIO.pack

    @Test
    fun onlyAndroidsOwnListProvesItIsOn() {
        assertEquals(Outcome.ON, UnitSkins.afterInstall("Success\nOH-LIST\n[x] $pack\n", Skin.RADIO))
        assertEquals(Outcome.NOT_SWITCHED_ON, UnitSkins.afterInstall("Success\nError: no permission\nOH-LIST\n[ ] $pack\n", Skin.RADIO))
        assertEquals(Outcome.NOT_SWITCHED_ON, UnitSkins.afterInstall("Success\nOH-LIST\n--- $pack\n", Skin.RADIO))
        assertEquals(Outcome.NOT_INSTALLED, UnitSkins.afterInstall("Failure [INSTALL_FAILED_X: $pack]\nOH-LIST\n", Skin.RADIO))
        assertEquals(Outcome.NOT_INSTALLED, UnitSkins.afterInstall("", Skin.RADIO))
    }

    @Test
    fun offMeansItIsGone() {
        assertEquals(Outcome.OFF, UnitSkins.afterRemove("Success\nOH-LIST\n", Skin.RADIO))
        assertEquals(Outcome.NOT_REMOVED, UnitSkins.afterRemove("Failure\nOH-LIST\npackage:$pack\n", Skin.RADIO))
        assertEquals(Outcome.NOT_REMOVED, UnitSkins.afterRemove("", Skin.RADIO))
        // Turning off one that was never there is fine.
        assertEquals(Outcome.OFF, UnitSkins.afterRemove("Error: unknown\nFailure [not installed]\nOH-LIST\n", Skin.RADIO))
    }

    @Test
    fun theReasonIsTheUnitsOwnLastWord() {
        assertEquals("Failure [INSTALL_FAILED_INVALID_APK]", UnitSkins.reason("Failure [INSTALL_FAILED_INVALID_APK]\n\nOH-LIST\n"))
        assertEquals("", UnitSkins.reason("Success\nOH-LIST\n"))
    }

    /** The unit picks a skin's picture only when its folder carries the same tags as the app's own. */
    @Test
    fun theSkinAnswersForBothFolders() {
        ZipFile(File("src/main/assets/${Skin.RADIO.asset}")).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.filter { it.startsWith("res/") }.toList()
            val (a, b) = listOf("res/drawable-mdpi-v4/", "res/drawable-sw450dp-mdpi-v13/").map { dir -> names.filter { it.startsWith(dir) }.map { it.removePrefix(dir) }.toSet() }
            assertEquals(a, b)
            assertEquals(names.size, a.size + b.size)
            assertTrue("bg.xml" in a && "tr_bar.png" in a) // the pointer must stay a picture: the app decodes it itself
        }
    }
}
