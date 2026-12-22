package com.unishuttle.app

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.unishuttle.app.domain.model.DriverAssignment
import com.unishuttle.app.domain.model.RegisteredShuttle
import com.unishuttle.app.domain.repository.DriverProvisioningRepository
import com.unishuttle.app.domain.repository.ReassignmentConfirmation
import com.unishuttle.app.domain.repository.ReassignmentConfirmationRequiredException
import com.unishuttle.app.presentation.viewmodel.AdminPanelViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class AdminPanelViewModelTest {

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var fakeRepo: FakeProvisioningRepository
    private lateinit var viewModel: AdminPanelViewModel

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        fakeRepo = FakeProvisioningRepository()
        viewModel = AdminPanelViewModel(fakeRepo)
        viewModelStore.put("admin", viewModel)
        runUntil { !viewModel.uiState.value.isLoading }
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    @Test
    fun `reassignment confirmation prompt captures displaced driver and previous vehicle`() {
        fakeRepo.nextAssignResult = Result.failure(
            ReassignmentConfirmationRequiredException(
                confirmation = ReassignmentConfirmation(
                    email = "driver-b@example.test",
                    shuttleId = "s-1",
                    targetVehicleNumber = "s-1",
                    displacedDriverUid = "uid-a",
                    displacedDriverEmail = "driver-a@example.test",
                    previousShuttleId = "s-2",
                    previousVehicleNumber = "TN 37 CA 3302",
                ),
                message = "Confirm reassignment.",
            ),
        )

        viewModel.onDriverEmailChange("driver-b@example.test")
        viewModel.selectVehicle("s-1")
        viewModel.assignDriver()
        runUntil { viewModel.uiState.value.pendingReassignment != null }

        val pending = viewModel.uiState.value.pendingReassignment
        assertNotNull(pending)
        assertEquals("TN 37 CA 3301", pending?.targetVehicleNumber)
        assertEquals("uid-a", pending?.displacedDriverUid)
        assertEquals("driver-a@example.test", pending?.displacedDriverEmail)
        assertEquals("s-2", pending?.previousShuttleId)
        assertEquals("TN 37 CA 3302", pending?.previousVehicleNumber)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `confirmPendingReassignment resubmits with confirm flag and expected preconditions`() {
        fakeRepo.nextAssignResult = Result.failure(
            ReassignmentConfirmationRequiredException(
                confirmation = ReassignmentConfirmation(
                    email = "driver-b@example.test",
                    shuttleId = "s-1",
                    targetVehicleNumber = "s-1",
                    displacedDriverUid = "uid-a",
                    displacedDriverEmail = "driver-a@example.test",
                    previousShuttleId = "s-2",
                    previousVehicleNumber = "TN 37 CA 3302",
                ),
                message = "Confirm reassignment.",
            ),
        )
        viewModel.onDriverEmailChange("driver-b@example.test")
        viewModel.selectVehicle("s-1")
        viewModel.assignDriver()
        runUntil { viewModel.uiState.value.pendingReassignment != null }

        fakeRepo.nextAssignResult = Result.success(Unit)
        viewModel.confirmPendingReassignment()
        runUntil { viewModel.uiState.value.pendingReassignment == null && !viewModel.uiState.value.isBusy }

        assertEquals(2, fakeRepo.assignCalls.size)
        val second = fakeRepo.assignCalls[1]
        assertEquals(true, second.confirmReassignment)
        assertEquals("uid-a", second.expectedDisplacedDriverUid)
        assertEquals("s-2", second.expectedPreviousShuttleId)
        assertEquals("Driver reassigned.", viewModel.uiState.value.message)
    }

    @Test
    fun `dismissPendingReassignment clears dialog without resubmitting`() {
        fakeRepo.nextAssignResult = Result.failure(
            ReassignmentConfirmationRequiredException(
                confirmation = ReassignmentConfirmation(
                    email = "driver-b@example.test",
                    shuttleId = "s-1",
                    targetVehicleNumber = "s-1",
                    displacedDriverUid = "uid-a",
                    displacedDriverEmail = "driver-a@example.test",
                    previousShuttleId = null,
                    previousVehicleNumber = null,
                ),
                message = "Confirm reassignment.",
            ),
        )
        viewModel.onDriverEmailChange("driver-b@example.test")
        viewModel.selectVehicle("s-1")
        viewModel.assignDriver()
        runUntil { viewModel.uiState.value.pendingReassignment != null }

        viewModel.dismissPendingReassignment()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(viewModel.uiState.value.pendingReassignment)
        assertEquals(1, fakeRepo.assignCalls.size)
    }

    private fun runUntil(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            looper.idle()
            if (condition()) return
            Thread.yield()
        }
        looper.idle()
        assertTrue("Condition timed out", condition())
    }

    private data class AssignCall(
        val email: String,
        val shuttleId: String,
        val confirmReassignment: Boolean,
        val expectedDisplacedDriverUid: String?,
        val expectedPreviousShuttleId: String?,
    )

    private class FakeProvisioningRepository : DriverProvisioningRepository {
        val assignCalls = mutableListOf<AssignCall>()
        var nextAssignResult: Result<Unit> = Result.success(Unit)

        override suspend fun listVehicles(): Result<List<RegisteredShuttle>> = Result.success(
            listOf(
                RegisteredShuttle("s-1", "TN 37 CA 3301", isActive = true, assignedDriverUid = "uid-a"),
                RegisteredShuttle("s-2", "TN 37 CA 3302", isActive = true, assignedDriverUid = null),
            ),
        )

        override suspend fun registerVehicle(vehicleNumber: String): Result<RegisteredShuttle> =
            Result.failure(UnsupportedOperationException())

        override suspend fun assignDriver(
            email: String,
            shuttleId: String,
            confirmReassignment: Boolean,
            expectedDisplacedDriverUid: String?,
            expectedPreviousShuttleId: String?,
        ): Result<Unit> {
            assignCalls.add(
                AssignCall(email, shuttleId, confirmReassignment, expectedDisplacedDriverUid, expectedPreviousShuttleId),
            )
            return nextAssignResult
        }

        override suspend fun unassignDriver(shuttleId: String): Result<Unit> = Result.success(Unit)
        override suspend fun setVehicleActive(shuttleId: String, active: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun validateMyDriverAssignment(): Result<DriverAssignment> =
            Result.failure(UnsupportedOperationException())
    }
}
