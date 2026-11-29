package com.unishuttle.app.domain.repository

import com.unishuttle.app.domain.model.DriverAssignment
import com.unishuttle.app.domain.model.RegisteredShuttle

interface DriverProvisioningRepository {
    suspend fun listVehicles(): Result<List<RegisteredShuttle>>
    suspend fun registerVehicle(vehicleNumber: String): Result<RegisteredShuttle>
    suspend fun assignDriver(email: String, shuttleId: String): Result<Unit>
    suspend fun unassignDriver(shuttleId: String): Result<Unit>
    suspend fun setVehicleActive(shuttleId: String, active: Boolean): Result<Unit>
    suspend fun validateMyDriverAssignment(): Result<DriverAssignment>
}
