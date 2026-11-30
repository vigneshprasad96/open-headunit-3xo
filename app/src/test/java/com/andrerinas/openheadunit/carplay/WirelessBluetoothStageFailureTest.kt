package com.andrerinas.openheadunit.carplay

import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.ConnectionFailureException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Wireless CarPlay's Bluetooth stage: its failures count against the startup retries, so a link
 * that never answers stops with guidance instead of being retried forever.
 */
class WirelessBluetoothStageFailureTest {

    @Test
    fun plainIoFailureBecomesRetryableNoAnswer() {
        val timeout = IOException("Timed out after 15000ms connecting RFCOMM to AA:BB:CC:DD:EE:FF")
        val reported = WirelessStartupPolicy.bluetoothStageFailure(timeout) as WirelessStartupException
        assertEquals(WirelessStartupFailure.BLUETOOTH_NO_ANSWER, reported.reason)
        assertEquals(timeout.message, reported.message)
        assertNull(reported.knownCause)
        assertSame(timeout, reported.cause)
        assertTrue(reported.reason.retryable)
    }

    @Test
    fun iphoneNotPairedKeepsItsCauseForTheScreen() {
        val notPaired = ConnectionFailureException(ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED, "not paired")
        val reported = WirelessStartupPolicy.bluetoothStageFailure(notPaired) as WirelessStartupException
        assertEquals(WirelessStartupFailure.BLUETOOTH_NO_ANSWER, reported.reason)
        assertEquals(ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED, reported.knownCause)
        // CarPlayController.fail reads the startup reason and the cause from the chain like this.
        val chain = generateSequence<Throwable>(reported) { it.cause }.toList()
        assertEquals(WirelessStartupFailure.BLUETOOTH_NO_ANSWER,
            chain.filterIsInstance<WirelessStartupException>().first().reason)
        assertEquals(ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED, chain.firstNotNullOfOrNull {
            (it as? ConnectionFailureException)?.reason ?: (it as? WirelessStartupException)?.knownCause
        })
    }

    @Test
    fun failuresWithTheirOwnReasonOrNotIoAreKept() {
        val unusable = WirelessStartupException(WirelessStartupFailure.BLUETOOTH_UNUSABLE, "no socket manager")
        assertSame(unusable, WirelessStartupPolicy.bluetoothStageFailure(unusable))
        val carModule = WirelessStartupException(WirelessStartupFailure.CAR_BLUETOOTH_NO_ANSWER,
            WirelessStartupPolicy.CAR_BLUETOOTH_NO_ANSWER_MESSAGE)
        assertSame(carModule, WirelessStartupPolicy.bluetoothStageFailure(carModule))
        val bug = IllegalStateException("bug")
        assertSame(bug, WirelessStartupPolicy.bluetoothStageFailure(bug))
    }

    @Test
    fun newBluetoothFailuresAreRetriedWithinTheBudgetOthersStay() {
        assertTrue(WirelessStartupFailure.BLUETOOTH_NO_ANSWER.retryable)
        assertTrue(WirelessStartupFailure.CAR_BLUETOOTH_NO_ANSWER.retryable)
        assertFalse(WirelessStartupFailure.BLUETOOTH_UNUSABLE.retryable)
        assertTrue(WirelessStartupFailure.FIRST_TCP_TIMEOUT.retryable)
        assertEquals("The car's Bluetooth did not answer. Another app may be using it.",
            WirelessStartupPolicy.CAR_BLUETOOTH_NO_ANSWER_MESSAGE)
        assertEquals(30_000L, WirelessStartupPolicy.BLUETOOTH_LINK_READY_MILLIS)
    }
}
