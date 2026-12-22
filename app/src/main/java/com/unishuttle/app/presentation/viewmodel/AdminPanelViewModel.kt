package com.unishuttle.app.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.unishuttle.app.domain.model.RegisteredShuttle
import com.unishuttle.app.domain.repository.DriverProvisioningRepository
import com.unishuttle.app.domain.repository.ReassignmentConfirmation
import com.unishuttle.app.domain.repository.ReassignmentConfirmationRequiredException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class AdminPanelUiState(
    val vehicles: List<RegisteredShuttle> = emptyList(),
    val registrationNumber: String = "",
    val driverEmail: String = "",
    val selectedShuttleId: String? = null,
    val isLoading: Boolean = false,
    val isBusy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val pendingReassignment: ReassignmentConfirmation? = null,
)

@HiltViewModel
class AdminPanelViewModel @Inject constructor(
    private val provisioningRepository: DriverProvisioningRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AdminPanelUiState(isLoading = true))
    val uiState: StateFlow<AdminPanelUiState> = _uiState.asStateFlow()

    init {
        refreshVehicles()
    }

    fun onRegistrationNumberChange(value: String) {
        _uiState.update { it.copy(registrationNumber = value, message = null, error = null) }
    }

    fun onDriverEmailChange(value: String) {
        _uiState.update { it.copy(driverEmail = value, message = null, error = null) }
    }

    fun selectVehicle(shuttleId: String) {
        _uiState.update { it.copy(selectedShuttleId = shuttleId, message = null, error = null) }
    }

    fun refreshVehicles() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            provisioningRepository.listVehicles()
                .onSuccess { vehicles ->
                    _uiState.update { state ->
                        state.copy(
                            vehicles = vehicles,
                            selectedShuttleId = state.selectedShuttleId?.takeIf { id -> vehicles.any { it.shuttleId == id } },
                            isLoading = false,
                            error = null,
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update { it.copy(isLoading = false, error = error.message ?: "Could not load vehicles.") }
                }
        }
    }

    fun registerVehicle() {
        val number = _uiState.value.registrationNumber.trim()
        if (number.isBlank()) {
            _uiState.update { it.copy(error = "Enter the vehicle registration number.") }
            return
        }
        viewModelScope.launch {
            setBusy(true)
            provisioningRepository.registerVehicle(number)
                .onSuccess { vehicle ->
                    _uiState.update {
                        it.copy(registrationNumber = "", selectedShuttleId = vehicle.shuttleId, message = "Vehicle registered.", error = null)
                    }
                    refreshVehicles()
                }
                .onFailure { error -> showFailure(error, "Vehicle registration failed.") }
            setBusy(false)
        }
    }

    fun assignDriver() {
        val state = _uiState.value
        val email = state.driverEmail.trim()
        val shuttleId = state.selectedShuttleId
        if (email.isBlank() || shuttleId.isNullOrBlank()) {
            _uiState.update { it.copy(error = "Enter the driver's account email and select a vehicle.") }
            return
        }
        viewModelScope.launch {
            setBusy(true)
            provisioningRepository.assignDriver(email, shuttleId)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            driverEmail = "",
                            message = "Driver assigned.",
                            error = null,
                            pendingReassignment = null,
                        )
                    }
                    refreshVehicles()
                }
                .onFailure { error ->
                    if (error is ReassignmentConfirmationRequiredException) {
                        val vehicleNumber = _uiState.value.vehicles
                            .firstOrNull { it.shuttleId == shuttleId }
                            ?.vehicleNumber ?: shuttleId
                        _uiState.update {
                            it.copy(
                                pendingReassignment = error.confirmation.copy(targetVehicleNumber = vehicleNumber),
                                error = null,
                                message = null,
                            )
                        }
                    } else {
                        showFailure(error, "Driver assignment failed.")
                    }
                }
            setBusy(false)
        }
    }

    fun confirmPendingReassignment() {
        val pending = _uiState.value.pendingReassignment ?: return
        viewModelScope.launch {
            setBusy(true)
            _uiState.update { it.copy(pendingReassignment = null) }
            provisioningRepository.assignDriver(
                email = pending.email,
                shuttleId = pending.shuttleId,
                confirmReassignment = true,
                expectedDisplacedDriverUid = pending.displacedDriverUid,
                expectedPreviousShuttleId = pending.previousShuttleId,
            )
                .onSuccess {
                    _uiState.update { it.copy(driverEmail = "", message = "Driver reassigned.", error = null) }
                    refreshVehicles()
                }
                .onFailure { error -> showFailure(error, "Driver reassignment failed.") }
            setBusy(false)
        }
    }

    fun dismissPendingReassignment() {
        _uiState.update { it.copy(pendingReassignment = null) }
    }

    fun unassignDriver(shuttleId: String) {
        viewModelScope.launch {
            setBusy(true)
            provisioningRepository.unassignDriver(shuttleId)
                .onSuccess {
                    _uiState.update { it.copy(message = "Driver unassigned.", error = null) }
                    refreshVehicles()
                }
                .onFailure { error -> showFailure(error, "Driver unassignment failed.") }
            setBusy(false)
        }
    }

    fun setVehicleActive(shuttleId: String, active: Boolean) {
        viewModelScope.launch {
            setBusy(true)
            provisioningRepository.setVehicleActive(shuttleId, active)
                .onSuccess {
                    _uiState.update { it.copy(message = if (active) "Vehicle reactivated." else "Vehicle deactivated.", error = null) }
                    refreshVehicles()
                }
                .onFailure { error -> showFailure(error, "Vehicle status update failed.") }
            setBusy(false)
        }
    }

    private fun setBusy(busy: Boolean) {
        _uiState.update { it.copy(isBusy = busy) }
    }

    private fun showFailure(error: Throwable, fallback: String) {
        _uiState.update { it.copy(error = error.message ?: fallback, message = null) }
    }
}
