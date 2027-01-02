package com.andrerinas.openheadunit.carplay

/** The phone's Wi-Fi link for the drive log (2.8.3); see [WifiJoinLog.linkQuality]. */
object WifiLinkLine {
    private val FIELDS = listOf("inactive time", "rx packets", "tx packets", "tx retries", "tx failed",
        "signal", "signal avg", "tx bitrate", "rx bitrate")

    /** `iw station dump` on one line, without the phone's address; what it said instead when there is no phone. */
    fun of(out: String?): String {
        if (out == null) return "not readable (local ADB not allowed?)"
        val phones = out.split(Regex("(?m)^Station ")).drop(1)
        if (phones.isEmpty()) return if (out.isBlank()) "no phone on the hotspot" else out.trim().lines().first().take(160)
        return phones.joinToString(" | ") { phone ->
            phone.lines().mapNotNull { line ->
                val name = line.substringBefore(':').trim()
                if (name in FIELDS) "$name=${line.substringAfter(':').trim().replace(Regex("\\s+"), " ")}" else null
            }.joinToString(", ")
        }
    }
}
