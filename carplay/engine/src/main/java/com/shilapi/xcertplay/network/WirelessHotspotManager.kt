package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.Closeable
import java.net.InetAddress

enum class WirelessHotspotBackend(val label: String) {
    WIFI_P2P("Wi-Fi P2P"),
    LOCAL_ONLY_HOTSPOT("LocalOnlyHotspot"),
    MANUAL_HOTSPOT("Manual hotspot"),
    EXISTING_WIFI("Existing Wi-Fi / Same LAN"),
}

/** The live Wi-Fi credentials and interface details for a wireless CarPlay network. */
class WirelessHotspotInfo(
    val ssid: String,
    val passphrase: String,
    val security: Iap2WirelessSecurity,
    val channel: Int,
    val frequencyMHz: Int?,
    val bssid: String?,
    val interfaceName: String?,
    val hostAddress: InetAddress?,
    val bandLabel: String,
    val backend: WirelessHotspotBackend,
    /** Addresses on the selected interface that discovery and TCP must both serve. */
    val hostAddresses: List<InetAddress> = listOfNotNull(hostAddress),
    /** Wi-Fi AP hint for 0x5703; independent of the receiver's AirPlay identity in [bssid]. */
    val accessPointBssid: ByteArray? = null,
) {
    override fun toString(): String =
        "WirelessHotspotInfo(backend=${backend.label}, ssid='$ssid', " +
            "passphrase=<redacted>, security=$security, channel=$channel, " +
            "frequencyMHz=$frequencyMHz, bssid='$bssid', interfaceName=$interfaceName, " +
            "hostAddress=$hostAddress, bandLabel='$bandLabel')"
}

/** Prepares a wireless network and owns only the resources acquired by this manager. */
interface WirelessHotspotManager : Closeable {
    /**
     * Creates or attaches to a wireless network and waits up to [timeoutMillis] for its live
     * configuration and interface. Implementations must not be called on the main thread.
     */
    fun start(timeoutMillis: Long): WirelessHotspotInfo

    /** 发布之前确认本轮选定的接口和地址仍可用。 */
    fun validateReady() {}

    /** The authenticated wireless session has rendered CarPlay; AP creation alone is insufficient. */
    fun onCarPlayConfirmed() {}

    /** Counts reported by the framework, when available; never contains station identities. */
    fun connectionDiagnosticSnapshot(): String = "association=not_exposed"
}

/**
 * Converts IEEE 802.11 frequency in MHz to its channel number.
 *
 * Android's [android.net.wifi.p2p.WifiP2pGroup.getFrequency] reports MHz, while the iAP2
 * wireless CarPlay payload expects a channel number.
 */
internal fun wifiFrequencyMhzToChannel(frequencyMHz: Int): Int? = when {
    frequencyMHz in 2412..2472 && (frequencyMHz - 2407) % 5 == 0 ->
        (frequencyMHz - 2407) / 5
    frequencyMHz == 2484 -> 14
    frequencyMHz in 5160..5895 && (frequencyMHz - 5000) % 5 == 0 ->
        (frequencyMHz - 5000) / 5
    frequencyMHz in 5955..7115 && (frequencyMHz - 5950) % 5 == 0 ->
        (frequencyMHz - 5950) / 5
    else -> null
}

/** Converts an IEEE 802.11 channel number to MHz when its band is known. */
internal fun wifiChannelToFrequencyMhz(channel: Int, band: Int? = null): Int? = when {
    channel == 0 -> null
    band == 1 && channel in 1..13 -> 2407 + channel * 5
    band == 1 && channel == 14 -> 2484
    band == 2 && channel in 32..177 -> 5000 + channel * 5
    band == 4 && channel in 1..233 -> 5950 + channel * 5
    else -> null
}

/** Maps Android's [android.net.wifi.SoftApConfiguration] band constants to a user-facing label. */
internal fun wifiBandLabel(band: Int?): String? = when (band) {
    1 -> "2.4 GHz"
    2 -> "5 GHz"
    3 -> "2.4 / 5 GHz (auto)"
    4 -> "6 GHz"
    else -> null
}

/** WifiConfiguration uses 0/1/-1; SoftApConfiguration uses a 1/2/4 bit mask. */
internal fun legacyHotspotBandToSoftApBand(band: Int?): Int? = when (band) {
    0 -> 1
    1 -> 2
    -1 -> 3
    else -> null
}

/**
 * Returns only a channel observed from Android. An unknown channel must stay unknown instead of
 * echoing the user's desired channel back to the iPhone in 0x5703.
 */
/**
 * Open Headunit: the channel the hotspot on [iface] is really on, read from the Wi-Fi driver, 0 when no
 * source names one within [budgetMillis].
 *
 * TopWay's Android 10 picks a random 2.4 GHz channel at every hotspot start and reports none to apps, so
 * 0x5703 said channel 0 ("auto") and an iPhone already on home Wi-Fi stayed there. Sources, in order:
 * the driver's Wireless Extensions frequency (SIOCGIWFREQ, no shell; the 3XO's XRadio is a cfg80211
 * driver), then `iw dev <iface> info`, then the `[in use]` entry of `iw dev <iface> survey dump`, with
 * iw tried by name and at its usual paths. Retried while the access point is still coming up. Each
 * source's answer is logged once.
 */
