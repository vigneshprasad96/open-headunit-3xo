package com.shilapi.xcertplay

/**
 * Open Headunit addition, not part of upstream DiPlay: the host's switches and hooks in DiPlay's
 * engine (diagnostics that cost the head unit time and CPU while CarPlay starts, the car's own
 * Bluetooth module for wireless CarPlay, the iPhone's Bluetooth handoff).
 */
object OpenHeadunitFlags {

    /**
     * DiPlay's "temporary lab capture": for two minutes after every connection it streams the iPhone's
     * whole system log over USB, filters it and logs the CarPlay lines. On this unit that is about 50
     * log lines a second on top of the video, and opening the log service delays the connection by
     * ~0.4 s. Off unless someone is debugging the iPhone's side of authentication.
     */
    @Volatile var phoneLogCapture: Boolean = false

    /**
     * Open Headunit 3XO (2.6.5): the running car hotspot's channel from the host (read as root from
     * hostapd), for the iAP2 Wi-Fi details. The XR829 driver reports none, so 0 ("auto") went to the
     * iPhone. Called on an engine thread; null or 0 when unknown.
     */
    @Volatile var hotspotChannel: (() -> Int?)? = null

    /**
     * Wired or wireless CarPlay: the iPhone sent disableBluetooth, asking the car to drop its own
     * Bluetooth link with it so calls and audio go over CarPlay. DiPlay only acts on it for Android's
     * Bluetooth (BYD's, and the wireless bootstrap link); the host drops the link on its own module,
     * except on the [moduleRoute], where that link carries CarPlay's Bluetooth itself. Called on an
     * engine thread, during a live AirPlay session, with the iPhone's Bluetooth address as sent (may
     * be null).
     */
    @Volatile var onBluetoothHandoff: ((deviceId: String?) -> Unit)? = null

    /**
     * Plays CarPlay call audio on the media path (the speakers CarPlay music uses) instead of
     * Android's in-call path, and records the call with the plain microphone. DiPlay does this only
     * once it has turned a BYD's Bluetooth off. TopWay units route Android's in-call audio to their
     * Bluetooth module's phone path, which is silent unless that module carries the call, so with
     * the iPhone's audio set to CarPlay the caller was not heard.
     */
    @Volatile var callsOnMediaPath: Boolean = true

    /**
     * The sample rate offered to the iPhone for music and other sound (DiPlay always offered 48 kHz).
     * The host sets 44100 when the unit's own output runs at 44.1 kHz and the driver chose to match
     * it, so Android does not resample CarPlay's music before the DAC. Read when a session starts.
     */
    @Volatile var entertainmentSampleRate: Int = 48000

    /**
     * The music clock trim ([com.shilapi.xcertplay.media.MediaClockTrim]) learned in an earlier app start:
     * the head unit's audio clock drift, a hardware constant. Set by the host before CarPlay starts; 0 when
     * none was learned yet. Without it every drive re-learned from zero and music sounded rough at first.
     */
    @Volatile var savedClockTrim: Double = 0.0

    /** Called on the audio thread whenever the music clock trim moves, so the host can keep it. */
    @Volatile var onClockTrimLearned: ((Double) -> Unit)? = null

    /**
     * Wireless CarPlay's Bluetooth start through the head unit's own Bluetooth module instead of
     * Android's Bluetooth, for units where apps cannot reach the module (TopWay and other gocsdk
     * units) and Android's own Bluetooth cannot reach the iPhone. Set by the host when the driver
     * chose that route; null keeps DiPlay's Android Bluetooth path. Experimental.
     */
    @Volatile var moduleRoute: ModuleRoute? = null

    /**
     * Called with every CarPlay audio track right after it is built, before it plays, so the host can
     * undo vendor changes to Android's AudioTrack (TopWay mixes the sound of the app it names as its
     * navigation app onto the front speakers only). Audio thread.
     */
    @Volatile var onAudioTrackBuilt: ((android.media.AudioTrack) -> Unit)? = null

    /**
     * The same for a spoken direction or alert, asked first: true when the host has set the track up
     * itself (mixed over the car's radio), and [onAudioTrackBuilt] is then skipped. Audio thread.
     */
    @Volatile var onPromptTrackBuilt: ((android.media.AudioTrack) -> Boolean)? = null

    /**
     * Gain on CarPlay's microphone after the echo canceller, in dB (0 = none). The 3XO's microphone
     * peaked at -13..-28 dBFS on calls and the far end found the driver's voice feeble; neither the
     * platform nor the canceller adds gain on the plain MIC source. Soft-limited near full scale.
     */
    @Volatile var microphoneGainDb: Float = 16f

    /**
     * Which microphone channel CarPlay calls and Siri send (2.6.0): "auto" records stereo and keeps the louder
     * side once the call has had sound, "left"/"right"/"mix" force it, "mono" records mono as before 2.6.0.
     * The car's own Bluetooth records its calls in stereo from the same source. Read when capture starts.
     */
    @Volatile var microphoneChannel: String = "auto"

    /** Call echo suppression (2.6.0): "strong" (-50/-25 dB, since 2.4.9) or "normal" (Speex's -40/-15 dB). */
    @Volatile var echoSuppression: String = "strong"

    /**
     * End every H.264 frame with an access unit delimiter
     * ([com.shilapi.xcertplay.media.MediaCodecSupport.withFrameEndMarker]) so decoders that wait for the
     * next frame before finishing one (the 3XO's Allwinner) show it at once. Read per frame.
     */
    @Volatile var frameEndMarker: Boolean = true

    /**
     * Where CarPlay's car icon (the dock's "back to the car" button) goes: the host's own home, the same
     * screen its Home button opens. Null keeps DiPlay's behaviour, Android's launcher.
     */
    @Volatile var carHomeIntent: ((android.content.Context) -> android.content.Intent)? = null

    interface ModuleRoute {
        /**
         * The module's own Bluetooth address, which the iPhone knows the car by; null when unknown.
         * Any common form ("00025BD350BC", "00:02:5b:d3:50:bc"): the engine canonicalizes it with
         * [canonicalBluetoothAddress], and without a usable one the attempt ends before the Wi-Fi is
         * changed. Blocking, briefly.
         */
        fun localAddress(log: (String) -> Unit): String?

        /**
         * Opens an iAP2 byte link to the iPhone through the module, blocking until the iPhone is
         * linked for CarPlay or [timeoutMillis] passes (then IOException), or [isCancelled] turns true.
         */
        fun connect(timeoutMillis: Long, isCancelled: () -> Boolean, log: (String) -> Unit): ModuleLink
    }

    interface ModuleLink : java.io.Closeable {
        val input: java.io.InputStream
        val output: java.io.OutputStream
    }

    /**
     * A Bluetooth address as iAP2 identification and AirPlay's bluetoothIDs need it,
     * "AA:BB:CC:DD:EE:FF", from the ways daemons write it ("00025BD350BC", "00:02:5b:d3:50:bc",
     * "00-02-5B-D3-50-BC"). Null when it is not twelve hex digits, or is no real device's address:
     * all zeros, Android's placeholder 02:00:00:00:00:00, or the broadcast address.
     */
    fun canonicalBluetoothAddress(raw: String?): String? {
        val hex = raw?.trim()?.replace(":", "")?.replace("-", "")?.uppercase(java.util.Locale.ROOT) ?: return null
        if (hex.length != 12 || hex.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
        return hex.chunked(2).joinToString(":").takeUnless { it in NOT_DEVICE_ADDRESSES }
    }

    private val NOT_DEVICE_ADDRESSES = setOf("00:00:00:00:00:00", "02:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")
}
