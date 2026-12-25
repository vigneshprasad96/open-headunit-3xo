package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.ConnectionFailureException
import java.io.IOException

object WirelessStartupPolicy {
    const val HOTSPOT_READY_MILLIS = 15_000L
    const val INTERFACE_POLL_MILLIS = 250L
    const val STABLE_SAMPLES = 3
    /**
     * Open Headunit 3XO (2.6.3): two minutes, not 30 s. The 3XO's hotspot is 2.4 GHz, which an iPhone
     * does not join from CarPlay's Wi-Fi details; it joins once the driver picks the network, and
     * every 30 s restart (six in a row) took the hotspot's CarPlay service away while that happened.
     */
    const val FIRST_TCP_MILLIS = 120_000L
    /**
     * After the phone's session SETUP (deviceID), a good connection renders a frame within
     * 0.2–0.5s. Five seconds is about ten times that headroom, so a handshake that never
     * reaches a session retries sooner. The first-TCP budget only covers joining Wi-Fi
     * before any connection. TCP keepalive's 20s peer-health deadline does not fail bring-up.
     */
    const val SETUP_SESSION_WAIT_MILLIS = 5_000L
    const val MAX_STARTUP_RETRIES = 5
    const val STABLE_SESSION_MILLIS = 60_000L

    /**
     * Open Headunit: how long the iPhone has to answer the iAP2 link over Bluetooth (the marker
     * echo and the link synchronization) once the link is open. A real iPhone answers within a
     * second or two; without this a link that carries nothing waited out the five-minute
     * identification limit at "Wireless CarPlay control running".
     */
    const val BLUETOOTH_LINK_READY_MILLIS = 30_000L

    /** Open Headunit: the words of [WirelessStartupFailure.CAR_BLUETOOTH_NO_ANSWER]. */
    const val CAR_BLUETOOTH_NO_ANSWER_MESSAGE = "The car's Bluetooth did not answer. Another app may be using it."

    /**
     * Open Headunit: what a failure in wireless CarPlay's Bluetooth stage (choosing the iPhone,
     * opening the link to it, the iPhone answering iAP2 over it) is reported as. Plain I/O failures
     * there, and an iPhone that is not paired or not chosen, become
     * [WirelessStartupFailure.BLUETOOTH_NO_ANSWER], so they count against [MAX_STARTUP_RETRIES]
     * instead of being retried forever; a [ConnectionFailureCause] still decides what the screen
     * says. A failure that already has a startup reason keeps it, and anything that is not an
     * [IOException] is left as it is.
     */
    fun bluetoothStageFailure(error: Throwable): Throwable {
        if (error !is IOException || error is WirelessStartupException) return error
        return WirelessStartupException(
            WirelessStartupFailure.BLUETOOTH_NO_ANSWER,
            error.message ?: error.javaClass.simpleName,
            (error as? ConnectionFailureException)?.reason,
        ).apply { initCause(error) }
    }
}

enum class WirelessStartupFailure {
    HOTSPOT_NOT_READY, FIRST_TCP_TIMEOUT, HOTSPOT_CONFIGURATION,

    /** The head unit's Android Bluetooth accepts connections that reach no phone. */
    BLUETOOTH_UNUSABLE,

    /** Android 13+ asked to turn the car hotspot off for Wi-Fi Direct, and the driver said no. */
    WIFI_DIRECT_BESIDE_HOTSPOT,

    /**
     * Open Headunit: wireless CarPlay's Bluetooth start did not reach the iPhone: it is not paired,
     * the link to it could not be opened, or the iPhone did not answer iAP2 over it in time
     * ([WirelessStartupPolicy.BLUETOOTH_LINK_READY_MILLIS]). Retried within the startup budget.
     */
    BLUETOOTH_NO_ANSWER,

    /**
     * Open Headunit: on the car's-module route the module itself did not answer (no address from
     * its daemon): another app may hold the daemon's only client. Found before the Wi-Fi is
     * changed; retried within the startup budget.
     */
    CAR_BLUETOOTH_NO_ANSWER;

    /** False when no further attempt can change what went wrong. */
    val retryable: Boolean get() = this != HOTSPOT_CONFIGURATION && this != BLUETOOTH_UNUSABLE &&
        this != WIFI_DIRECT_BESIDE_HOTSPOT
}

class WirelessStartupException(
    val reason: WirelessStartupFailure,
    message: String,
    val knownCause: ConnectionFailureCause? = null,
) : IOException(message)
