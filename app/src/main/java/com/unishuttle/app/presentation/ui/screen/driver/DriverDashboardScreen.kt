package com.unishuttle.app.presentation.ui.screen.driver

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import com.unishuttle.app.BuildConfig
import com.unishuttle.app.domain.model.AppUser
import com.unishuttle.app.domain.model.UserRole
import com.unishuttle.app.driver.DriverBroadcastStatus
import com.unishuttle.app.driver.DutyState
import com.unishuttle.app.presentation.ui.component.SeatMeter
import com.unishuttle.app.presentation.ui.component.SignOutDialog
import com.unishuttle.app.presentation.ui.component.UniButton
import com.unishuttle.app.presentation.ui.component.UniButtonVariant
import com.unishuttle.app.presentation.ui.component.UniCard
import com.unishuttle.app.presentation.ui.theme.UniColors
import com.unishuttle.app.presentation.ui.theme.UniShuttleTheme
import com.unishuttle.app.presentation.ui.theme.hardShadow
import com.unishuttle.app.presentation.viewmodel.DriverDashboardUiState
import com.unishuttle.app.presentation.viewmodel.DriverDashboardViewModel
import kotlinx.coroutines.delay
import java.util.Locale

internal enum class BroadcastBadgeKind {
    LIVE,
    DELAYED,
    NO_GPS,
    WAITING,
    ERROR,
    GPS_OFF,
}

internal data class BroadcastUiSummary(
    val badgeText: String,
    val badgeKind: BroadcastBadgeKind,
    val headline: String,
    val details: String? = null,
    val errorText: String? = null,
)

internal fun isDeviceLocationEnabled(context: Context): Boolean {
    val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
    return LocationManagerCompat.isLocationEnabled(locationManager)
}

internal fun formatRelativeAge(timestampMillis: Long, nowMillis: Long): String {
    val ageSeconds = ((nowMillis - timestampMillis) / 1_000L).coerceAtLeast(0L)
    return when {
        ageSeconds < 60L -> "${ageSeconds}s ago"
        ageSeconds < 3_600L -> "${ageSeconds / 60L}m ${ageSeconds % 60L}s ago"
        else -> "${ageSeconds / 3_600L}h ago"
    }
}

internal fun formatCoordinates(latitude: Double, longitude: Double, accuracyMeters: Float?): String {
    val coords = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
    return if (accuracyMeters != null && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
        "$coords (±${accuracyMeters.toInt()} m)"
    } else {
        coords
    }
}

