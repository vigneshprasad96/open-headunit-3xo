package com.shilapi.xcertplay.media

/**
 * Open Headunit: how long a tiny Opus packet lasts, so it can be played as silence.
 *
 * During a CarPlay call the iPhone sends 3-byte Opus packets whenever nobody speaks (seen on a
 * 3XO, 2026-12-02: 216 of the first 260 packets). The sink used to skip them, so the call's track ran
 * dry at every pause, stopped, and rebuffered: the speaker delay jumped between 0 and ~480 ms, the
 * echo canceller lost its alignment, and the far end heard their own voice. Playing each one as the
 * silence it stands for keeps the track, and the canceller's reference, on one steady timeline.
 *
 * Duration from the packet's TOC byte (RFC 6716 section 3.1): the configuration selects the frame
 * size, the code how many frames follow.
 */
internal object OpusSilence {

    /** Frame size in 48 kHz samples for each of the 32 TOC configurations. */
    private val FRAME_SAMPLES_48K = IntArray(32) { config ->
        when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config % 4]     // SILK: 10/20/40/60 ms
            config < 16 -> intArrayOf(480, 960)[config % 2]                 // hybrid: 10/20 ms
            else -> intArrayOf(120, 240, 480, 960)[config % 4]              // CELT: 2.5/5/10/20 ms
        }
    }

    /** At most 120 ms per packet, as RFC 6716 allows. */
    private const val MAX_SAMPLES_48K = 5760

    /** Samples at 48 kHz that [packet] covers; 0 when it is empty or unreadable. */
    fun samplesAt48k(packet: ByteArray, offset: Int = 0, length: Int = packet.size - offset): Int {
        if (length < 1) return 0
        val toc = packet[offset].toInt() and 0xff
        val frame = FRAME_SAMPLES_48K[toc shr 3]
        val frames = when (toc and 0x03) {
            0 -> 1
            1, 2 -> 2
            else -> if (length < 2) return 0 else (packet[offset + 1].toInt() and 0x3f)
        }
        return (frame * frames).coerceAtMost(MAX_SAMPLES_48K)
    }

    /** 16-bit PCM silence for [packet] at [sampleRate] and [channels]; empty when its length is unknown. */
    fun pcmFor(packet: ByteArray, sampleRate: Int, channels: Int): ByteArray {
        val samples48k = samplesAt48k(packet)
        if (samples48k <= 0 || sampleRate <= 0) return ByteArray(0)
        val frames = samples48k.toLong() * sampleRate / 48_000
        return ByteArray((frames * channels.coerceIn(1, 2) * 2).toInt())
    }
}
