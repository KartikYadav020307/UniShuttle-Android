package com.unishuttle.app.presentation.ui.screen.admin

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.unishuttle.app.BuildConfig
import com.unishuttle.app.domain.model.RegisteredShuttle
import com.unishuttle.app.domain.repository.ReassignmentConfirmation
import com.unishuttle.app.presentation.ui.component.SignOutDialog
import com.unishuttle.app.presentation.ui.component.UniButton
import com.unishuttle.app.presentation.ui.component.UniButtonVariant
import com.unishuttle.app.presentation.ui.component.UniCard
import com.unishuttle.app.presentation.ui.theme.UniColors
import com.unishuttle.app.presentation.ui.theme.UniShuttleTheme
import com.unishuttle.app.presentation.ui.theme.hardShadow
import com.unishuttle.app.presentation.viewmodel.AdminPanelUiState
import com.unishuttle.app.presentation.viewmodel.AdminPanelViewModel

private val FieldShape = RoundedCornerShape(14.dp)
private val PillShape = RoundedCornerShape(999.dp)
private const val BUSY_REGISTER = "register"
private const val BUSY_ASSIGN = "assign"

@Composable
fun AdminPanelScreen(
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: AdminPanelViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AdminPanelContent(
        state = state,
        onRegistrationNumberChange = viewModel::onRegistrationNumberChange,
        onRegisterVehicle = viewModel::registerVehicle,
        onDriverEmailChange = viewModel::onDriverEmailChange,
        onSelectVehicle = viewModel::selectVehicle,
        onAssignDriver = viewModel::assignDriver,
        onRefreshVehicles = viewModel::refreshVehicles,
        onUnassignDriver = viewModel::unassignDriver,
        onSetVehicleActive = viewModel::setVehicleActive,
        onConfirmReassignment = viewModel::confirmPendingReassignment,
        onDismissReassignment = viewModel::dismissPendingReassignment,
        onLogout = onLogout,
        modifier = modifier,
    )
}

