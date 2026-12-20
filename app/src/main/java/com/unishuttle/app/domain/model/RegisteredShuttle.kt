package com.unishuttle.app.domain.model

data class RegisteredShuttle(
    val shuttleId: String,
    val vehicleNumber: String,
    val isActive: Boolean,
    val assignedDriverUid: String?,
)

data class DriverAssignment(
    val shuttleId: String,
)