internal fun resolveBroadcastUiSummary(
    isOnDuty: Boolean,
    isLocationEnabled: Boolean,
    status: DriverBroadcastStatus,
    nowMillis: Long,
): BroadcastUiSummary {
    val sentAt = status.lastSentAtMillis
    val errorAt = status.lastErrorAtMillis
    val hasNewerError = !status.lastErrorMessage.isNullOrBlank() &&
        (sentAt == null || (errorAt != null && errorAt >= sentAt))
    val coordsText = if (status.lastLatitude != null && status.lastLongitude != null) {
        formatCoordinates(status.lastLatitude, status.lastLongitude, status.lastAccuracyMeters)
    } else {
        null
    }
    val sentCountLabel = if (status.sentCount == 1L) "1 update sent" else "${status.sentCount} updates sent"

    return when {
        !isLocationEnabled -> BroadcastUiSummary(
            badgeText = "GPS OFF",
            badgeKind = BroadcastBadgeKind.GPS_OFF,
            headline = "Device Location (GPS) is turned off.",
            details = if (sentAt != null) {
                "Last sent ${formatRelativeAge(sentAt, nowMillis)} · $sentCountLabel"
            } else {
                "Turn on Location to broadcast coordinates."
            },
            errorText = if (hasNewerError) status.lastErrorMessage else null,
        )
        hasNewerError -> BroadcastUiSummary(
            badgeText = "WRITE FAILED",
            badgeKind = BroadcastBadgeKind.ERROR,
            headline = if (sentAt != null) {
                "Last sent ${formatRelativeAge(sentAt, nowMillis)} · $sentCountLabel"
            } else if (status.lastFixReceivedAtMillis != null) {
                "GPS fix received ${formatRelativeAge(status.lastFixReceivedAtMillis, nowMillis)}, not uploaded yet."
            } else {
                "Unable to broadcast location right now."
            },
            details = coordsText,
            errorText = status.lastErrorMessage,
        )
        !status.isLocationAvailable -> BroadcastUiSummary(
            badgeText = "NO GPS",
            badgeKind = BroadcastBadgeKind.NO_GPS,
            headline = if (sentAt != null) {
                "Last sent ${formatRelativeAge(sentAt, nowMillis)} · $sentCountLabel"
            } else {
                "Waiting for GPS signal…"
            },
            details = coordsText,
            errorText = status.locationStatusMessage
                ?: "GPS signal unavailable — move outdoors or check Location accuracy.",
        )
        sentAt != null -> {
            val isFresh = (nowMillis - sentAt) < 20_000L
            BroadcastUiSummary(
                badgeText = if (isFresh) "LIVE" else "DELAYED",
                badgeKind = if (isFresh) BroadcastBadgeKind.LIVE else BroadcastBadgeKind.DELAYED,
                headline = "Last sent ${formatRelativeAge(sentAt, nowMillis)} · $sentCountLabel",
                details = coordsText,
            )
        }
        status.lastFixReceivedAtMillis != null -> BroadcastUiSummary(
            badgeText = "UPLOADING",
            badgeKind = BroadcastBadgeKind.WAITING,
            headline = "GPS fix received ${formatRelativeAge(status.lastFixReceivedAtMillis, nowMillis)}, uploading…",
            details = coordsText,
        )
        isOnDuty -> BroadcastUiSummary(
            badgeText = "WAITING GPS",
            badgeKind = BroadcastBadgeKind.WAITING,
            headline = "Waiting for first GPS fix…",
            details = "Keep Location ON and step near a window or outdoors if indoors.",
        )
        else -> BroadcastUiSummary(
            badgeText = "IDLE",
            badgeKind = BroadcastBadgeKind.WAITING,
            headline = "Broadcast inactive.",
        )
    }
}

private fun openLocationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

private fun requestEnableLocation(
    context: Context,
    startDutyAfterEnable: Boolean,
    onSetPendingStart: (Boolean) -> Unit,
    onResolutionRequired: (IntentSenderRequest) -> Unit,
    onAlreadyEnabled: () -> Unit,
    onFallbackOpenSettings: () -> Unit,
) {
    if (isDeviceLocationEnabled(context)) {
        onAlreadyEnabled()
        return
    }

    onSetPendingStart(startDutyAfterEnable)
    val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L).build()
    val settingsRequest = LocationSettingsRequest.Builder()
        .addLocationRequest(locationRequest)
        .setAlwaysShow(true)
        .build()

    LocationServices.getSettingsClient(context)
        .checkLocationSettings(settingsRequest)
        .addOnSuccessListener {
            onSetPendingStart(false)
            if (isDeviceLocationEnabled(context)) {
                onAlreadyEnabled()
            } else {
                onFallbackOpenSettings()
            }
        }
        .addOnFailureListener { exception ->
            if (exception is ResolvableApiException) {
                runCatching {
                    onResolutionRequired(IntentSenderRequest.Builder(exception.resolution).build())
                }.onFailure {
                    onSetPendingStart(false)
                    onFallbackOpenSettings()
                }
            } else {
                onSetPendingStart(false)
                onFallbackOpenSettings()
            }
        }
}

