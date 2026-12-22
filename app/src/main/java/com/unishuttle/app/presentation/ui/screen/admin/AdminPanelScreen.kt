package com.unishuttle.app.presentation.ui.screen.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.unishuttle.app.domain.model.RegisteredShuttle
import com.unishuttle.app.presentation.viewmodel.AdminPanelViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminPanelScreen(
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AdminPanelViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var vehicleMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text("Fleet administration") },
                actions = {
                    IconButton(onClick = onLogout) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Sign out")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Register vehicle", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = state.registrationNumber,
                        onValueChange = viewModel::onRegistrationNumberChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Vehicle registration number") },
                    )
                    Button(
                        onClick = viewModel::registerVehicle,
                        enabled = !state.isBusy && state.registrationNumber.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Register vehicle")
                    }
                }
            }

            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Assign driver", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(
                        value = state.driverEmail,
                        onValueChange = viewModel::onDriverEmailChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Existing driver account email") },
                    )
                    Box {
                        OutlinedButton(
                            onClick = { vehicleMenuExpanded = true },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                state.vehicles.firstOrNull { it.shuttleId == state.selectedShuttleId }
                                    ?.vehicleNumber ?: "Select a vehicle",
                            )
                        }
                        DropdownMenu(
                            expanded = vehicleMenuExpanded,
                            onDismissRequest = { vehicleMenuExpanded = false },
                        ) {
                            state.vehicles.filter { it.isActive }.forEach { vehicle ->
                                DropdownMenuItem(
                                    text = { Text(vehicle.vehicleNumber) },
                                    onClick = {
                                        viewModel.selectVehicle(vehicle.shuttleId)
                                        vehicleMenuExpanded = false
                                    },
                                )
                            }
                        }
                    }
                    Button(
                        onClick = viewModel::assignDriver,
                        enabled = !state.isBusy && state.driverEmail.isNotBlank() && state.selectedShuttleId != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Assign or reassign")
                    }
                }
            }

            if (state.error != null) {
                Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
            } else if (state.message != null) {
                Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.primary)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Registered vehicles", style = MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick = viewModel::refreshVehicles, enabled = !state.isBusy) {
                    Text("Refresh")
                }
            }
            if (state.isLoading) {
                CircularProgressIndicator()
            } else if (state.vehicles.isEmpty()) {
                Text("No vehicles registered.")
            } else {
                state.vehicles.forEach { vehicle ->
                    VehicleStatusCard(
                        vehicle = vehicle,
                        enabled = !state.isBusy,
                        onUnassign = { viewModel.unassignDriver(vehicle.shuttleId) },
                        onToggleActive = { viewModel.setVehicleActive(vehicle.shuttleId, !vehicle.isActive) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    val pending = state.pendingReassignment
    if (pending != null) {
        val impacts = buildList {
            if (pending.displacedDriverUid != null) {
                val displacedLabel = pending.displacedDriverEmail ?: pending.displacedDriverUid
                add("Current driver ($displacedLabel) will be unassigned from ${pending.targetVehicleNumber}.")
            }
            if (pending.previousShuttleId != null) {
                val previousLabel = pending.previousVehicleNumber ?: pending.previousShuttleId
                add("Driver ${pending.email} will be moved off $previousLabel.")
            }
        }
        AlertDialog(
            onDismissRequest = viewModel::dismissPendingReassignment,
            title = { Text("Confirm reassignment") },
            text = {
                Text(
                    buildString {
                        append("Assign ${pending.email} to ${pending.targetVehicleNumber}?")
                        if (impacts.isNotEmpty()) {
                            append("\n\n")
                            append(impacts.joinToString("\n"))
                        }
                    },
                )
            },
            confirmButton = {
                Button(onClick = viewModel::confirmPendingReassignment, enabled = !state.isBusy) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                OutlinedButton(onClick = viewModel::dismissPendingReassignment, enabled = !state.isBusy) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun VehicleStatusCard(
    vehicle: RegisteredShuttle,
    enabled: Boolean,
    onUnassign: () -> Unit,
    onToggleActive: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(vehicle.vehicleNumber, style = MaterialTheme.typography.titleMedium)
            Text(
                text = when {
                    !vehicle.isActive -> "Inactive"
                    vehicle.assignedDriverUid != null -> "Active · assigned"
                    else -> "Active · unassigned"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vehicle.assignedDriverUid != null) {
                    OutlinedButton(onClick = onUnassign, enabled = enabled) { Text("Unassign") }
                }
                OutlinedButton(onClick = onToggleActive, enabled = enabled) {
                    Text(if (vehicle.isActive) "Deactivate" else "Reactivate")
                }
            }
        }
    }
}
