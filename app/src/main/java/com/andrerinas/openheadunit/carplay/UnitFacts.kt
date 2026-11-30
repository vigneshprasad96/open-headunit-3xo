package com.andrerinas.openheadunit.carplay

import com.andrerinas.openheadunit.utils.SystemProperties
import java.io.File

/**
 * What decides the next software ways to wireless CarPlay on this unit, read once, read-only.
 *
 * Found in the car (2.1.2): Android's Bluetooth here "connects" at once without a radio behind it,
 * and the car's module sits behind TopWay's own daemon. What is left for software depends on facts
 * no app API reports, so the check shows them in one line a photo can carry:
 *  - root: a userdebug/eng build or an `su` binary would let a helper talk to the module's serial
 *    line or bring up a radio Android does not use;
 *  - a Bluetooth radio the kernel knows (`/sys/class/bluetooth/hci*`, rfkill of type bluetooth):
 *    many Wi-Fi chips of these units also carry Bluetooth that the vendor leaves unused;
 *  - the Wi-Fi chip's driver, which names the chip.
 * Never throws; anything unreadable is said to be.
 */
object UnitFacts {

    private val SU_PATHS = listOf(
        "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/sbin/su",
        "/vendor/bin/su", "/data/adb/magisk", "/system/app/Superuser.apk",
    )

    data class Facts(
        val buildType: String,
        val debuggable: String,
        val su: List<String>,
        val hci: List<String>?,
        val rfkillBluetooth: List<String>?,
        val wifiDriver: String?,
    ) {
        /** Whether a root helper looks possible. */
        val rootLikely: Boolean get() = su.isNotEmpty() || buildType == "userdebug" || buildType == "eng"

        fun summary(): String = buildString {
            append("build ").append(buildType.ifEmpty { "?" })
            if (debuggable == "1") append(" (debuggable)")
            append("; root: ").append(if (su.isNotEmpty()) "su at ${su.joinToString()}" else if (rootLikely) "possible (debug build)" else "no su found")
            append("; Bluetooth radio seen by the kernel: ")
            append(
                when {
                    hci == null && rfkillBluetooth == null -> "unreadable"
                    hci.isNullOrEmpty() && rfkillBluetooth.isNullOrEmpty() -> "none"
                    else -> (hci.orEmpty() + rfkillBluetooth.orEmpty().map { "rfkill $it" }).joinToString()
                },
            )
            append("; Wi-Fi chip driver: ").append(wifiDriver ?: "unreadable")
        }
    }

    fun collect(): Facts = Facts(
        buildType = prop("ro.build.type"),
        debuggable = prop("ro.debuggable"),
        su = SU_PATHS.filter { runCatching { File(it).exists() }.getOrDefault(false) },
        hci = runCatching { File("/sys/class/bluetooth").list()?.sorted() }.getOrNull(),
        rfkillBluetooth = runCatching {
            File("/sys/class/rfkill").listFiles()?.mapNotNull { dir ->
                val type = runCatching { File(dir, "type").readText().trim() }.getOrNull()
                if (type != "bluetooth") return@mapNotNull null
                val name = runCatching { File(dir, "name").readText().trim() }.getOrNull() ?: dir.name
                val state = runCatching { File(dir, "state").readText().trim() }.getOrNull()
                "$name${state?.let { "=$it" } ?: ""}"
            }
        }.getOrNull(),
        wifiDriver = runCatching { File("/sys/class/net/wlan0/device/driver").canonicalFile.name }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != "driver" },
    )

    private fun prop(key: String): String = runCatching { SystemProperties.get(key, "") }.getOrNull()?.trim().orEmpty()

    /**
     * Where this unit may say the car's own Bluetooth address, which wireless CarPlay must name to the
     * iPhone (it is the device the iPhone is paired with): the ZLink-type module property, Android's
     * stored address, and the adapter (a placeholder for apps on recent Android). Raw values, for the
     * check and the report.
     */
    fun addressCandidates(context: android.content.Context): List<Pair<String, String?>> = listOf(
        "persist.zj.BTmac" to prop("persist.zj.BTmac").ifEmpty { null },
        "settings bluetooth_address" to runCatching {
            android.provider.Settings.Secure.getString(context.contentResolver, "bluetooth_address")
        }.getOrNull(),
        "adapter" to runCatching { CarPlayWireless.adapter(context)?.address }.getOrNull(),
    )

    /** The first candidate that is a real address (not a placeholder), canonical; null if none. */
    fun carBluetoothAddress(context: android.content.Context): String? = addressCandidates(context)
        .firstNotNullOfOrNull { com.shilapi.xcertplay.OpenHeadunitFlags.canonicalBluetoothAddress(it.second) }

    fun addressSummary(context: android.content.Context): String =
        addressCandidates(context).joinToString { (where, value) -> "$where=${value ?: "-"}" }
}