internal fun hotspotDriverChannel(
    iface: String,
    bandLabel: String?,
    log: (String) -> Unit,
    budgetMillis: Long = 2_500,
    sleep: (Long) -> Unit = { Thread.sleep(it) },
): Int {
    val logged = HashSet<String>()
    fun note(line: String) { if (logged.add(line)) log(line) }
    val deadline = System.nanoTime() + budgetMillis * 1_000_000
    // Open Headunit 3XO (2.6.5): the host's reading (hostapd, as root) when it has one.
    com.shilapi.xcertplay.OpenHeadunitFlags.hotspotChannel?.let { host ->
        runCatching { host() }.getOrNull()?.takeIf { it > 0 }?.let {
            log("hotspot channel $it from the host (hostapd)")
            return it
        }
    }
    var attempt = 0
    while (true) {
        attempt++
        val reading = runCatching { LegacyHotspotRadio.read(iface, bandLabel) }.getOrNull()
        val driverChannel = reading?.frequencyMHz?.let(::wifiFrequencyMhzToChannel) ?: 0
        note("hotspot channel driver iface=$iface channel=$driverChannel" +
            (reading?.error?.let { " ($it)" } ?: reading?.frequencyMHz?.let { " ($it MHz)" } ?: ""))
        if (driverChannel > 0) return driverChannel.also { log("hotspot channel $it from the driver after $attempt tries") }
        val info = runIw(listOf("dev", iface, "info"), ::note)
        val infoChannel = info?.let(::iwInfoChannel) ?: 0
        if (info != null) note("hotspot iw info iface=$iface channel=$infoChannel raw=${info.oneLine()}")
        if (infoChannel > 0) return infoChannel.also { log("hotspot channel $it from iw info after $attempt tries") }
        val survey = runIw(listOf("dev", iface, "survey", "dump"), ::note)
        val surveyChannel = survey?.let(::iwSurveyChannel) ?: 0
        if (survey != null) note("hotspot iw survey iface=$iface channel=$surveyChannel")
        if (surveyChannel > 0) return surveyChannel.also { log("hotspot channel $it from iw survey after $attempt tries") }
        if (System.nanoTime() >= deadline) {
            log("hotspot channel unknown after $attempt tries; 0x5703 says channel 0")
            return 0
        }
        sleep(400)
    }
}

/** "channel 6 (2437 MHz), width: 20 MHz" in `iw dev <iface> info`; 0 when it names none. */
fun iwInfoChannel(text: String): Int {
    Regex("""channel (\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { if (it > 0) return it }
    return Regex("""\((\d{4}) MHz\)""").find(text)?.groupValues?.get(1)?.toIntOrNull()
        ?.let(::wifiFrequencyMhzToChannel) ?: 0
}

/** The "frequency: 2437 MHz [in use]" entry of `iw dev <iface> survey dump`; 0 when none is in use. */
fun iwSurveyChannel(text: String): Int =
    Regex("""frequency:\s*(\d{4}) MHz \[in use\]""").find(text)?.groupValues?.get(1)?.toIntOrNull()
        ?.let(::wifiFrequencyMhzToChannel) ?: 0

private val IW_PATHS = listOf("iw", "/system/bin/iw", "/vendor/bin/iw", "/system/xbin/iw")

/** Runs iw with [args] from the first path that starts, killing it after 2 s; null when none ran. */
private fun runIw(args: List<String>, note: (String) -> Unit): String? {
    for (path in IW_PATHS) {
        val process = try {
            ProcessBuilder(listOf(path) + args).redirectErrorStream(true).start()
        } catch (error: Exception) {
            note("hotspot iw $path unavailable: ${error.javaClass.simpleName}")
            continue
        }
        return try {
            val output = StringBuilder()
            val reader = Thread {
                runCatching { process.inputStream.bufferedReader().use { output.append(it.readText()) } }
            }.apply { isDaemon = true; start() }
            reader.join(2_000)
            if (reader.isAlive) { note("hotspot iw $path ${args.joinToString(" ")} timed out"); null }
            else output.toString()
        } finally {
            process.destroy()
        }
    }
    return null
}

private fun String.oneLine(): String = replace(Regex("\\s+"), " ").take(200)

internal fun observedManualHotspotChannel(
    apChannel: Int,
    connectionFrequencyMHz: Int?,
    scanFrequencyMHz: Int?,
    apFrequencyMHz: Int?,
): Int {
    if (apChannel > 0) return apChannel
    connectionFrequencyMHz?.let(::wifiFrequencyMhzToChannel)?.let { return it }
    scanFrequencyMHz?.let(::wifiFrequencyMhzToChannel)?.let { return it }
    apFrequencyMHz?.let(::wifiFrequencyMhzToChannel)?.let { return it }
    return 0
}