@Composable
internal fun AdminPanelContent(
    state: AdminPanelUiState,
    onRegistrationNumberChange: (String) -> Unit,
    onRegisterVehicle: () -> Unit,
    onDriverEmailChange: (String) -> Unit,
    onSelectVehicle: (String) -> Unit,
    onAssignDriver: () -> Unit,
    onRefreshVehicles: () -> Unit,
    onUnassignDriver: (String) -> Unit,
    onSetVehicleActive: (String, Boolean) -> Unit,
    onConfirmReassignment: () -> Unit,
    onDismissReassignment: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var vehicleMenuExpanded by remember { mutableStateOf(false) }
    var showSignOutDialog by rememberSaveable { mutableStateOf(false) }
    var busyAction by rememberSaveable { mutableStateOf<String?>(null) }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(state.isBusy) {
        if (!state.isBusy) {
            busyAction = null
        }
    }

    val activeVehicles = remember(state.vehicles) { state.vehicles.filter { it.isActive } }
    val assignedCount = remember(activeVehicles) { activeVehicles.count { it.assignedDriverUid != null } }
    val openCount = remember(activeVehicles, assignedCount) { activeVehicles.size - assignedCount }
    val selectedActiveVehicle = remember(state.vehicles, state.selectedShuttleId) {
        state.vehicles.firstOrNull { it.shuttleId == state.selectedShuttleId && it.isActive }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState()),
    ) {
        // ── 1. Top Bar Header (matches Driver & Student panels) ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Fleet Admin · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "UniShuttle",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold,
                )
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .hardShadow(
                        shape = CircleShape,
                        offset = 3.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .clickable(role = Role.Button) { showSignOutDialog = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                    contentDescription = "Sign out",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── 2. Compact Fleet Summary Strip ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FleetStatTile(
                    label = "ACTIVE",
                    value = activeVehicles.size,
                    dotColor = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f),
                )
                FleetStatTile(
                    label = "ASSIGNED",
                    value = assignedCount,
                    dotColor = UniColors.Lime,
                    modifier = Modifier.weight(1f),
                )
                FleetStatTile(
                    label = "OPEN",
                    value = openCount,
                    dotColor = UniColors.Sun,
                    modifier = Modifier.weight(1f),
                )
            }

            // ── 3. Inline Feedback Banner (only visible when needed) ──
            if (state.error != null) {
                StatusBanner(
                    text = state.error,
                    isError = true,
                )
            } else if (state.message != null) {
                StatusBanner(
                    text = state.message,
                    isError = false,
                )
            }

            // ── 4. Register Vehicle Card ──
            UniCard(
                modifier = Modifier.fillMaxWidth(),
                shadowOffset = 3.dp,
            ) {
                Text(
                    text = "REGISTER VEHICLE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                )
                Spacer(modifier = Modifier.height(10.dp))
                AdminTextField(
                    value = state.registrationNumber,
                    onValueChange = onRegistrationNumberChange,
                    placeholder = "e.g. TN 99 ZZ 1234",
                    enabled = !state.isBusy,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            if (!state.isBusy && state.registrationNumber.isNotBlank()) {
                                busyAction = BUSY_REGISTER
                                onRegisterVehicle()
                            }
                        },
                    ),
                )
                Spacer(modifier = Modifier.height(12.dp))
                val isRegisterLoading = state.isBusy && busyAction == BUSY_REGISTER
                UniButton(
                    text = "Register vehicle",
                    onClick = {
                        keyboardController?.hide()
                        busyAction = BUSY_REGISTER
                        onRegisterVehicle()
                    },
                    enabled = (!state.isBusy && state.registrationNumber.isNotBlank()) || isRegisterLoading,
                    isLoading = isRegisterLoading,
                    variant = UniButtonVariant.Secondary,
                )
            }

            // ── 5. Assign Driver Card ──
            UniCard(
                modifier = Modifier.fillMaxWidth(),
                shadowOffset = 3.dp,
            ) {
                Text(
                    text = "ASSIGN DRIVER",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                )
                Spacer(modifier = Modifier.height(10.dp))
                AdminTextField(
                    value = state.driverEmail,
                    onValueChange = onDriverEmailChange,
                    placeholder = "Existing driver account email",
                    enabled = !state.isBusy,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            keyboardController?.hide()
                            if (!state.isBusy && state.driverEmail.isNotBlank() && selectedActiveVehicle != null) {
                                busyAction = BUSY_ASSIGN
                                onAssignDriver()
                            }
                        },
                    ),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Box(modifier = Modifier.fillMaxWidth()) {
                    val canOpenPicker = !state.isBusy && activeVehicles.isNotEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .clip(FieldShape)
                            .background(MaterialTheme.colorScheme.surface)
                            .border(
                                width = 1.5.dp,
                                color = if (canOpenPicker) {
                                    MaterialTheme.colorScheme.outline
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                },
                                shape = FieldShape,
                            )
                            .clickable(
                                enabled = canOpenPicker,
                                role = Role.DropdownList,
                                onClick = {
                                    keyboardController?.hide()
                                    vehicleMenuExpanded = true
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (selectedActiveVehicle != null) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (selectedActiveVehicle.assignedDriverUid != null) UniColors.Lime else UniColors.Sun,
                                        )
                                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                                )
                            }
                            Text(
                                text = when {
                                    activeVehicles.isEmpty() -> "No active vehicles available"
                                    selectedActiveVehicle != null -> selectedActiveVehicle.vehicleNumber
                                    else -> "Select a vehicle"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selectedActiveVehicle != null) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Medium
                                },
                                color = if (selectedActiveVehicle != null) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Choose vehicle",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = vehicleMenuExpanded && activeVehicles.isNotEmpty(),
                        onDismissRequest = { vehicleMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surface,
                        shape = FieldShape,
                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline),
                    ) {
                        activeVehicles.forEach { vehicle ->
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .widthIn(min = 220.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = vehicle.vehicleNumber,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = if (vehicle.assignedDriverUid != null) "Assigned" else "Open",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                onClick = {
                                    onSelectVehicle(vehicle.shuttleId)
                                    vehicleMenuExpanded = false
                                },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                val isAssignLoading = state.isBusy && busyAction == BUSY_ASSIGN
                UniButton(
                    text = "Assign or reassign",
                    onClick = {
                        keyboardController?.hide()
                        busyAction = BUSY_ASSIGN
                        onAssignDriver()
                    },
                    enabled = (!state.isBusy && state.driverEmail.isNotBlank() && selectedActiveVehicle != null) || isAssignLoading,
                    isLoading = isAssignLoading,
                    variant = UniButtonVariant.Primary,
                )
            }

            // ── 6. Registered Vehicles Header ──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "REGISTERED VEHICLES",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                    Box(
                        modifier = Modifier
                            .clip(PillShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .border(1.dp, MaterialTheme.colorScheme.outline, PillShape)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${state.vehicles.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // Compact Refresh pill button
                Row(
                    modifier = Modifier
                        .alpha(if (!state.isBusy && !state.isLoading) 1f else 0.55f)
                        .defaultMinSize(minHeight = 36.dp)
                        .clip(PillShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.5.dp, MaterialTheme.colorScheme.outline, PillShape)
                        .clickable(
                            enabled = !state.isBusy && !state.isLoading,
                            role = Role.Button,
                            onClick = onRefreshVehicles,
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.isLoading && state.vehicles.isNotEmpty()) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = "Refresh",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            // ── 7. Vehicle List / Loading / Empty ──
            when {
                state.isLoading && state.vehicles.isEmpty() -> {
                    UniCard(
                        modifier = Modifier.fillMaxWidth(),
                        shadowOffset = 3.dp,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Loading vehicles...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                state.vehicles.isEmpty() -> {
                    UniCard(
                        modifier = Modifier.fillMaxWidth(),
                        shadowOffset = 3.dp,
                    ) {
                        Text(
                            text = "No vehicles registered yet.",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Add a registration number above to start assigning drivers.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    state.vehicles.forEach { vehicle ->
                        key(vehicle.shuttleId) {
                            val unassignKey = "unassign:${vehicle.shuttleId}"
                            val toggleKey = "toggle:${vehicle.shuttleId}"
                            VehicleStatusCard(
                                vehicle = vehicle,
                                isSelected = vehicle.shuttleId == state.selectedShuttleId && vehicle.isActive,
                                enabled = !state.isBusy,
                                isUnassignLoading = state.isBusy && busyAction == unassignKey,
                                isToggleLoading = state.isBusy && busyAction == toggleKey,
                                onSelect = {
                                    keyboardController?.hide()
                                    onSelectVehicle(vehicle.shuttleId)
                                },
                                onUnassign = {
                                    busyAction = unassignKey
                                    onUnassignDriver(vehicle.shuttleId)
                                },
                                onToggleActive = {
                                    busyAction = toggleKey
                                    onSetVehicleActive(vehicle.shuttleId, !vehicle.isActive)
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showSignOutDialog) {
        SignOutDialog(
            onConfirm = {
                showSignOutDialog = false
                onLogout()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    val pending = state.pendingReassignment
    if (pending != null) {
        ReassignmentConfirmDialog(
            pending = pending,
            enabled = !state.isBusy,
            onConfirm = {
                busyAction = BUSY_ASSIGN
                onConfirmReassignment()
            },
            onDismiss = onDismissReassignment,
        )
    }
}

@Composable
private fun FleetStatTile(
    label: String,
    value: Int,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(FieldShape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.5.dp, MaterialTheme.colorScheme.outline, FieldShape)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = "$value",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StatusBanner(
    text: String,
    isError: Boolean,
) {
    val bgColor = if (isError) {
        MaterialTheme.colorScheme.surface
    } else {
        UniColors.Lime
    }
    val borderColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        UniColors.Ink
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onSurface
    } else {
        UniColors.Ink
    }
    val iconColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        UniColors.Ink
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(FieldShape)
            .background(bgColor)
            .border(1.5.dp, borderColor, FieldShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor,
        )
    }
}

@Composable
private fun AdminTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        shape = FieldShape,
        textStyle = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
        ),
        placeholder = {
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            disabledBorderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            cursorColor = MaterialTheme.colorScheme.primary,
            focusedTextColor = MaterialTheme.colorScheme.onSurface,
            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        ),
    )
}

@Composable
private fun VehicleStatusCard(
    vehicle: RegisteredShuttle,
    isSelected: Boolean,
    enabled: Boolean,
    isUnassignLoading: Boolean,
    isToggleLoading: Boolean,
    onSelect: () -> Unit,
    onUnassign: () -> Unit,
    onToggleActive: () -> Unit,
) {
    val (badgeBg, badgeText, badgeContentColor) = when {
        !vehicle.isActive -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            "INACTIVE",
            MaterialTheme.colorScheme.onSurface,
        )
        vehicle.assignedDriverUid != null -> Triple(UniColors.Lime, "ASSIGNED", UniColors.Ink)
        else -> Triple(UniColors.Sun, "OPEN", UniColors.Ink)
    }

    UniCard(
        modifier = Modifier.fillMaxWidth(),
        shadowOffset = 3.dp,
        borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        onClick = if (vehicle.isActive && enabled) onSelect else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = vehicle.vehicleNumber,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isSelected) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Selected for assignment",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .clip(PillShape)
                    .background(badgeBg)
                    .border(1.dp, MaterialTheme.colorScheme.outline, PillShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = badgeContentColor,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (vehicle.assignedDriverUid != null) {
                ActionPillButton(
                    text = "Unassign",
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    borderColor = MaterialTheme.colorScheme.outline,
                    enabled = enabled,
                    isLoading = isUnassignLoading,
                    onClick = onUnassign,
                )
            }
            ActionPillButton(
                text = if (vehicle.isActive) "Deactivate" else "Reactivate",
                containerColor = if (vehicle.isActive) {
                    MaterialTheme.colorScheme.surface
                } else {
                    UniColors.Lime
                },
                contentColor = if (vehicle.isActive) {
                    MaterialTheme.colorScheme.error
                } else {
                    UniColors.Ink
                },
                borderColor = if (vehicle.isActive) {
                    MaterialTheme.colorScheme.error
                } else {
                    UniColors.Ink
                },
                enabled = enabled,
                isLoading = isToggleLoading,
                onClick = onToggleActive,
            )
        }
    }
}

@Composable
private fun ActionPillButton(
    text: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    isLoading: Boolean = false,
) {
    Box(
        modifier = Modifier
            .alpha(if (enabled || isLoading) 1f else 0.5f)
            .defaultMinSize(minHeight = 40.dp)
            .clip(PillShape)
            .background(containerColor)
            .border(1.5.dp, borderColor, PillShape)
            .clickable(enabled = enabled && !isLoading, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = contentColor,
            modifier = Modifier.alpha(if (isLoading) 0f else 1f),
        )
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = contentColor,
            )
        }
    }
}

@Composable
private fun ReassignmentConfirmDialog(
    pending: ReassignmentConfirmation,
    enabled: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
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

    Dialog(onDismissRequest = { if (enabled) onDismiss() }) {
        Box(modifier = Modifier.padding(end = 4.dp, bottom = 4.dp)) {
            UniCard(
                modifier = Modifier.fillMaxWidth(),
                shadowOffset = 4.dp,
                borderColor = MaterialTheme.colorScheme.outline,
            ) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(UniColors.Sun)
                                .border(1.5.dp, MaterialTheme.colorScheme.outline, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = UniColors.Ink,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = "Confirm reassignment",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Assign ${pending.email} to ${pending.targetVehicleNumber}?",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    if (impacts.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(FieldShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .border(1.dp, MaterialTheme.colorScheme.outline, FieldShape)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            impacts.forEach { impact ->
                                Text(
                                    text = "• $impact",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        ActionPillButton(
                            text = "Cancel",
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            borderColor = MaterialTheme.colorScheme.outline,
                            enabled = enabled,
                            onClick = onDismiss,
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        ActionPillButton(
                            text = "Confirm",
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            borderColor = MaterialTheme.colorScheme.outline,
                            enabled = enabled,
                            onClick = onConfirm,
                        )
                    }
                }
            }
        }
    }
}

private val PreviewVehicles = listOf(
    RegisteredShuttle(shuttleId = "s1", vehicleNumber = "TN 99 ZZ 1234", isActive = true, assignedDriverUid = "d1"),
    RegisteredShuttle(shuttleId = "s2", vehicleNumber = "TN 23 AB 4567", isActive = true, assignedDriverUid = null),
    RegisteredShuttle(shuttleId = "s3", vehicleNumber = "TN 23 CD 8910", isActive = false, assignedDriverUid = null),
)

@Preview(name = "AdminPanel - Dark")
@Composable
private fun AdminPanelPreviewDark() {
    UniShuttleTheme(darkTheme = true) {
        AdminPanelContent(
            state = AdminPanelUiState(
                vehicles = PreviewVehicles,
                selectedShuttleId = "s2",
            ),
            onRegistrationNumberChange = {},
            onRegisterVehicle = {},
            onDriverEmailChange = {},
            onSelectVehicle = {},
            onAssignDriver = {},
            onRefreshVehicles = {},
            onUnassignDriver = {},
            onSetVehicleActive = { _, _ -> },
            onConfirmReassignment = {},
            onDismissReassignment = {},
            onLogout = {},
        )
    }
}

@Preview(name = "AdminPanel - Light")
@Composable
private fun AdminPanelPreviewLight() {
    UniShuttleTheme(darkTheme = false) {
        AdminPanelContent(
            state = AdminPanelUiState(
                vehicles = PreviewVehicles,
                selectedShuttleId = "s1",
                message = "Driver assigned.",
            ),
            onRegistrationNumberChange = {},
            onRegisterVehicle = {},
            onDriverEmailChange = {},
            onSelectVehicle = {},
            onAssignDriver = {},
            onRefreshVehicles = {},
            onUnassignDriver = {},
            onSetVehicleActive = { _, _ -> },
            onConfirmReassignment = {},
            onDismissReassignment = {},
            onLogout = {},
        )
    }
}
