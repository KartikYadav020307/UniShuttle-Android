package com.unishuttle.app

import com.unishuttle.app.driver.DriverBroadcastStatus
import com.unishuttle.app.driver.DriverServiceBridge
import com.unishuttle.app.presentation.ui.screen.driver.BroadcastBadgeKind
import com.unishuttle.app.presentation.ui.screen.driver.formatCoordinates
import com.unishuttle.app.presentation.ui.screen.driver.formatRelativeAge
import com.unishuttle.app.presentation.ui.screen.driver.resolveBroadcastUiSummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverBroadcastStatusTest {

    @Test
    fun `bridge tracks fix received, upload success, error, and reset across shifts`() = runBlocking {
        val bridge = DriverServiceBridge()

        bridge.updateLocationEnabled(false)
        assertEquals(false, bridge.broadcastStatus.value.isLocationEnabled)

        bridge.registerService(isFixture = false) { }
        assertEquals(false, bridge.broadcastStatus.value.isLocationEnabled)
        assertEquals(0L, bridge.broadcastStatus.value.sentCount)

        bridge.recordLocationFix(28.51891, 77.04195, 14.2f, receivedAtMillis = 1_000L)
        assertEquals(1_000L, bridge.broadcastStatus.value.lastFixReceivedAtMillis)
        assertNull(bridge.broadcastStatus.value.lastSentAtMillis)

        bridge.recordLocationError("Network offline", atMillis = 1_500L)
        assertEquals("Network offline", bridge.broadcastStatus.value.lastErrorMessage)
        assertEquals(1_500L, bridge.broadcastStatus.value.lastErrorAtMillis)

        bridge.recordLocationSent(28.51892, 77.04196, 11.8f, sentAtMillis = 2_000L)
        val afterSend = bridge.broadcastStatus.value
        assertEquals(2_000L, afterSend.lastSentAtMillis)
        assertEquals(1L, afterSend.sentCount)
        assertEquals(true, afterSend.isLocationEnabled)
        assertNull(afterSend.lastErrorMessage)
        assertNull(afterSend.lastErrorAtMillis)

        bridge.resetBroadcastStatus()
        val afterReset = bridge.broadcastStatus.value
        assertEquals(0L, afterReset.sentCount)
        assertNull(afterReset.lastSentAtMillis)
        assertNull(afterReset.lastFixReceivedAtMillis)
        assertEquals(true, afterReset.isLocationEnabled)
    }

    @Test
    fun `resolveBroadcastUiSummary reports GPS_OFF before any other state`() {
        val summary = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = false,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 90_000L,
                sentCount = 3L,
                lastErrorMessage = "GPS signal unavailable",
                lastErrorAtMillis = 95_000L,
            ),
            nowMillis = 100_000L,
        )

        assertEquals(BroadcastBadgeKind.GPS_OFF, summary.badgeKind)
        assertEquals("GPS OFF", summary.badgeText)
        assertTrue(summary.details!!.contains("10s ago"))
        assertEquals("GPS signal unavailable", summary.errorText)
    }

    @Test
    fun `resolveBroadcastUiSummary reports WAITING GPS and UPLOADING transitions`() {
        val waiting = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.WAITING, waiting.badgeKind)
        assertEquals("WAITING GPS", waiting.badgeText)

        val uploading = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastFixReceivedAtMillis = 98_000L,
                lastLatitude = 28.51891,
                lastLongitude = 77.04195,
                lastAccuracyMeters = 9.4f,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.WAITING, uploading.badgeKind)
        assertEquals("UPLOADING", uploading.badgeText)
        assertNotNull(uploading.details)
        assertTrue(uploading.details.orEmpty().contains("28.51891"))
        assertTrue(uploading.details.orEmpty().contains("±9 m"))
    }

    @Test
    fun `resolveBroadcastUiSummary reports LIVE vs DELAYED based on 20s cutoff`() {
        val live = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 80_001L,
                sentCount = 1L,
                lastLatitude = 28.51891,
                lastLongitude = 77.04195,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.LIVE, live.badgeKind)
        assertEquals("LIVE", live.badgeText)
        assertTrue(live.headline.contains("1 update sent"))

        val delayed = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 80_000L,
                sentCount = 5L,
                lastLatitude = 28.51891,
                lastLongitude = 77.04195,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.DELAYED, delayed.badgeKind)
        assertEquals("DELAYED", delayed.badgeText)
        assertTrue(delayed.headline.contains("5 updates sent"))
    }

    @Test
    fun `resolveBroadcastUiSummary shows WRITE FAILED when error is newer than last send`() {
        val failed = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 90_000L,
                lastErrorMessage = "Permission denied by Realtime Database rules.",
                lastErrorAtMillis = 90_000L,
                sentCount = 2L,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.ERROR, failed.badgeKind)
        assertEquals("WRITE FAILED", failed.badgeText)
        assertEquals("Permission denied by Realtime Database rules.", failed.errorText)
    }

    @Test
    fun `resolveBroadcastUiSummary ignores stale error older than last successful send`() {
        val recovered = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 95_000L,
                lastErrorMessage = "Temporary timeout",
                lastErrorAtMillis = 90_000L,
                sentCount = 4L,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.LIVE, recovered.badgeKind)
        assertNull(recovered.errorText)
    }

    @Test
    fun `bridge separates GPS availability from RTDB write errors and recovers on fix or re-enable`() = runBlocking {
        val bridge = DriverServiceBridge()

        bridge.updateLocationAvailability(available = false, message = "GPS signal unavailable")
        assertEquals(false, bridge.broadcastStatus.value.isLocationAvailable)
        assertEquals("GPS signal unavailable", bridge.broadcastStatus.value.locationStatusMessage)
        assertNull(bridge.broadcastStatus.value.lastErrorMessage)

        bridge.recordLocationFix(28.51891, 77.04195, 10.0f, receivedAtMillis = 1_000L)
        assertEquals(true, bridge.broadcastStatus.value.isLocationAvailable)
        assertNull(bridge.broadcastStatus.value.locationStatusMessage)

        bridge.updateLocationEnabled(false)
        bridge.updateLocationAvailability(available = false, message = "Device Location (GPS) is turned off.")
        bridge.updateLocationEnabled(true)
        assertEquals(true, bridge.broadcastStatus.value.isLocationEnabled)
        assertEquals(true, bridge.broadcastStatus.value.isLocationAvailable)
        assertNull(bridge.broadcastStatus.value.locationStatusMessage)
    }

    @Test
    fun `resolveBroadcastUiSummary reports NO_GPS separately from WRITE FAILED`() {
        val noGps = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 90_000L,
                sentCount = 3L,
                isLocationAvailable = false,
                locationStatusMessage = "GPS signal unavailable — move outdoors.",
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.NO_GPS, noGps.badgeKind)
        assertEquals("NO GPS", noGps.badgeText)
        assertEquals("GPS signal unavailable — move outdoors.", noGps.errorText)
        assertTrue(noGps.headline.contains("10s ago"))

        val writeFailedStillWins = resolveBroadcastUiSummary(
            isOnDuty = true,
            isLocationEnabled = true,
            status = DriverBroadcastStatus(
                lastSentAtMillis = 90_000L,
                sentCount = 3L,
                isLocationAvailable = false,
                locationStatusMessage = "GPS signal unavailable",
                lastErrorMessage = "Upload timed out",
                lastErrorAtMillis = 95_000L,
            ),
            nowMillis = 100_000L,
        )
        assertEquals(BroadcastBadgeKind.ERROR, writeFailedStillWins.badgeKind)
        assertEquals("WRITE FAILED", writeFailedStillWins.badgeText)
        assertEquals("Upload timed out", writeFailedStillWins.errorText)
    }

    @Test
    fun `formatRelativeAge and formatCoordinates handle boundary values`() {
        assertEquals("0s ago", formatRelativeAge(timestampMillis = 5_000L, nowMillis = 1_000L))
        assertEquals("59s ago", formatRelativeAge(timestampMillis = 1_000L, nowMillis = 60_000L))
        assertEquals("1m 0s ago", formatRelativeAge(timestampMillis = 0L, nowMillis = 60_000L))
        assertEquals("2m 5s ago", formatRelativeAge(timestampMillis = 0L, nowMillis = 125_000L))
        assertEquals("1h ago", formatRelativeAge(timestampMillis = 0L, nowMillis = 3_600_000L))

        assertEquals("28.51891, 77.04195 (±12 m)", formatCoordinates(28.5189124, 77.0419466, 12.7f))
        assertEquals("28.51891, 77.04195", formatCoordinates(28.5189124, 77.0419466, null))
        assertEquals("28.51891, 77.04195", formatCoordinates(28.5189124, 77.0419466, Float.NaN))
        assertEquals("28.51891, 77.04195", formatCoordinates(28.5189124, 77.0419466, -1f))
    }
}
