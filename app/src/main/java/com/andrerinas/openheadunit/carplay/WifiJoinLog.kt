package com.andrerinas.openheadunit.carplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.andrerinas.openheadunit.utils.AppLog

/**
 * 2.7.0 diagnostic: what the unit's own Wi-Fi stack saw while an iPhone was meant to join the car hotspot.
 * The app cannot see Wi-Fi association; the unit's system log can (hostapd: a station associating,
 * authenticating, the WPA key handshake completing or failing, deauthentication). The ADB shell user may
 * read that log (log group), so after each wireless CarPlay attempt it is copied into the drive log.
 * Read only; lines naming a passphrase or key are left out.
 */
object WifiJoinLog {
    private val main = Handler(Looper.getMainLooper())
    private const val FILTER =
        "hostapd|AP-STA|IEEE 802.11|STA [0-9a-f:]{17}|4-Way|4-way|EAPOL|WPA:|RSN|deauth|disassoc|SoftAp|softap|Tethering|wificond|wlan0"

    /** A wireless attempt began: copy the Wi-Fi log after it had time to join, and again at its 2-minute limit. */
    fun attemptStarted(context: Context, reason: String) {
        val app = context.applicationContext
        main.postDelayed({ capture(app, "45 s into the wireless start ($reason)") }, 45_000)
        main.postDelayed({ capture(app, "at the 2-minute limit of the wireless start ($reason)") }, 125_000)
    }

    /** A session started: what led up to it. */
    fun sessionStarted(context: Context) {
        capture(context.applicationContext, "when the CarPlay session started")
        linkQuality(context.applicationContext, "the CarPlay session started")
    }

    /**
     * 2.8.3: how well the phone on the hotspot is heard (signal, resends, speed). On 2027-01-02 four attempts
     * ended after about 10 s with hardly a packet from the iPhone, and nothing in the log said why.
     */
    fun linkQuality(context: Context, why: String) {
        Thread({
            val out = runCatching {
                RootAccess.shellCommand(context, "iw dev wlan0 station dump 2>&1 | head -60")
            }.getOrNull()
            AppLog.i("WifiJoinLog: link, $why: ${WifiLinkLine.of(out)}")
        }, "oh-wifi-link-log").apply { isDaemon = true }.start()
    }

    fun capture(context: Context, why: String) {
        Thread({
            val out = runCatching {
                RootAccess.shellCommand(context,
                    "logcat -d -v time -b main,system 2>/dev/null | grep -E '$FILTER' | " +
                        "grep -v -i -E 'OPENHU|xcertplay|diplay|passphrase|psk=|password|preSharedKey|key=' | tail -300")
            }.getOrNull()
            if (out == null) {
                AppLog.i("WifiJoinLog: $why: the unit's Wi-Fi log is not readable (local ADB not allowed?)")
                return@Thread
            }
            val lines = out.lines().filter { it.isNotBlank() }
            AppLog.i("WifiJoinLog: $why: ${lines.size} lines from the unit's Wi-Fi log follow")
            lines.forEach { AppLog.i("WifiJoinLog: | ${it.take(220)}") }
        }, "oh-wifi-join-log").apply { isDaemon = true }.start()
    }
}
