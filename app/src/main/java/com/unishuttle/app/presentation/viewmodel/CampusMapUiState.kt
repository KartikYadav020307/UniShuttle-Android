package com.unishuttle.app.presentation.viewmodel

import com.unishuttle.app.domain.model.CampusLatLng
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.RouteGeometry
import com.unishuttle.app.domain.model.ShuttleLocation
import com.unishuttle.app.domain.model.ShuttleStop
import com.unishuttle.app.domain.model.StopAlert
import com.unishuttle.app.domain.model.StopEta

data class CampusMapUiState(
    val shuttles: List<ShuttleLocation> = emptyList(),
    val stops: List<ShuttleStop> = emptyList(),
    val routes: List<CampusRoute> = emptyList(),
    val selectedRouteId: String? = null, // null represents "All routes"
    val routeGeometries: List<RouteGeometry> = emptyList(),
    val stopEtas: List<StopEta> = emptyList(),
    val activeAlerts: List<StopAlert> = emptyList(),
    val selectedStopId: String? = null,
    val isUsingFallbackStops: Boolean = false,
    val isUsingFallbackRoutes: Boolean = false,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val shuttleErrorMessage: String? = null,
    val isRetryingShuttles: Boolean = false,
) {
    val selectedRoute: CampusRoute? = routes.firstOrNull { it.id == selectedRouteId }

    /**
     * Authoritative stop ordering:
     * - When a route is selected: ordered strictly according to selectedRoute.stopIds.
     * - When "All routes" is selected: includes all campus stops (including unassigned legacy stops).
     */
    val filteredStops: List<ShuttleStop> = if (selectedRoute != null) {
        val stopMap = stops.associateBy { it.id }
        selectedRoute.stopIds.mapNotNull { stopMap[it] }
    } else {
        stops
    }

    /** Live shuttles are independent of route registry and route selection. */
    val filteredShuttles: List<ShuttleLocation> = shuttles.filter { shuttle ->
        shuttle.latitude.isFinite() && shuttle.latitude in -90.0..90.0 &&
            shuttle.longitude.isFinite() && shuttle.longitude in -180.0..180.0
    }

    /**
     * Geometries filtered by selected route:
     * - When a route is selected: only geometry for that route.
     * - When "All routes" is selected: all active route geometries.
     */
    val filteredGeometries: List<RouteGeometry> = if (selectedRouteId != null) {
        routeGeometries.filter { geometry ->
            geometry.routeId == selectedRouteId && routes.any { it.id == geometry.routeId }
        }
    } else {
        val activeRouteIds = routes.mapTo(HashSet()) { it.id }
        routeGeometries.filter { it.routeId in activeRouteIds }
    }

    val filteredStopEtas: List<StopEta> = if (selectedRouteId != null) {
        // Preserve legacy route-scoped ETA behavior independently of the live map,
        // which deliberately displays every valid shuttle regardless of route.
        val visibleShuttleIds = shuttles
            .filter { it.routeId == selectedRouteId }
            .mapTo(HashSet()) { it.id }
        stopEtas.filter { it.shuttleId in visibleShuttleIds }
    } else {
        stopEtas
    }

    val selectedStop: ShuttleStop?
        get() = filteredStops.firstOrNull { it.id == selectedStopId }
            ?: stops.firstOrNull { it.id == selectedStopId }

    /**
     * Backward-compatible route points accessor for legacy consumers.
     */
    val routePoints: List<CampusLatLng>
        get() = filteredGeometries.firstOrNull()?.points ?: emptyList()
}
