package com.unishuttle.app.data.repository

import com.unishuttle.app.domain.model.ShuttleLocation
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveShuttleTelemetryFreshnessTest {
    @Test
    fun `only valid coordinates with timestamps within five minute window are emitted`() {
        val now = 1_000_000L
        val shuttles = listOf(
            shuttle("at-cutoff", latitude = 12.97, longitude = 79.15, updatedAt = now - 300_000L),
            shuttle("fresh", latitude = 12.98, longitude = 79.16, updatedAt = now - 1L),
            shuttle("now", latitude = 13.0, longitude = 79.17, updatedAt = now),
            shuttle("stale", latitude = 12.97, longitude = 79.15, updatedAt = now - 300_001L),
            shuttle("skewed-future", latitude = 12.97, longitude = 79.15, updatedAt = now + 60_000L),
            shuttle("far-future", latitude = 12.97, longitude = 79.15, updatedAt = now + 60_001L),
            shuttle("bad-latitude", latitude = 90.01, longitude = 79.15, updatedAt = now),
            shuttle("bad-longitude", latitude = 12.97, longitude = -180.01, updatedAt = now),
            shuttle("nan-latitude", latitude = Double.NaN, longitude = 79.15, updatedAt = now),
        )

        val visible = FirebaseShuttleLocationRepository.filterFreshShuttles(shuttles, now)

        assertEquals(listOf("at-cutoff", "fresh", "now", "skewed-future"), visible.map { it.id })
    }

    private fun shuttle(
        id: String,
        latitude: Double,
        longitude: Double,
        updatedAt: Long,
    ) = ShuttleLocation(id, latitude, longitude, heading = 0f, updatedAtMillis = updatedAt)
}
