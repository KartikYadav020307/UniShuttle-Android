package com.unishuttle.app

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.google.firebase.database.DatabaseException
import com.unishuttle.app.domain.model.CampusLatLng
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.NotificationItem
import com.unishuttle.app.domain.model.NotificationPreference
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
import com.unishuttle.app.presentation.ui.screen.map.CampusMapDefaults
import com.unishuttle.app.presentation.viewmodel.CampusMapViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class CampusMapViewModelShuttleErrorTest {

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var stopsFlow: MutableStateFlow<List<ShuttleStop>>
    private lateinit var routesFlow: MutableStateFlow<List<CampusRoute>>
    private lateinit var shuttleRepo: ScriptedShuttleLocationRepository
    private lateinit var viewModel: CampusMapViewModel

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        stopsFlow = MutableStateFlow(CampusMapDefaults.DefaultStops)
        routesFlow = MutableStateFlow(CampusMapDefaults.DefaultRoutes)
        shuttleRepo = ScriptedShuttleLocationRepository()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    private fun createViewModel(): CampusMapViewModel {
        val vm = CampusMapViewModel(
            shuttleLocationRepository = shuttleRepo,
            shuttleStopRepository = object : ShuttleStopRepository {
                override fun observeStops(): Flow<List<ShuttleStop>> = stopsFlow
            },
            campusRouteRepository = object : CampusRouteRepository {
                override fun observeRoutes(): Flow<List<CampusRoute>> = routesFlow
            },
            routeRepository = object : RouteRepository {
                override suspend fun getRouteBetweenStops(
                    stops: List<CampusLatLng>,
                ): Result<List<CampusLatLng>> = Result.success(emptyList())
                override fun observeRouteGeometries(): Flow<List<RouteGeometry>> = emptyFlow()
                override suspend fun getRouteGeometry(
                    route: CampusRoute,
                    stops: List<ShuttleStop>,
                ): Result<RouteGeometry> = Result.failure(IllegalStateException("unused"))
                override suspend fun getEtasForRoute(
                    route: CampusRoute,
                    shuttles: List<ShuttleLocation>,
                    stops: List<ShuttleStop>,
                ): Result<List<StopEta>> = Result.success(emptyList())
                override suspend fun getEtasFromShuttleToStops(
                    shuttle: ShuttleLocation,
                    stops: List<ShuttleStop>,
                ): Result<List<StopEta>> = Result.success(emptyList())
            },
            notificationRepository = object : NotificationRepository {
                override fun observeAlerts(): Flow<List<StopAlert>> = emptyFlow()
                override suspend fun subscribeToStopAlert(
                    stopId: String,
                    stopName: String,
                    thresholdMinutes: Int,
                ) = Unit
                override suspend fun unsubscribeFromStopAlert(stopId: String) = Unit
                override fun observeNotificationHistory(): Flow<List<NotificationItem>> = emptyFlow()
                override suspend fun addNotification(item: NotificationItem) = Unit
                override fun observePreferences(): Flow<List<NotificationPreference>> = emptyFlow()
                override suspend fun setPreferenceEnabled(topicId: String, enabled: Boolean) = Unit
            },
        )
        viewModelStore.put("vm", vm)
        return vm
    }

    private fun idleUntil(condition: () -> Boolean) {
        val mainLooper = shadowOf(Looper.getMainLooper())
        repeat(20) {
            mainLooper.idle()
            if (condition()) return
        }
        assertTrue("Condition was not satisfied", condition())
    }

    @Test
    fun `permission denied shuttle error persists across stop emissions and clears on retry`() {
        val liveShuttle = ShuttleLocation(
            id = "shuttle_1",
            latitude = 28.6139,
            longitude = 77.2090,
            heading = 0f,
            updatedAtMillis = System.currentTimeMillis(),
            routeId = null,
        )
        shuttleRepo.nextBehaviour = {
            flow { throw DatabaseException("Firebase Database error: Permission denied") }
        }

        viewModel = createViewModel()
        idleUntil { viewModel.uiState.value.shuttleErrorMessage != null }

        assertEquals(
            "Live shuttle access denied by server rules",
            viewModel.uiState.value.shuttleErrorMessage,
        )
        assertTrue(viewModel.uiState.value.shuttles.isEmpty())

        // Subsequent stop emissions (e.g. fallback or Firestore) must not clear shuttleErrorMessage.
        stopsFlow.value = CampusMapDefaults.DefaultStops.take(2)
        idleUntil { viewModel.uiState.value.stops.size == 2 }
        assertEquals(
            "Live shuttle access denied by server rules",
            viewModel.uiState.value.shuttleErrorMessage,
        )

        // Retry succeeds and restores live shuttles.
        stopsFlow.value = CampusMapDefaults.DefaultStops
        shuttleRepo.nextBehaviour = { MutableStateFlow(listOf(liveShuttle)) }
        viewModel.retryShuttles()
        idleUntil {
            viewModel.uiState.value.shuttles == listOf(liveShuttle) &&
                viewModel.uiState.value.shuttleErrorMessage == null
        }
        assertEquals(2, shuttleRepo.subscribeCount)
        assertNull(viewModel.uiState.value.shuttleErrorMessage)

        // Selecting Loop B keeps unassigned live shuttle visible and keeps fallback stop flag true.
        viewModel.selectRoute(CampusMapDefaults.ROUTE_LOOP_B_ID)
        idleUntil { viewModel.uiState.value.selectedRouteId == CampusMapDefaults.ROUTE_LOOP_B_ID }
        assertTrue(viewModel.uiState.value.isUsingFallbackStops)
        assertEquals(listOf(liveShuttle), viewModel.uiState.value.filteredShuttles)
    }

    @Test
    fun `retryShuttles sets retrying state, deduplicates taps, and clears on completion or failure`() {
        val gate = kotlinx.coroutines.CompletableDeferred<List<ShuttleLocation>>()
        shuttleRepo.nextBehaviour = {
            flow { throw DatabaseException("Firebase Database error: Permission denied") }
        }

        viewModel = createViewModel()
        idleUntil { viewModel.uiState.value.shuttleErrorMessage != null }
        assertFalse(viewModel.uiState.value.isRetryingShuttles)

        // Start a retry that suspends before emitting or failing.
        shuttleRepo.nextBehaviour = {
            flow { emit(gate.await()) }
        }
        viewModel.retryShuttles()
        assertTrue(viewModel.uiState.value.isRetryingShuttles)

        // A second tap while retrying must not cancel and re-subscribe.
        viewModel.retryShuttles()
        idleUntil { shuttleRepo.subscribeCount == 2 }
        assertEquals(2, shuttleRepo.subscribeCount)
        assertTrue(viewModel.uiState.value.isRetryingShuttles)

        // When the retry resolves with empty list and finishes cleanly, retrying clears.
        gate.complete(emptyList())
        idleUntil { !viewModel.uiState.value.isRetryingShuttles }
        assertNull(viewModel.uiState.value.shuttleErrorMessage)
    }

    @Test
    fun `retryShuttles clears retrying state when upstream completes without emitting`() {
        shuttleRepo.nextBehaviour = {
            flow { throw DatabaseException("Firebase Database error: Permission denied") }
        }

        viewModel = createViewModel()
        idleUntil { viewModel.uiState.value.shuttleErrorMessage != null }

        shuttleRepo.nextBehaviour = { emptyFlow() }
        viewModel.retryShuttles()
        idleUntil { shuttleRepo.subscribeCount == 2 && !viewModel.uiState.value.isRetryingShuttles }
        assertFalse(viewModel.uiState.value.isRetryingShuttles)
        assertEquals(
            "Live shuttle access denied by server rules",
            viewModel.uiState.value.shuttleErrorMessage,
        )
    }

    @Test
    fun `blank generic shuttle error uses fallback message`() {
        shuttleRepo.nextBehaviour = {
            flow { throw RuntimeException("   ") }
        }

        viewModel = createViewModel()
        idleUntil { viewModel.uiState.value.shuttleErrorMessage != null }

        assertEquals(
            "Unable to load shuttle locations",
            viewModel.uiState.value.shuttleErrorMessage,
        )
    }

    private class ScriptedShuttleLocationRepository : ShuttleLocationRepository {
        var subscribeCount = 0
        var nextBehaviour: () -> Flow<List<ShuttleLocation>> = { emptyFlow() }

        override fun observeShuttleLocations(): Flow<List<ShuttleLocation>> {
            subscribeCount += 1
            return nextBehaviour()
        }

        override suspend fun updateDriverLocation(
            shuttleId: String,
            latitude: Double,
            longitude: Double,
            heading: Float?,
            updatedAtMillis: Long,
        ) = Unit

        override suspend fun removeDriverLocation(shuttleId: String) = Unit
    }
}
