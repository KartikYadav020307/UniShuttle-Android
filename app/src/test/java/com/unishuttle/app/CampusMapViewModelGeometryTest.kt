package com.unishuttle.app

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.unishuttle.app.domain.model.CampusLatLng
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.RouteGeometry
import com.unishuttle.app.domain.model.ShuttleLocation
import com.unishuttle.app.domain.model.ShuttleStop
import com.unishuttle.app.domain.model.StopAlert
import com.unishuttle.app.domain.model.StopEta
import com.unishuttle.app.domain.repository.CampusRouteRepository
import com.unishuttle.app.domain.repository.NotificationRepository
import com.unishuttle.app.domain.repository.RouteRepository
import com.unishuttle.app.domain.repository.ShuttleLocationRepository
import com.unishuttle.app.domain.repository.ShuttleStopRepository
import com.unishuttle.app.presentation.viewmodel.CampusMapViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class CampusMapViewModelGeometryTest {

    private lateinit var fixture: Fixture

    @Before
    fun setUp() {
        fixture = Fixture()
    }

    @After
    fun tearDown() {
        fixture.viewModelStore.clear()
    }

    @Test
    fun `fewer than two stops immediately removes displayed route geometry`() {
        val initialGeometry = fixture.loadInitialGeometry()
        assertEquals(listOf(initialGeometry), fixture.viewModel.uiState.value.routeGeometries)

        fixture.stops.value = listOf(fixture.mainGate)
        fixture.runUntil { fixture.viewModel.uiState.value.stops.size == 1 }

        assertTrue(fixture.viewModel.uiState.value.routeGeometries.isEmpty())
        assertTrue(fixture.viewModel.uiState.value.filteredGeometries.isEmpty())
    }

    @Test
    fun `changed coordinates reject an older pending response after latest response succeeds`() {
        val oldResponse = CompletableDeferred<Result<RouteGeometry>>()
        val newResponse = CompletableDeferred<Result<RouteGeometry>>()
        fixture.routeRepository.geometryHandler = { _, orderedStops ->
            val response = if (orderedStops.first().latitude == fixture.mainGate.latitude) {
                oldResponse
            } else {
                newResponse
            }
            withContext(NonCancellable) { response.await() }
        }

        fixture.publishInputs()
        fixture.runUntil { fixture.routeRepository.requestCount == 1 }
        fixture.stops.value = fixture.stops.value.map { stop ->
            if (stop.id == fixture.mainGate.id) stop.copy(latitude = stop.latitude + 0.0001) else stop
        }
        fixture.runUntil { fixture.routeRepository.requestCount == 2 }

        val newGeometry = fixture.geometry("new-coordinate-hash", updatedAtMillis = 2L)
        newResponse.complete(Result.success(newGeometry))
        fixture.runUntil { fixture.viewModel.uiState.value.routeGeometries == listOf(newGeometry) }

        oldResponse.complete(Result.success(fixture.geometry("old-coordinate-hash", updatedAtMillis = 1L)))
        fixture.mainLooper.idle()

        assertEquals(listOf(newGeometry), fixture.viewModel.uiState.value.routeGeometries)
    }

    @Test
    fun `failed geometry load clears previous geometry after route coordinates change`() {
        val oldGeometry = fixture.loadInitialGeometry()
        fixture.routeRepository.geometryHandler = { _, _ -> Result.failure(IllegalStateException("offline")) }
        fixture.stops.value = fixture.stops.value.map { stop ->
            if (stop.id == fixture.mainGate.id) stop.copy(longitude = stop.longitude + 0.0001) else stop
        }
        fixture.runUntil {
            fixture.routeRepository.requestCount >= 2 &&
                fixture.viewModel.uiState.value.routeGeometries.isEmpty()
        }

        assertTrue(oldGeometry !in fixture.viewModel.uiState.value.routeGeometries)
    }

    @Test
    fun `stale Room emission cannot replace currently accepted geometry`() {
        val currentGeometry = fixture.loadInitialGeometry()
        val staleGeometry = fixture.geometry("stale-hash", updatedAtMillis = 0L)
        fixture.roomGeometry.value = listOf(staleGeometry)
        fixture.mainLooper.idle()
        assertEquals(listOf(staleGeometry), fixture.roomGeometry.value)
        assertEquals("Stale stop hashes cannot replace accepted road geometry", listOf(currentGeometry), fixture.viewModel.uiState.value.routeGeometries)

        val staleFallback = currentGeometry.copy(isFallback = true, updatedAtMillis = 0L)
        fixture.roomGeometry.value = listOf(staleFallback)
        fixture.mainLooper.idle()

        assertEquals("Fallback Room rows cannot downgrade accepted road geometry", listOf(currentGeometry), fixture.viewModel.uiState.value.routeGeometries)
        assertEquals(listOf(currentGeometry), fixture.viewModel.uiState.value.routeGeometries)
    }

    @Test
    fun `same fingerprint retries after failure and active identical emissions do not duplicate requests`() {
        val secondResponse = CompletableDeferred<Result<RouteGeometry>>()
        fixture.routeRepository.geometryHandler = { _, _ ->
            if (fixture.routeRepository.requestCountFor(fixture.routeA.id) == 1) {
                Result.failure(IllegalStateException("temporary failure"))
            } else {
                withContext(NonCancellable) { secondResponse.await() }
            }
        }

        fixture.publishInputs()
        fixture.runUntil { fixture.routeRepository.completedRequestCount == 1 }
        assertTrue(fixture.viewModel.uiState.value.routeGeometries.isEmpty())

        fixture.routes.value = listOf(fixture.routeA.copy(name = "Route A retry"))
        fixture.runUntil { fixture.routeRepository.requestCountFor(fixture.routeA.id) == 2 }
        fixture.routes.value = listOf(fixture.routeA.copy(name = "Route A active duplicate"))
        fixture.runUntil { fixture.viewModel.uiState.value.routes.single().name == "Route A active duplicate" }
        assertEquals("Identical active inputs must share the pending load", 2, fixture.routeRepository.requestCountFor(fixture.routeA.id))

        val expected = fixture.geometry("retried-hash")
        secondResponse.complete(Result.success(expected))
        fixture.runUntil { fixture.viewModel.uiState.value.routeGeometries == listOf(expected) }
    }

    @Test
    fun `empty stop and route inputs clear previously displayed geometry`() {
        fixture.loadInitialGeometry()
        fixture.stops.value = emptyList()
        fixture.runUntil { fixture.viewModel.uiState.value.stops.isEmpty() }
        assertTrue(fixture.viewModel.uiState.value.routeGeometries.isEmpty())

        fixture.routes.value = emptyList()
        fixture.runUntil { fixture.viewModel.uiState.value.routes.isEmpty() }

        assertTrue(fixture.viewModel.uiState.value.routeGeometries.isEmpty())
        assertTrue(fixture.viewModel.uiState.value.filteredGeometries.isEmpty())
    }

    @Test
    fun `changing route A does not reload route B or lose its accepted geometry`() {
        val routeAGeometry = fixture.geometry("a-v1", route = fixture.routeA)
        val routeBGeometry = fixture.geometry("b-v1", route = fixture.routeB)
        fixture.routeRepository.geometryHandler = { route, _ ->
            if (route.id == fixture.routeA.id) Result.success(routeAGeometry)
            else Result.success(routeBGeometry)
        }
        fixture.publishInputs(fixture.routesAB, fixture.stopsAB)
        fixture.runUntil {
            fixture.viewModel.uiState.value.routeGeometries.size == 2
        }
        val routeBRequestsBeforeChange = fixture.routeRepository.requestCountFor(fixture.routeB.id)

        fixture.routeRepository.geometryHandler = { route, _ ->
            if (route.id == fixture.routeA.id) {
                Result.success(fixture.geometry("a-v2", route = fixture.routeA))
            } else {
                Result.failure(IllegalStateException("Unchanged route must not be reloaded"))
            }
        }
        fixture.stops.value = fixture.stopsAB.map { stop ->
            if (stop.id == fixture.mainGate.id) stop.copy(latitude = stop.latitude + 0.0001) else stop
        }
        fixture.runUntil {
            fixture.viewModel.uiState.value.routeGeometries.any { it.stopHash == "a-v2" }
        }

        assertEquals(routeBRequestsBeforeChange, fixture.routeRepository.requestCountFor(fixture.routeB.id))
        assertTrue(fixture.routeBGeometryStillVisible(routeBGeometry))
    }

    @Test
    fun `changed route A failure clears only A while route B remains visible`() {
        val routeAGeometry = fixture.geometry("a-v1", route = fixture.routeA)
        val routeBGeometry = fixture.geometry("b-v1", route = fixture.routeB)
        fixture.routeRepository.geometryHandler = { route, _ ->
            if (route.id == fixture.routeA.id) Result.success(routeAGeometry)
            else Result.success(routeBGeometry)
        }
        fixture.publishInputs(fixture.routesAB, fixture.stopsAB)
        fixture.runUntil { fixture.viewModel.uiState.value.routeGeometries.size == 2 }
        fixture.routeRepository.geometryHandler = { _, _ ->
            Result.failure(IllegalStateException("Changed route A is unavailable"))
        }
        fixture.stops.value = fixture.stopsAB.map { stop ->
            if (stop.id == fixture.mainGate.id) stop.copy(longitude = stop.longitude + 0.0001) else stop
        }
        fixture.runUntil {
            fixture.routeRepository.requestCountFor(fixture.routeA.id) == 2 &&
                fixture.viewModel.uiState.value.routeGeometries.none { it.routeId == fixture.routeA.id }
        }

        assertEquals(listOf(routeBGeometry), fixture.viewModel.uiState.value.routeGeometries)
        assertEquals(1, fixture.routeRepository.requestCountFor(fixture.routeB.id))
    }

    private class Fixture {
        val mainLooper = shadowOf(Looper.getMainLooper())
        val mainGate = ShuttleStop("main", "Main Gate", 12.9692, 79.1559)
        val secondStop = ShuttleStop("second", "Second", 12.9712, 79.1594)
        private val routeBStart = ShuttleStop("b-start", "B Start", 12.9750, 79.1650)
        private val routeBEnd = ShuttleStop("b-end", "B End", 12.9770, 79.1680)
        val routeA = CampusRoute(
            id = "route_a",
            name = "Route A",
            colorHex = "#D32F2F",
            stopIds = listOf(mainGate.id, secondStop.id),
        )
        val routeB = CampusRoute(
            id = "route_b",
            name = "Route B",
            colorHex = "#1976D2",
            stopIds = listOf(routeBStart.id, routeBEnd.id),
        )
        val routesAB = listOf(routeA, routeB)
        val stopsAB = listOf(mainGate, secondStop, routeBStart, routeBEnd)

        val stops = MutableStateFlow<List<ShuttleStop>>(emptyList())
        val routes = MutableStateFlow<List<CampusRoute>>(emptyList())
        val roomGeometry = MutableStateFlow<List<RouteGeometry>>(emptyList())
        val routeRepository = FakeRouteRepository(roomGeometry)
        val viewModelStore = ViewModelStore()
        val viewModel: CampusMapViewModel

        init {
            viewModel = CampusMapViewModel(
                shuttleLocationRepository = EmptyShuttleLocationRepository,
                shuttleStopRepository = object : ShuttleStopRepository {
                    override fun observeStops(): Flow<List<ShuttleStop>> = stops
                },
                campusRouteRepository = object : CampusRouteRepository {
                    override fun observeRoutes(): Flow<List<CampusRoute>> = routes
                },
                routeRepository = routeRepository,
                notificationRepository = EmptyNotificationRepository,
            )
            viewModelStore.put("campus-map", viewModel)
            mainLooper.idle()
        }

        fun publishInputs(
            routesToPublish: List<CampusRoute> = listOf(routeA),
            stopsToPublish: List<ShuttleStop> = listOf(mainGate, secondStop),
        ) {
            stops.value = stopsToPublish
            routes.value = routesToPublish
            mainLooper.idle()
        }

        fun geometry(
            hash: String,
            updatedAtMillis: Long = 1L,
            isFallback: Boolean = false,
            route: CampusRoute = routeA,
        ): RouteGeometry {
            val stopMap = stopsAB.associateBy { it.id }
            val orderedStops = route.stopIds.mapNotNull(stopMap::get)
            return RouteGeometry(
                routeId = route.id,
                points = orderedStops.map { CampusLatLng(it.latitude, it.longitude) },
            version = route.version,
            stopHash = hash,
            isFallback = isFallback,
            updatedAtMillis = updatedAtMillis,
            )
        }

        fun routeBGeometryStillVisible(geometry: RouteGeometry): Boolean =
            viewModel.uiState.value.routeGeometries.any { it == geometry }

        fun loadInitialGeometry(): RouteGeometry {
            val expected = geometry("initial-hash", route = routeA)
            routeRepository.geometryHandler = { _, _ -> Result.success(expected) }
            publishInputs()
            runUntil { routeRepository.requestCount >= 1 && viewModel.uiState.value.routeGeometries == listOf(expected) }
            return expected
        }

        fun runUntil(condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline) {
                mainLooper.idle()
                if (condition()) return
                Thread.yield()
            }
            mainLooper.idle()
            assertTrue("Condition did not become true before timeout", condition())
        }
    }

    private class FakeRouteRepository(
        private val roomGeometry: MutableStateFlow<List<RouteGeometry>>,
    ) : RouteRepository {
        var requestCount = 0
            private set
        var completedRequestCount = 0
            private set
        private val requestsByRoute = mutableMapOf<String, Int>()
        var geometryHandler: suspend (CampusRoute, List<ShuttleStop>) -> Result<RouteGeometry> =
            { _, _ -> Result.failure(IllegalStateException("No route geometry configured")) }

        override suspend fun getRouteGeometry(route: CampusRoute, stops: List<ShuttleStop>): Result<RouteGeometry> {
            requestCount += 1
            requestsByRoute[route.id] = (requestsByRoute[route.id] ?: 0) + 1
            return try {
                geometryHandler(route, stops)
            } finally {
                completedRequestCount += 1
            }
        }

        fun requestCountFor(routeId: String): Int = requestsByRoute[routeId] ?: 0

        override fun observeRouteGeometries(): Flow<List<RouteGeometry>> = roomGeometry
        override suspend fun getRouteBetweenStops(stops: List<CampusLatLng>): Result<List<CampusLatLng>> =
            Result.failure(UnsupportedOperationException())
        override suspend fun getEtasFromShuttleToStops(
            shuttle: ShuttleLocation,
            stops: List<ShuttleStop>,
        ): Result<List<StopEta>> = Result.success(emptyList())
        override suspend fun getEtasForRoute(
            route: CampusRoute,
            shuttles: List<ShuttleLocation>,
            stops: List<ShuttleStop>,
        ): Result<List<StopEta>> = Result.success(emptyList())
    }

    private object EmptyShuttleLocationRepository : ShuttleLocationRepository {
        override fun observeShuttleLocations(): Flow<List<ShuttleLocation>> = emptyFlow()
        override suspend fun updateDriverLocation(shuttleId: String, latitude: Double, longitude: Double, heading: Float?, updatedAtMillis: Long) = Unit
        override suspend fun removeDriverLocation(shuttleId: String) = Unit
    }

    private object EmptyNotificationRepository : NotificationRepository {
        override fun observeAlerts(): Flow<List<StopAlert>> = emptyFlow()
        override suspend fun subscribeToStopAlert(stopId: String, stopName: String, thresholdMinutes: Int) = Unit
        override suspend fun unsubscribeFromStopAlert(stopId: String) = Unit
        override fun observeNotificationHistory(): Flow<List<com.unishuttle.app.domain.model.NotificationItem>> = emptyFlow()
        override suspend fun addNotification(item: com.unishuttle.app.domain.model.NotificationItem) = Unit
        override fun observePreferences(): Flow<List<com.unishuttle.app.domain.model.NotificationPreference>> = emptyFlow()
        override suspend fun setPreferenceEnabled(topicId: String, enabled: Boolean) = Unit
    }
}
