package com.unishuttle.app.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.database.DatabaseException
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.RouteGeometry
import com.unishuttle.app.domain.model.ShuttleStop
import com.unishuttle.app.domain.repository.CampusRouteRepository
import com.unishuttle.app.domain.repository.NotificationRepository
import com.unishuttle.app.domain.repository.RouteRepository
import com.unishuttle.app.domain.repository.ShuttleLocationRepository
import com.unishuttle.app.domain.repository.ShuttleStopRepository
import com.unishuttle.app.presentation.ui.screen.map.CampusMapDefaults
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class CampusMapViewModel @Inject constructor(
    private val shuttleLocationRepository: ShuttleLocationRepository,
    private val shuttleStopRepository: ShuttleStopRepository,
    private val campusRouteRepository: CampusRouteRepository,
    private val routeRepository: RouteRepository,
    private val notificationRepository: NotificationRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CampusMapUiState())
    val uiState: StateFlow<CampusMapUiState> = _uiState.asStateFlow()

    private var etaRefreshJob: Job? = null
    private var shuttleObserveJob: Job? = null
    private var lastEtaRefreshMillis = 0L
    private var routeGeometryGeneration = 0L
    private var routeGeometryLoadJob: Job? = null
    private var currentRouteGeometryInputs: Map<String, RouteGeometryInput> = emptyMap()
    private val activeRouteGeometryRequests = mutableMapOf<String, RouteGeometryInputFingerprint>()
    private val acceptedRouteGeometries = mutableMapOf<String, AcceptedRouteGeometry>()

    init {
        observeRoutes()
        observeRouteGeometries()
        observeShuttles()
        observeStops()
        observeAlerts()
    }

    fun selectRoute(routeId: String?) {
        val currentStopId = _uiState.value.selectedStopId
        val routes = _uiState.value.routes

        // Stop sheet retention/dismissal rule:
        // If the selected stop does not belong to the newly chosen route, dismiss it.
        val shouldKeepStop = if (currentStopId != null && routeId != null) {
            val targetRoute = routes.firstOrNull { it.id == routeId }
            targetRoute?.stopIds?.contains(currentStopId) == true
        } else {
            true // "All routes" preserves selection
        }

        _uiState.update { state ->
            state.copy(
                selectedRouteId = routeId,
                selectedStopId = if (shouldKeepStop) state.selectedStopId else null,
            )
        }

        refreshEtas(force = true)
    }

    fun selectStop(stopId: String) {
        _uiState.update { it.copy(selectedStopId = stopId) }
    }

    fun dismissStopDetails() {
        _uiState.update { it.copy(selectedStopId = null) }
    }

    fun subscribeToStopAlert(stopId: String, stopName: String, thresholdMinutes: Int) {
        viewModelScope.launch {
            notificationRepository.subscribeToStopAlert(stopId, stopName, thresholdMinutes)
        }
    }

    fun unsubscribeFromStopAlert(stopId: String) {
        viewModelScope.launch {
            notificationRepository.unsubscribeFromStopAlert(stopId)
        }
    }

    private fun observeRouteGeometries() {
        viewModelScope.launch {
            routeRepository.observeRouteGeometries()
                .catch { /* Room geometry observation fallback */ }
                .collect { geometries ->
                    _uiState.update { state ->
                        val emittedByRoute = geometries.associateBy { it.routeId }
                        val displayedByRoute = state.routeGeometries.associateBy { it.routeId }
                        val currentGeometries = currentRouteGeometryInputs.mapNotNull { (routeId, input) ->
                            if (!input.hasUsableStops) return@mapNotNull null
                            val accepted = acceptedRouteGeometries[routeId] ?: return@mapNotNull null
                            val roomGeometry = emittedByRoute[routeId]
                                ?.takeIf { it.matches(input, accepted) }
                            val displayedGeometry = displayedByRoute[routeId]
                                ?.takeIf { it.matches(input, accepted) }
                            preferRouteGeometry(displayedGeometry, roomGeometry)
                        }
                        state.copy(routeGeometries = currentGeometries)
                    }
                }
        }
    }

    private fun observeRoutes() {
        viewModelScope.launch {
            campusRouteRepository.observeRoutes()
                .catch { error ->
                    _uiState.update { state ->
                        val selectedRouteId = state.selectedRouteId
                            ?.takeIf { id -> CampusMapDefaults.DefaultRoutes.any { it.id == id } }
                        state.copy(
                            routes = CampusMapDefaults.DefaultRoutes,
                            selectedRouteId = selectedRouteId,
                            isUsingFallbackRoutes = true,
                        )
                    }
                    loadRouteGeometries(CampusMapDefaults.DefaultRoutes, _uiState.value.stops)
                }
                .collect { routes ->
                    val isFallback = routes == CampusMapDefaults.DefaultRoutes
                    _uiState.update { state ->
                        val selectedRouteId = state.selectedRouteId
                            ?.takeIf { id -> routes.any { it.id == id } }
                        state.copy(
                            routes = routes,
                            selectedRouteId = selectedRouteId,
                            isUsingFallbackRoutes = isFallback,
                        )
                    }
                    loadRouteGeometries(routes, _uiState.value.stops)
                    refreshEtas(force = true)
                }
        }
    }

    fun retryShuttles() {
        if (_uiState.value.isRetryingShuttles) return
        _uiState.update { it.copy(isRetryingShuttles = true) }
        observeShuttles()
    }

    private fun observeShuttles() {
        shuttleObserveJob?.cancel()
        shuttleObserveJob = viewModelScope.launch {
            shuttleLocationRepository.observeShuttleLocations()
                .onCompletion { cause ->
                    if (cause == null) {
                        _uiState.update { it.copy(isRetryingShuttles = false) }
                    }
                }
                .catch { error ->
                    Timber.tag(TAG).w(error, "Live shuttle telemetry observation failed")
                    _uiState.update {
                        it.copy(
                            shuttles = emptyList(),
                            isLoading = false,
                            isRetryingShuttles = false,
                            shuttleErrorMessage = error.toShuttleErrorMessage(),
                        )
                    }
                    refreshEtas()
                }
                .collect { shuttles ->
                    _uiState.update {
                        it.copy(
                            shuttles = shuttles,
                            isLoading = false,
                            isRetryingShuttles = false,
                            shuttleErrorMessage = null,
                        )
                    }
                    refreshEtas()
                }
        }
    }

    private fun Throwable.toShuttleErrorMessage(): String {
        var cause: Throwable? = this
        while (cause != null) {
            if (
                cause is DatabaseException &&
                cause.message?.contains("permission denied", ignoreCase = true) == true
            ) {
                return "Live shuttle access denied by server rules"
            }
            cause = cause.cause
        }
        return message?.takeIf { it.isNotBlank() } ?: "Unable to load shuttle locations"
    }

    private fun observeStops() {
        viewModelScope.launch {
            shuttleStopRepository.observeStops()
                .catch { error ->
                    val fallback = CampusMapDefaults.DefaultStops
                    _uiState.update {
                        it.copy(
                            stops = fallback,
                            isUsingFallbackStops = true,
                            isLoading = false,
                            errorMessage = null,
                        )
                    }
                    loadRouteGeometries(_uiState.value.routes, fallback)
                    refreshEtas(force = true)
                }
                .collect { stops ->
                    val isFallback = stops.isNotEmpty() && stops == CampusMapDefaults.DefaultStops
                    _uiState.update {
                        it.copy(
                            stops = stops,
                            isUsingFallbackStops = isFallback,
                            isLoading = false,
                            errorMessage = null,
                        )
                    }
                    loadRouteGeometries(_uiState.value.routes, stops)
                    refreshEtas(force = true)
                }
        }
    }

    private fun observeAlerts() {
        viewModelScope.launch {
            notificationRepository.observeAlerts()
                .catch { /* silently ignore — alerts are non-critical */ }
                .collect { alerts ->
                    _uiState.update { it.copy(activeAlerts = alerts) }
                }
        }
    }

    private fun loadRouteGeometries(routes: List<CampusRoute>, stops: List<ShuttleStop>) {
        val stopsById = stops.associateBy { it.id }
        val nextInputs = routes.associate { route ->
            val orderedStops = route.stopIds.mapNotNull(stopsById::get)
            route.id to RouteGeometryInput(
                route = route,
                orderedStops = orderedStops,
                fingerprint = RouteGeometryInputFingerprint(
                    routeVersion = route.version,
                    routeStopIds = route.stopIds.toList(),
                    stops = orderedStops.map { stop ->
                        RouteStopInput(stop.id, stop.latitude, stop.longitude)
                    },
                ),
            )
        }

        val inputsChanged = nextInputs.keys != currentRouteGeometryInputs.keys ||
            !nextInputs.all { (routeId, input) ->
                currentRouteGeometryInputs[routeId]?.fingerprint == input.fingerprint
            }

        if (inputsChanged) {
            routeGeometryGeneration += 1
            routeGeometryLoadJob?.cancel()
            activeRouteGeometryRequests.clear()
            currentRouteGeometryInputs = nextInputs

            acceptedRouteGeometries.entries.removeAll { (routeId, accepted) ->
                val input = nextInputs[routeId]
                input == null || !input.hasUsableStops || accepted.fingerprint != input.fingerprint
            }

            _uiState.update { state ->
                val displayedByRoute = state.routeGeometries.associateBy { it.routeId }
                val retained = nextInputs.mapNotNull { (routeId, input) ->
                    val accepted = acceptedRouteGeometries[routeId] ?: return@mapNotNull null
                    displayedByRoute[routeId]?.takeIf { it.matches(input, accepted) }
                }
                state.copy(routeGeometries = retained)
            }
        }

        val displayedByRoute = _uiState.value.routeGeometries.associateBy { it.routeId }
        val routesToLoad = nextInputs.values.filter { input ->
            val accepted = acceptedRouteGeometries[input.route.id]
            val hasAcceptedGeometry = accepted != null &&
                displayedByRoute[input.route.id]?.matches(input, accepted) == true
            input.hasUsableStops &&
                !hasAcceptedGeometry &&
                activeRouteGeometryRequests[input.route.id] != input.fingerprint
        }
        if (routesToLoad.isEmpty()) return

        routesToLoad.forEach { input -> activeRouteGeometryRequests[input.route.id] = input.fingerprint }
        val generation = routeGeometryGeneration
        routeGeometryLoadJob = viewModelScope.launch {
            for (input in routesToLoad) {
                try {
                    val result = try {
                        routeRepository.getRouteGeometry(input.route, input.orderedStops)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure(error)
                    }

                    if (generation != routeGeometryGeneration ||
                        currentRouteGeometryInputs[input.route.id]?.fingerprint != input.fingerprint
                    ) {
                        return@launch
                    }

                    result.onSuccess { geometry ->
                        if (geometry.routeId != input.route.id ||
                            geometry.version != input.route.version ||
                            geometry.points.size < 2
                        ) {
                            acceptedRouteGeometries.remove(input.route.id)
                            _uiState.update { state ->
                                state.copy(routeGeometries = state.routeGeometries.filterNot {
                                    it.routeId == input.route.id
                                })
                            }
                        } else {
                            val accepted = AcceptedRouteGeometry(
                                fingerprint = input.fingerprint,
                                version = geometry.version,
                                stopHash = geometry.stopHash,
                            )
                            acceptedRouteGeometries[input.route.id] = accepted
                            _uiState.update { state ->
                                state.copy(
                                    routeGeometries = state.routeGeometries
                                        .filterNot { it.routeId == input.route.id } + geometry,
                                )
                            }
                        }
                    }.onFailure {
                        acceptedRouteGeometries.remove(input.route.id)
                        _uiState.update { state ->
                            state.copy(routeGeometries = state.routeGeometries.filterNot {
                                it.routeId == input.route.id
                            })
                        }
                    }
                } finally {
                    if (generation == routeGeometryGeneration &&
                        activeRouteGeometryRequests[input.route.id] == input.fingerprint
                    ) {
                        activeRouteGeometryRequests.remove(input.route.id)
                    }
                }
            }
        }
    }

    private data class RouteGeometryInput(
        val route: CampusRoute,
        val orderedStops: List<ShuttleStop>,
        val fingerprint: RouteGeometryInputFingerprint,
    ) {
        val hasUsableStops: Boolean get() = orderedStops.size >= 2
    }

    private data class RouteGeometryInputFingerprint(
        val routeVersion: Int,
        val routeStopIds: List<String>,
        val stops: List<RouteStopInput>,
    )

    private data class RouteStopInput(
        val id: String,
        val latitude: Double,
        val longitude: Double,
    )

    private data class AcceptedRouteGeometry(
        val fingerprint: RouteGeometryInputFingerprint,
        val version: Int,
        val stopHash: String,
    )

    private fun RouteGeometry.matches(
        input: RouteGeometryInput,
        accepted: AcceptedRouteGeometry,
    ): Boolean = input.hasUsableStops &&
        points.size >= 2 &&
        accepted.fingerprint == input.fingerprint &&
        version == input.route.version &&
        version == accepted.version &&
        stopHash == accepted.stopHash

    private fun preferRouteGeometry(
        displayed: RouteGeometry?,
        fromRoom: RouteGeometry?,
    ): RouteGeometry? = when {
        displayed == null -> fromRoom
        fromRoom == null -> displayed
        displayed.isFallback != fromRoom.isFallback -> if (displayed.isFallback) fromRoom else displayed
        displayed.updatedAtMillis > fromRoom.updatedAtMillis -> displayed
        else -> fromRoom
    }

    private fun refreshEtas(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val state = _uiState.value
        val freshShuttles = state.shuttles.filter {
            it.updatedAtMillis >= now - SHUTTLE_FRESHNESS_MILLIS
        }
        if (state.stops.isEmpty() || freshShuttles.isEmpty()) {
            etaRefreshJob?.cancel()
            _uiState.update { it.copy(stopEtas = emptyList()) }
            return
        }
        if (!force && now - lastEtaRefreshMillis < ETA_REFRESH_INTERVAL_MILLIS) return

        etaRefreshJob?.cancel()
        etaRefreshJob = viewModelScope.launch {
            lastEtaRefreshMillis = now
            val allEtas = mutableListOf<com.unishuttle.app.domain.model.StopEta>()

            // 1. Calculate directional wraparound ETAs for configured routes
            for (route in state.routes) {
                routeRepository.getEtasForRoute(route, freshShuttles, state.stops)
                    .onSuccess { etas -> allEtas.addAll(etas) }
            }

            // 2. Also calculate legacy fallback ETAs for unassigned shuttles
            val unassignedShuttles = freshShuttles.filter { it.routeId.isNullOrBlank() }
            for (shuttle in unassignedShuttles) {
                routeRepository.getEtasFromShuttleToStops(shuttle, state.stops)
                    .onSuccess { etas -> allEtas.addAll(etas) }
            }

            _uiState.update { it.copy(stopEtas = allEtas) }
        }
    }

    private companion object {
        const val TAG = "CampusMapViewModel"
        const val ETA_REFRESH_INTERVAL_MILLIS = 15_000L
        const val SHUTTLE_FRESHNESS_MILLIS = 5 * 60 * 1_000L
    }
}
