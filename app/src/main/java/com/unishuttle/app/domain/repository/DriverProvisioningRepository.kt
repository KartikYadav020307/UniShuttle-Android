package com.unishuttle.app.domain.repository

import com.unishuttle.app.domain.model.DriverAssignment
import com.unishuttle.app.domain.model.RegisteredShuttle

data class ReassignmentConfirmation(
    val email: String,
    val shuttleId: String,
    val targetVehicleNumber: String,
    val displacedDriverUid: String?,
    val displacedDriverEmail: String?,
    val previousShuttleId: String?,
    val previousVehicleNumber: String?,
)

class ReassignmentConfirmationRequiredException(
    val confirmation: ReassignmentConfirmation,
    override val message: String,
) : Exception(message)

interface DriverProvisioningRepository {
    suspend fun listVehicles(): Result<List<RegisteredShuttle>>
    suspend fun registerVehicle(vehicleNumber: String): Result<RegisteredShuttle>
    suspend fun assignDriver(
        email: String,
        shuttleId: String,
        confirmReassignment: Boolean = false,
        expectedDisplacedDriverUid: String? = null,
        expectedPreviousShuttleId: String? = null,
    ): Result<Unit>
    suspend fun unassignDriver(shuttleId: String): Result<Unit>
    suspend fun setVehicleActive(shuttleId: String, active: Boolean): Result<Unit>
    suspend fun validateMyDriverAssignment(): Result<DriverAssignment>
}
