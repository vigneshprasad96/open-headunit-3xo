package com.shilapi.xcertplay.media

import android.util.Log
import kotlin.math.log10

/**
 * Open Headunit: what the call echo canceller achieves, logged every five seconds (2.4.9).
 *
 * For frames where the caller's voice is playing (the reference is above [REF_ACTIVE]): its level,
 * the microphone's level before cancelling and after. When the driver is quiet, in minus out is how
 * much echo the canceller removed (ERLE); a small number means the caller hears themselves.
 */
internal class CallEchoStats(private val sampleRate: Int) {
    private var refEnergy = 0.0
    private var inEnergy = 0.0
    private var outEnergy = 0.0
    private var activeFrames = 0
    private var frames = 0
    private var windowStartNs = 0L

    /** [mic] before cancelling (copied by the caller), [out] after, [reference] the speaker's samples. */
    fun add(mic: ShortArray, out: ByteArray, reference: ShortArray, nowNs: Long) {
        if (windowStartNs == 0L) windowStartNs = nowNs
        frames++
        val r = energy(reference)
        if (r > REF_ACTIVE) {
            activeFrames++
            refEnergy += r
            inEnergy += energy(mic)
            var e = 0.0
            for (i in 0 until out.size / 2) {
                val s = ((out[2 * i + 1].toInt() shl 8) or (out[2 * i].toInt() and 0xff)).toShort().toDouble()
                e += s * s
            }
            outEnergy += e / (out.size / 2).coerceAtLeast(1)
        }
        if (nowNs - windowStartNs >= WINDOW_NS) {
            if (activeFrames > 0) {
                val ref = db(refEnergy / activeFrames)
                val inDb = db(inEnergy / activeFrames)
                val outDb = db(outEnergy / activeFrames)
                Log.i("xcertplay-usb", "call echo: caller-playing frames=$activeFrames/$frames speaker=%.1f dBFS mic in=%.1f out=%.1f removed=%.1f dB"
                    .format(ref, inDb, outDb, inDb - outDb))
            } else {
                Log.i("xcertplay-usb", "call echo: caller silent in this window (frames=$frames)")
            }
            refEnergy = 0.0; inEnergy = 0.0; outEnergy = 0.0; activeFrames = 0; frames = 0; windowStartNs = nowNs
        }
    }

    private fun energy(s: ShortArray): Double {
        var e = 0.0
        for (v in s) e += v.toDouble() * v
        return e / s.size.coerceAtLeast(1)
    }

    private fun db(meanSquare: Double) = 10 * log10(meanSquare.coerceAtLeast(1.0) / (32768.0 * 32768.0))

    private companion object {
        const val WINDOW_NS = 5_000_000_000L
        /** About -50 dBFS RMS: the caller is audibly playing. */
        const val REF_ACTIVE = 10_000.0
    }
}