@Composable
fun DriverDashboardScreen(
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DriverDashboardViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var pendingStartAfterLocationEnable by rememberSaveable { mutableStateOf(false) }

    val refreshLocationEnabled = {
        viewModel.setLocationEnabled(isDeviceLocationEnabled(context))
    }

    LaunchedEffect(Unit) {
        refreshLocationEnabled()
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshLocationEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refreshLocationEnabled()
            }
        }
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                addAction(LocationManager.MODE_CHANGED_ACTION)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val locationSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val shouldStart = pendingStartAfterLocationEnable
        pendingStartAfterLocationEnable = false
        val enabledNow = result.resultCode == Activity.RESULT_OK || isDeviceLocationEnabled(context)
        viewModel.setLocationEnabled(enabledNow)
        if (enabledNow) {
            if (shouldStart) {
                viewModel.toggleDuty(hasLocationPermission = true, isLocationEnabled = true)
            }
        } else {
            viewModel.reportLocationDisabled()
        }
    }

    val promptEnableLocation: (Boolean) -> Unit = { startAfterEnable ->
        requestEnableLocation(
            context = context,
            startDutyAfterEnable = startAfterEnable,
            onSetPendingStart = { pendingStartAfterLocationEnable = it },
            onResolutionRequired = { request -> locationSettingsLauncher.launch(request) },
            onAlreadyEnabled = {
                viewModel.setLocationEnabled(true)
                if (startAfterEnable) {
                    viewModel.toggleDuty(hasLocationPermission = true, isLocationEnabled = true)
                }
            },
            onFallbackOpenSettings = {
                viewModel.reportLocationDisabled()
                openLocationSettings(context)
            },
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            if (isDeviceLocationEnabled(context)) {
                viewModel.toggleDuty(hasLocationPermission = true, isLocationEnabled = true)
            } else {
                promptEnableLocation(true)
            }
        } else {
            viewModel.toggleDuty(hasLocationPermission = false, isLocationEnabled = isDeviceLocationEnabled(context))
        }
    }

    val onToggleDuty = {
        if (!uiState.isOnDuty) {
            val hasLocation = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasLocation) {
                val perms = mutableListOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                permissionLauncher.launch(perms.toTypedArray())
            } else if (!isDeviceLocationEnabled(context)) {
                promptEnableLocation(true)
            } else {
                viewModel.toggleDuty(hasLocationPermission = true, isLocationEnabled = true)
            }
        } else {
            viewModel.toggleDuty(hasLocationPermission = true, isLocationEnabled = isDeviceLocationEnabled(context))
        }
    }

    DriverDashboardContent(
        uiState = uiState,
        onToggleDuty = onToggleDuty,
        onEnableLocation = { promptEnableLocation(false) },
        onIncrementSeat = viewModel::incrementSeat,
        onDecrementSeat = viewModel::decrementSeat,
        onRetryCleanup = viewModel::retryCleanup,
        onClearError = viewModel::clearError,
        onLogout = onLogout,
        modifier = modifier,
    )
}

