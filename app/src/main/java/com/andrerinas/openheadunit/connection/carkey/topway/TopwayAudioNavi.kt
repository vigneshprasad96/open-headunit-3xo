package com.andrerinas.openheadunit.connection.carkey.topway

import android.media.AudioTrack
import com.andrerinas.openheadunit.utils.AppLog
import java.io.File

/**
 * TopWay changed Android's own AudioTrack (seen in the 3XO's log, 2026-12-02): every track reads
 * `/data/tw/navi_name`, and when that names this app it sets its `mNavi` field, then writes
 * `/sys/devices/virtual/tw/misc/navi` on play and stop. The car then mixes the sound like voice
 * prompts, on the front speakers only, over the radio. This unit's file names this app (the
 * driver chose it for the NAV button), so all of CarPlay's music and calls came from the front.
 *
 * [clear] turns `mNavi` off on a track before it plays, so the car plays it as ordinary media on
 * every speaker. The NAV button keeps opening this app. The field is a TopWay addition to a
 * framework class; it is reachable after [TwUtilChannel.exemptTopwayClasses].
 */
object TopwayAudioNavi {

    const val NAVI_NAME_FILE = "/data/tw/navi_name"
    private const val FIELD = "mNavi"

    @Volatile private var field: java.lang.reflect.Field? = null
    @Volatile private var looked = false
    @Volatile private var reported = false

    /** Whether TopWay's file names [packageName] as its navigation app. */
    fun namesApp(packageName: String): Boolean = runCatching {
        File(NAVI_NAME_FILE).readLines().any { it.trim() == packageName }
    }.getOrDefault(false)

    /** Turns TopWay's navigation flag off on [track]; true when it was on and now is off. */
    fun clear(track: AudioTrack): Boolean {
        val f = lookUp() ?: return false
        return try {
            val was = f.getBoolean(track)
            if (was) f.setBoolean(track, false)
            if (!reported) {
                reported = true
                AppLog.i("TopwayAudioNavi: AudioTrack.$FIELD was $was; ${if (was) "turned off, so CarPlay plays on every speaker" else "nothing to do"}")
            }
            was
        } catch (e: Throwable) {
            if (!reported) {
                reported = true
                AppLog.w("TopwayAudioNavi: could not change AudioTrack.$FIELD: ${e.javaClass.simpleName}: ${e.message}")
            }
            false
        }
    }

    /** Turns TopWay's navigation flag on, so the unit mixes [track] over the radio; false when it cannot. */
    fun mixOverRadio(track: AudioTrack): Boolean {
        val f = lookUp() ?: return false
        return runCatching { f.setBoolean(track, true); f.getBoolean(track) }.getOrDefault(false)
    }

    private fun lookUp(): java.lang.reflect.Field? {
        if (looked) return field
        synchronized(this) {
            if (looked) return field
            looked = true
            if (!TwUtilChannel.available) return null
            TwUtilChannel.exemptTopwayClasses()
            field = try {
                AudioTrack::class.java.getDeclaredField(FIELD).apply { isAccessible = true }
            } catch (e: Throwable) {
                val names = runCatching {
                    AudioTrack::class.java.declaredFields.map { it.name }.filter { it.contains("navi", ignoreCase = true) }
                }.getOrDefault(emptyList())
                AppLog.w("TopwayAudioNavi: AudioTrack.$FIELD not reachable (${e.javaClass.simpleName}); navi-like fields: $names")
                null
            }
            return field
        }
    }
}
