package com.andrerinas.openheadunit.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.6.0: the stereo microphone's channel picker (callers heard the driver too quietly). */
class MicChannelPickerTest {
    private val pickerClass = Class.forName("com.shilapi.xcertplay.media.MicChannelPicker")

    private fun stereo(frames: Int, left: (Int) -> Int, right: (Int) -> Int) = ByteArray(frames * 4).also { b ->
        for (i in 0 until frames) {
            val l = left(i); val r = right(i)
            b[i * 4] = l.toByte(); b[i * 4 + 1] = (l shr 8).toByte()
            b[i * 4 + 2] = r.toByte(); b[i * 4 + 3] = (r shr 8).toByte()
        }
    }

    private fun picker(mode: String): Any {
        val modeClass = Class.forName("com.shilapi.xcertplay.media.MicChannelPicker\$Mode")
        val value = modeClass.enumConstants.first { (it as Enum<*>).name == mode }
        return pickerClass.getDeclaredConstructor(modeClass).apply { isAccessible = true }.newInstance(value)
    }

    private fun Any.toMono(input: ByteArray, out: ByteArray): Int =
        pickerClass.getMethod("toMono", ByteArray::class.java, Int::class.javaPrimitiveType, ByteArray::class.java)
            .invoke(this, input, input.size, out) as Int

    private fun Any.choice(): Int = pickerClass.getMethod("getChoice").invoke(this) as Int
    private fun Any.summary(): String = pickerClass.getMethod("summary").invoke(this) as String
    private fun mono(b: ByteArray, i: Int) = ((b[i * 2 + 1].toInt() shl 8) or (b[i * 2].toInt() and 0xff)).toShort().toInt()

    @Test fun autoKeepsTheLouderRightSide() {
        val p = picker("AUTO")
        val voice = { i: Int -> if (i % 2 == 0) 8000 else -8000 }
        val faint = { i: Int -> if (i % 2 == 0) 300 else -300 }
        val block = stereo(48_000, faint, voice)
        val out = ByteArray(block.size / 2)
        assertEquals(block.size / 2, p.toMono(block, out))
        assertEquals(-1, p.choice()) // still mixing during the first second
        p.toMono(block, out)
        p.toMono(block, out)
        assertEquals(1, p.choice())
        assertEquals(8000, mono(out, 0))
        assertTrue(p.summary(), p.summary().contains("using right"))
    }

    @Test fun autoMixesWhenBothSidesCarryTheVoice() {
        val p = picker("AUTO")
        val voice = { i: Int -> if (i % 2 == 0) 8000 else -8000 }
        val out = ByteArray(96_000 * 2)
        p.toMono(stereo(96_000, voice, voice), out)
        assertEquals(-1, p.choice())
        assertEquals(8000, mono(out, 0))
    }

    @Test fun silenceDecidesNothing() {
        val p = picker("AUTO")
        val out = ByteArray(96_000 * 2)
        p.toMono(stereo(96_000, { 0 }, { 0 }), out)
        assertTrue(p.summary().contains("undecided"))
    }

    @Test fun forcedLeft() {
        val p = picker("LEFT")
        val out = ByteArray(4)
        p.toMono(stereo(2, { -1234 }, { 999 }), out)
        assertEquals(-1234, mono(out, 0))
    }
}