@Composable
fun DriverDashboardContent(
    uiState: DriverDashboardUiState,
    onToggleDuty: () -> Unit,
    onIncrementSeat: () -> Unit,
    onDecrementSeat: () -> Unit,
    onRetryCleanup: () -> Unit,
    onClearError: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    onEnableLocation: () -> Unit = {},
) {
    var showSignOutDialog by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(uiState.isOnDuty, uiState.broadcastStatus.lastSentAtMillis, uiState.broadcastStatus.lastFixReceivedAtMillis) {
        if (!uiState.isOnDuty) return@LaunchedEffect
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        // ── 1. Top Bar Header ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Driver Cockpit · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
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

            // Sign out action button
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
                    .clickable { showSignOutDialog = true },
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
            // ── 2. Driver & Vehicle Info Card ──
            UniCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "DRIVER SESSION",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = uiState.driver?.displayName?.ifBlank { "Driver" } ?: "Driver",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val shuttleId = uiState.driver?.shuttleId?.trim().orEmpty()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (shuttleId.isNotBlank()) UniColors.Sun else MaterialTheme.colorScheme.error)
                                .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = if (shuttleId.isNotBlank()) "Shuttle #$shuttleId" else "Unassigned Shuttle",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = UniColors.Ink,
                            )
                        }

                        Text(
                            text = if (shuttleId.isNotBlank()) "Authoritative route" else "Contact admin to assign",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // ── 3. Shift & Duty Card ──
            UniCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "SHIFT STATUS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )

                        // Status pill badge
                        val (statusBadgeBg, statusBadgeText, statusBadgeColor) = when (uiState.dutyState) {
                            is DutyState.OnDuty -> Triple(UniColors.Lime, "ON DUTY", UniColors.Ink)
                            is DutyState.Starting -> Triple(UniColors.Sun, "STARTING...", UniColors.Ink)
                            is DutyState.Stopping -> Triple(UniColors.Sun, "STOPPING...", UniColors.Ink)
                            is DutyState.CleanupFailed -> Triple(UniColors.Alert, "CLEANUP FAILED", Color.White)
                            is DutyState.Error -> Triple(UniColors.Alert, "ERROR", Color.White)
                            is DutyState.OffDuty -> Triple(MaterialTheme.colorScheme.surfaceVariant, "OFF DUTY", MaterialTheme.colorScheme.onSurface)
                        }

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(statusBadgeBg)
                                .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = statusBadgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = statusBadgeColor,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = when (uiState.dutyState) {
                            is DutyState.OnDuty -> if (!uiState.isLocationEnabled) {
                                "Paused — turn on device Location (GPS) to resume broadcasting."
                            } else {
                                "Live shift active. Broadcast status is shown below."
                            }
                            is DutyState.Starting -> "Acquiring GPS fix and registering foreground service..."
                            is DutyState.Stopping -> "Stopping location provider and unregistering..."
                            is DutyState.CleanupFailed -> "Tracking stopped locally, but remote cleanup failed."
                            is DutyState.Error -> "An error occurred with the duty service."
                            is DutyState.OffDuty -> "Location is private. Shuttle will not appear on student map."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (uiState.isOnDuty || !uiState.broadcastStatus.lastErrorMessage.isNullOrBlank()) {
                        val summary = resolveBroadcastUiSummary(
                            isOnDuty = uiState.isOnDuty,
                            isLocationEnabled = uiState.isLocationEnabled,
                            status = uiState.broadcastStatus,
                            nowMillis = nowMillis,
                        )
                        val (chipBg, chipTextColor) = when (summary.badgeKind) {
                            BroadcastBadgeKind.LIVE -> UniColors.Lime to UniColors.Ink
                            BroadcastBadgeKind.DELAYED, BroadcastBadgeKind.NO_GPS -> UniColors.Sun to UniColors.Ink
                            BroadcastBadgeKind.WAITING -> UniColors.Sky to UniColors.Ink
                            BroadcastBadgeKind.ERROR, BroadcastBadgeKind.GPS_OFF -> UniColors.Alert to Color.White
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .border(1.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "GPS BROADCAST",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(chipBg)
                                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = summary.badgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = chipTextColor,
                                    )
                                }
                            }

                            Text(
                                text = summary.headline,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )

                            summary.details?.let { details ->
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            summary.errorText?.let { err ->
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (summary.badgeKind == BroadcastBadgeKind.NO_GPS) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        UniColors.Alert
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Big tactile duty button
                    UniButton(
                        text = when {
                            uiState.dutyState is DutyState.OnDuty -> "End Shift (Go Off Duty)"
                            uiState.dutyState is DutyState.Starting -> "Starting Service..."
                            uiState.dutyState is DutyState.Stopping -> "Stopping Service..."
                            else -> "Start Shift (Go On Duty)"
                        },
                        onClick = onToggleDuty,
                        variant = if (uiState.isOnDuty) UniButtonVariant.Secondary else UniButtonVariant.Primary,
                        enabled = !uiState.isTransitioning && uiState.driver?.shuttleId?.isNotBlank() == true,
                        isLoading = uiState.isTransitioning,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // ── 3b. Location (GPS) Disabled Banner ──
            AnimatedVisibility(
                visible = !uiState.isLocationEnabled,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                UniCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = UniColors.NightSurface,
                    borderColor = UniColors.Sun,
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.LocationOff,
                                contentDescription = null,
                                tint = UniColors.Sun,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "Location (GPS) is turned off",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = UniColors.Sun,
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = "Turn on device Location so students can see your live shuttle dot on the map.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        UniButton(
                            text = "Turn On Location",
                            onClick = onEnableLocation,
                            variant = UniButtonVariant.Primary,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // ── 4. Cleanup Failed Banner (if applicable) ──
            AnimatedVisibility(
                visible = uiState.dutyState is DutyState.CleanupFailed,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                val cleanup = uiState.dutyState as? DutyState.CleanupFailed
                UniCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = UniColors.NightSurface,
                    borderColor = UniColors.Alert,
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = UniColors.Alert,
                                modifier = Modifier.size(24.dp),
                            )
                            Text(
                                text = "Remote Cleanup Incomplete",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = UniColors.Alert,
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = cleanup?.message ?: "Local tracking stopped, but server cleanup failed. Students may still see this shuttle as active.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        UniButton(
                            text = "Retry Remote Cleanup",
                            onClick = onRetryCleanup,
                            variant = UniButtonVariant.Primary,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // ── 5. General Error Banner ──
            AnimatedVisibility(
                visible = uiState.errorMessage != null && uiState.dutyState !is DutyState.CleanupFailed,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                UniCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = UniColors.NightSurface,
                    borderColor = UniColors.Alert,
                    onClick = onClearError,
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = UniColors.Alert,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = uiState.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Dismiss",
                            style = MaterialTheme.typography.labelSmall,
                            color = UniColors.Alert,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            // ── 6. Seat Capacity Cockpit Card ──
            UniCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "AVAILABLE SEATS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )

                        if (uiState.isSaving) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = "Syncing...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // Large tactile seat numbers
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = "${uiState.availableSeats}",
                            style = MaterialTheme.typography.displayLarge.copy(fontSize = 56.sp),
                            fontWeight = FontWeight.Black,
                            color = if (uiState.availableSeats > 0) MaterialTheme.colorScheme.onSurface else UniColors.Alert,
                        )
                        Text(
                            text = "of ${uiState.totalSeats} seats free",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Visual meter bar
                    val occupiedSeats = (uiState.totalSeats - uiState.availableSeats).coerceAtLeast(0)
                    SeatMeter(
                        occupiedSeats = occupiedSeats,
                        totalSeats = uiState.totalSeats,
                        showHeader = false,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Large 72dp tactile buttons designed for moving vehicle ergonomics
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // Decrement seat button (-1 free seat / passenger boarded)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(72.dp)
                                .hardShadow(
                                    shape = RoundedCornerShape(12.dp),
                                    offset = if (uiState.availableSeats > 0 && !uiState.isSaving) 3.dp else 0.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (uiState.availableSeats > 0 && !uiState.isSaving) {
                                        MaterialTheme.colorScheme.surface
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                )
                                .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                                .clickable(
                                    enabled = uiState.availableSeats > 0 && !uiState.isSaving,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onDecrementSeat()
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "− 1 Seat",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (uiState.availableSeats > 0 && !uiState.isSaving) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }

                        // Increment seat button (+1 free seat / passenger alighted)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(72.dp)
                                .hardShadow(
                                    shape = RoundedCornerShape(12.dp),
                                    offset = if (uiState.availableSeats < uiState.totalSeats && !uiState.isSaving) 3.dp else 0.dp,
                                    color = MaterialTheme.colorScheme.outline,
                                )
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (uiState.availableSeats < uiState.totalSeats && !uiState.isSaving) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                )
                                .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                                .clickable(
                                    enabled = uiState.availableSeats < uiState.totalSeats && !uiState.isSaving,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onIncrementSeat()
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "+ 1 Seat",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (uiState.availableSeats < uiState.totalSeats && !uiState.isSaving) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }

                    if (!uiState.isOnDuty) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Note: Changes update seat capacity while off duty.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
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
}

@Preview(name = "DriverDashboard - On Duty Light", showBackground = true, widthDp = 380, heightDp = 820)
@Composable
fun DriverDashboardPreviewOnDutyLight() {
    UniShuttleTheme(darkTheme = false) {
        DriverDashboardContent(
            uiState = DriverDashboardUiState(
                driver = AppUser(uid = "d1", email = "driver@campus.edu", displayName = "Ramesh Kumar", role = UserRole.DRIVER, shuttleId = "101"),
                dutyState = DutyState.OnDuty,
                availableSeats = 14,
                totalSeats = 24,
            ),
            onToggleDuty = {},
            onIncrementSeat = {},
            onDecrementSeat = {},
            onRetryCleanup = {},
            onClearError = {},
            onLogout = {},
        )
    }
}

@Preview(name = "DriverDashboard - Off Duty Dark", showBackground = true, widthDp = 380, heightDp = 820)
@Composable
fun DriverDashboardPreviewOffDutyDark() {
    UniShuttleTheme(darkTheme = true) {
        DriverDashboardContent(
            uiState = DriverDashboardUiState(
                driver = AppUser(uid = "d1", email = "driver@campus.edu", displayName = "Ramesh Kumar", role = UserRole.DRIVER, shuttleId = "101"),
                dutyState = DutyState.OffDuty,
                availableSeats = 24,
                totalSeats = 24,
            ),
            onToggleDuty = {},
            onIncrementSeat = {},
            onDecrementSeat = {},
            onRetryCleanup = {},
            onClearError = {},
            onLogout = {},
        )
    }
}
