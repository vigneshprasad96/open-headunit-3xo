package com.shilapi.xcertplay.media

import kotlin.math.log10

/**
 * Open Headunit (2.6.0): records the microphone in stereo and keeps the channel the car's microphone is on.
 *
 * Callers found the driver too quiet on CarPlay calls even at +22 dB. The car's own Bluetooth daemon
 * (gocsdk) records its calls from the same Android source, MIC, but in stereo (AudioRecord source 1,
 * 16 kHz, channel mask 0xC), while CarPlay recorded mono. If the car's microphone is wired to one side,
 * a mono recording gets the other side or half of it. This turns each stereo read into mono:
 *  - [Mode.AUTO]: both channels mixed until [DECIDE_FRAMES] of sound, then the louder one if it is
 *    clearly louder ([DOMINANCE]), else the mix, kept for the rest of the call;
 *  - [Mode.LEFT], [Mode.RIGHT], [Mode.MIX]: as named, for trying by hand.
 * Both channels' levels are kept for the log ([summary]).
 */
internal class MicChannelPicker(private val mode: Mode) {

    enum class Mode { AUTO, LEFT, RIGHT, MIX }

    private var sumLeft = 0.0
    private var sumRight = 0.0
    private var frames = 0L
    private var peakLeft = 0
    private var peakRight = 0

    /** 0 = left, 1 = right, -1 = mix. */
    @Volatile var choice: Int = when (mode) {
        Mode.LEFT -> 0
        Mode.RIGHT -> 1
        else -> -1
    }
        private set

    @Volatile var decided: Boolean = mode != Mode.AUTO
        private set

    /** Converts [count] bytes of 16-bit little-endian stereo in [input] to mono in [output]; returns its byte count. */
    fun toMono(input: ByteArray, count: Int, output: ByteArray): Int {
        val pairs = count / 4
        for (i in 0 until pairs) {
            val b = i * 4
            val left = ((input[b + 1].toInt() shl 8) or (input[b].toInt() and 0xff)).toShort().toInt()
            val right = ((input[b + 3].toInt() shl 8) or (input[b + 2].toInt() and 0xff)).toShort().toInt()
            sumLeft += left.toDouble() * left
            sumRight += right.toDouble() * right
            if (kotlin.math.abs(left) > peakLeft) peakLeft = kotlin.math.abs(left)
            if (kotlin.math.abs(right) > peakRight) peakRight = kotlin.math.abs(right)
            val out = when (choice) {
                0 -> left
                1 -> right
                else -> (left + right) / 2
            }
            output[i * 2] = out.toByte()
            output[i * 2 + 1] = (out shr 8).toByte()
        }
        frames += pairs
        if (!decided && frames >= DECIDE_FRAMES && maxOf(sumLeft, sumRight) / frames >= SOUND_FLOOR_POWER) {
            choice = when {
                sumRight > sumLeft * DOMINANCE -> 1
                sumLeft > sumRight * DOMINANCE -> 0
                else -> -1
            }
            decided = true
        }
        return pairs * 2
    }

    /** "left -38 dBFS rms (peak -20), right -16 dBFS rms (peak -3), using right (auto)". */
    fun summary(): String {
        fun db(power: Double) = if (frames == 0L || power <= 0.0) "-inf" else
            "%.0f".format(10 * log10(power / frames / FULL_SCALE_POWER))
        fun peak(p: Int) = if (p <= 0) "-inf" else "%.0f".format(20 * log10(p / 32768.0))
        val using = when (choice) { 0 -> "left"; 1 -> "right"; else -> "both mixed" }
        return "left ${db(sumLeft)} dBFS rms (peak ${peak(peakLeft)}), right ${db(sumRight)} dBFS rms " +
            "(peak ${peak(peakRight)}), using $using (${mode.name.lowercase()}${if (decided) "" else ", undecided"})"
    }

    companion object {
        /** Two seconds at 48 kHz: enough of the call to judge which side carries the voice. */
        const val DECIDE_FRAMES = 96_000L
        /** One channel at least 6 dB louder than the other. */
        const val DOMINANCE = 4.0
        /** Mean power of a -60 dBFS signal: below it the call has had no sound to judge by. */
        val SOUND_FLOOR_POWER = 32768.0 * 32768.0 * 1e-6
        private const val FULL_SCALE_POWER = 32768.0 * 32768.0

        fun mode(name: String?): Mode? = when (name?.lowercase()) {
            "auto" -> Mode.AUTO
            "left" -> Mode.LEFT
            "right" -> Mode.RIGHT
            "mix" -> Mode.MIX
            else -> null // "mono": record mono as before
        }
    }
}

/** A stereo [MicrophoneRecorder] read as mono through [picker]: the rest of capture never sees stereo. */
internal class StereoPickingRecorder(
    private val inner: MicrophoneRecorder,
    private val picker: MicChannelPicker,
) : MicrophoneRecorder by inner {
    private var stereo = ByteArray(0)
    private var mono = ByteArray(0)

    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
        // [size] mono bytes are size / 2 frames, which are size * 2 bytes in stereo.
        val wanted = size / 2 * 4
        if (wanted <= 0) return 0
        if (stereo.size < wanted) stereo = ByteArray(wanted)
        if (mono.size < wanted / 2) mono = ByteArray(wanted / 2)
        val count = inner.read(stereo, 0, wanted)
        if (count <= 0) return count
        val written = picker.toMono(stereo, count, mono)
        mono.copyInto(buffer, offset, 0, written)
        return written
    }
}
