package com.andrerinas.openheadunit.utils

import android.content.Context
import android.media.AudioManager

/**
 * What Android's own audio output runs at on this unit. Music played at another rate is resampled
 * by Android's mixer before it reaches the unit's DAC and the car's sound processor, so the CarPlay
 * settings offer the unit's rate when it is 44.1 kHz (CarPlay otherwise always sends 48 kHz).
 */
object AudioOutputInfo {

    /** The primary output's sample rate in Hz, or null when the platform does not say. */
    fun nativeSampleRate(context: Context): Int? = runCatching {
        audio(context)?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
    }.getOrNull()

    fun framesPerBuffer(context: Context): Int? = runCatching {
        audio(context)?.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()
    }.getOrNull()

    /** One line for logs and reports. */
    fun summary(context: Context): String {
        val am = audio(context)
        val volume = runCatching {
            "${am?.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}"
        }.getOrDefault("?")
        return "Android audio output: ${nativeSampleRate(context) ?: "?"} Hz, " +
            "${framesPerBuffer(context) ?: "?"} frames per buffer; media volume $volume"
    }

    private fun audio(context: Context): AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
}
