package com.shilapi.xcertplay.media

import kotlin.math.abs
import kotlin.math.pow

/** Open Headunit: fixed gain on 16-bit little-endian microphone PCM, soft-limited near full scale. */
internal object MicrophoneGain {
    private const val KNEE = 20_000
    private const val CEILING = 32_000

    fun apply(frame: ByteArray, gainDb: Float) {
        if (gainDb <= 0f || gainDb > 30f) return
        val gain = 10.0.pow(gainDb / 20.0)
        for (i in 0 until frame.size / 2) {
            val lo = frame[2 * i].toInt() and 0xff
            val sample = (frame[2 * i + 1].toInt() shl 8) or lo
            val out = limit(sample * gain)
            frame[2 * i] = out.toByte()
            frame[2 * i + 1] = (out shr 8).toByte()
        }
    }

    /** Linear up to [KNEE], then compressed so it approaches [CEILING] without clipping. */
    internal fun limit(x: Double): Int {
        val a = abs(x)
        if (a <= KNEE) return x.toInt()
        val room = (CEILING - KNEE).toDouble()
        val over = a - KNEE
        val squeezed = KNEE + room * (over / (over + room))
        return (if (x < 0) -squeezed else squeezed).toInt()
    }
}
