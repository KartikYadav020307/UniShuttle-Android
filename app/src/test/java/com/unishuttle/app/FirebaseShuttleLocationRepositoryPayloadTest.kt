package com.unishuttle.app

import com.unishuttle.app.data.repository.FirebaseShuttleLocationRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class FirebaseShuttleLocationRepositoryPayloadTest {
    @Test
    fun `location update contains only mutable telemetry fields`() {
        val payload = FirebaseShuttleLocationRepository.driverTelemetryPayload(
            latitude = 12.9716,
            longitude = 77.5946,
            heading = 93.5f,
            updatedAtMillis = 1_700_000_000_000L,
        )

        assertEquals(
            setOf("latitude", "longitude", "heading", "updatedAtMillis"),
            payload.keys,
        )
        assertEquals(12.9716, payload["latitude"])
        assertEquals(77.5946, payload["longitude"])
        assertEquals(93.5, payload["heading"])
        assertEquals(1_700_000_000_000L, payload["updatedAtMillis"])
    }

    @Test
    fun `off duty clears telemetry fields without replacing shuttle node`() {
        val payload = FirebaseShuttleLocationRepository.clearDriverTelemetryPayload()

        assertEquals(
            setOf("latitude", "longitude", "heading", "updatedAtMillis"),
            payload.keys,
        )
        assertEquals(setOf(null), payload.values.toSet())
    }

    @Test
    fun `unavailable bearing clears previous heading instead of reporting north`() {
        val payload = FirebaseShuttleLocationRepository.driverTelemetryPayload(
            latitude = 12.9716,
            longitude = 77.5946,
            heading = null,
            updatedAtMillis = 1_700_000_000_000L,
        )

        assertEquals(null, payload["heading"])
    }
}
