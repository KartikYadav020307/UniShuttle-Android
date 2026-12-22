package com.unishuttle.app.data.repository

import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.unishuttle.app.domain.model.DriverAssignment
import com.unishuttle.app.domain.model.RegisteredShuttle
import com.unishuttle.app.domain.repository.DriverProvisioningRepository
import com.unishuttle.app.domain.repository.ReassignmentConfirmation
import com.unishuttle.app.domain.repository.ReassignmentConfirmationRequiredException
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseDriverProvisioningRepository @Inject constructor(
    private val functions: FirebaseFunctions,
) : DriverProvisioningRepository {
    override suspend fun listVehicles(): Result<List<RegisteredShuttle>> = runCatching {
        val result = functions.getHttpsCallable("listVehicles").call().await().data as Map<*, *>
        val vehicles = result["vehicles"] as? List<*> ?: emptyList<Any>()
        vehicles.mapNotNull { value -> (value as? Map<*, *>)?.toRegisteredShuttle() }
    }

    override suspend fun registerVehicle(vehicleNumber: String): Result<RegisteredShuttle> = runCatching {
        val result = functions.getHttpsCallable("registerVehicle")
            .call(mapOf("vehicleNumber" to vehicleNumber)).await().data as Map<*, *>
        RegisteredShuttle(
            shuttleId = result["shuttleId"] as String,
            vehicleNumber = result["vehicleNumber"] as String,
            isActive = true,
            assignedDriverUid = null,
        )
    }

    override suspend fun assignDriver(
        email: String,
        shuttleId: String,
        confirmReassignment: Boolean,
        expectedDisplacedDriverUid: String?,
        expectedPreviousShuttleId: String?,
    ): Result<Unit> = runCatching {
        val payload = buildMap<String, Any?> {
            put("email", email)
            put("shuttleId", shuttleId)
            if (confirmReassignment) {
                put("confirmReassignment", true)
                put("expectedDisplacedDriverUid", expectedDisplacedDriverUid)
                put("expectedPreviousShuttleId", expectedPreviousShuttleId)
            }
        }
        try {
            functions.getHttpsCallable("assignDriver").call(payload).await()
        } catch (error: FirebaseFunctionsException) {
            val details = error.details as? Map<*, *>
            if (details?.get("code") == "REASSIGNMENT_CONFIRMATION_REQUIRED") {
                throw ReassignmentConfirmationRequiredException(
                    confirmation = ReassignmentConfirmation(
                        email = email,
                        shuttleId = shuttleId,
                        targetVehicleNumber = shuttleId,
                        displacedDriverUid = details["displacedDriverUid"] as? String,
                        displacedDriverEmail = details["displacedDriverEmail"] as? String,
                        previousShuttleId = details["previousShuttleId"] as? String,
                        previousVehicleNumber = details["previousVehicleNumber"] as? String,
                    ),
                    message = error.message ?: "Confirm reassignment before continuing.",
                )
            }
            throw error
        }
        Unit
    }

    override suspend fun unassignDriver(shuttleId: String): Result<Unit> = runCatching {
        functions.getHttpsCallable("unassignDriver").call(mapOf("shuttleId" to shuttleId)).await()
    }

    override suspend fun setVehicleActive(shuttleId: String, active: Boolean): Result<Unit> = runCatching {
        functions.getHttpsCallable("setVehicleActive").call(mapOf("shuttleId" to shuttleId, "isActive" to active)).await()
    }

    override suspend fun validateMyDriverAssignment(): Result<DriverAssignment> = runCatching {
        val result = functions.getHttpsCallable("validateMyDriverAssignment").call().await().data as Map<*, *>
        DriverAssignment(shuttleId = result["shuttleId"] as String)
    }

    private fun Map<*, *>.toRegisteredShuttle(): RegisteredShuttle? {
        val id = this["shuttleId"] as? String ?: return null
        val number = this["vehicleNumber"] as? String ?: return null
        return RegisteredShuttle(
            shuttleId = id,
            vehicleNumber = number,
            isActive = this["isActive"] as? Boolean ?: false,
            assignedDriverUid = this["assignedDriverUid"] as? String,
        )
    }
}
