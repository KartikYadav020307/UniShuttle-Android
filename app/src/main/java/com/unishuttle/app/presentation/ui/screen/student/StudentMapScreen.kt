package com.unishuttle.app.presentation.ui.screen.student

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.unishuttle.app.BuildConfig
import com.unishuttle.app.config.MapProviderConfig
import com.unishuttle.app.domain.model.CampusLatLng
import com.unishuttle.app.domain.model.CampusRoute
import com.unishuttle.app.domain.model.RouteGeometry
import com.unishuttle.app.domain.model.ShuttleLocation
import com.unishuttle.app.domain.model.ShuttleStop
import com.unishuttle.app.domain.model.StopAlert
import com.unishuttle.app.presentation.ui.component.AlertChip
import com.unishuttle.app.presentation.ui.component.MapFrame
import com.unishuttle.app.presentation.ui.component.SignOutDialog
import com.unishuttle.app.presentation.ui.map.CampusMapController
import com.unishuttle.app.presentation.ui.map.MapLibreCampusMap
import com.unishuttle.app.presentation.ui.screen.map.CampusMapDefaults
import com.unishuttle.app.presentation.ui.theme.UniColors
import com.unishuttle.app.presentation.ui.theme.UniShuttleTheme
import com.unishuttle.app.presentation.ui.theme.hardShadow
import com.unishuttle.app.presentation.viewmodel.CampusMapViewModel

/** Stop-only model used for the existing stop alert sheet. */
data class CampusStop(
    val id: String,
    val name: String,
    val routeName: String = "Campus loop",
    val routePosition: String = "",
)

private fun ShuttleStop.toSheetModel(
    allStops: List<ShuttleStop>,
    selectedRoute: CampusRoute?,
    allRoutes: List<CampusRoute>,
): CampusStop {
    val positionLabel = if (selectedRoute != null) {
        val idx = selectedRoute.stopIds.indexOf(id)
        if (idx >= 0) {
            "Stop " + (idx + 1) + " of " + selectedRoute.stopIds.size
        } else {
            val stopIdx = allStops.indexOfFirst { it.id == id }
            val displayOrder = if (order in 1..allStops.size) order else (stopIdx + 1).coerceAtLeast(1)
            "Stop " + displayOrder + " of " + allStops.size
        }
    } else {
        val stopIdx = allStops.indexOfFirst { it.id == id }
        val displayOrder = if (order in 1..allStops.size) order else (stopIdx + 1).coerceAtLeast(1)
        "Stop " + displayOrder + " of " + allStops.size
    }

    val routeNameLabel = if (selectedRoute != null) {
        selectedRoute.name
    } else {
        val serving = allRoutes.filter { id in it.stopIds }
        if (serving.isNotEmpty()) serving.joinToString(" & ") { it.name } else "Unassigned"
    }

    return CampusStop(id = id, name = name, routeName = routeNameLabel, routePosition = positionLabel)
}

data class RouteOptionItem(
    val name: String,
    val id: String?,
)

@Composable
fun StudentMapScreen(
    onNavigateToNotifications: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: CampusMapViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Freshness filtering (5 min window + clock-skew tolerance) is enforced continuously
    // by FirebaseShuttleLocationRepository with periodic expiry rechecks.
    StudentMapContent(
        stops = uiState.filteredStops,
        shuttles = uiState.filteredShuttles,
        routes = uiState.routes,
        selectedRouteId = uiState.selectedRouteId,
        routeGeometries = uiState.filteredGeometries,
        activeAlerts = uiState.activeAlerts,
        selectedStopId = uiState.selectedStopId,
        isUsingFallbackStops = uiState.isUsingFallbackStops,
        isUsingFallbackRoutes = uiState.isUsingFallbackRoutes,
        isLoading = uiState.isLoading,
        errorMessage = uiState.errorMessage,
        shuttleErrorMessage = uiState.shuttleErrorMessage,
        isRetryingShuttles = uiState.isRetryingShuttles,
        onRetryShuttles = viewModel::retryShuttles,
        onRouteChange = viewModel::selectRoute,
        onStopSelected = viewModel::selectStop,
        onStopSheetDismiss = viewModel::dismissStopDetails,
        onSubscribeAlert = viewModel::subscribeToStopAlert,
        onUnsubscribeAlert = viewModel::unsubscribeFromStopAlert,
        onNavigateToNotifications = onNavigateToNotifications,
        onLogout = onLogout,
        modifier = modifier,
    )
}

@Composable
fun StudentMapContent(
    stops: List<ShuttleStop>,
    shuttles: List<ShuttleLocation>,
    routes: List<CampusRoute>,
    selectedRouteId: String?,
    routeGeometries: List<RouteGeometry>,
    selectedStopId: String?,
    isLoading: Boolean,
    errorMessage: String?,
    onRouteChange: (String?) -> Unit,
    onStopSelected: (String) -> Unit,
    onStopSheetDismiss: () -> Unit,
    onNavigateToNotifications: () -> Unit,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    isUsingFallbackStops: Boolean = false,
    isUsingFallbackRoutes: Boolean = false,
    shuttleErrorMessage: String? = null,
    isRetryingShuttles: Boolean = false,
    onRetryShuttles: () -> Unit = {},
    activeAlerts: List<StopAlert> = emptyList(),
    onSubscribeAlert: (stopId: String, stopName: String, thresholdMinutes: Int) -> Unit = { _, _, _ -> },
    onUnsubscribeAlert: (stopId: String) -> Unit = {},
    isMapPreview: Boolean = false,
) {
    var showSignOutDialog by rememberSaveable { mutableStateOf(false) }

    val routeOptions = remember(routes) {
        listOf(RouteOptionItem("All routes", null)) +
            routes.map { RouteOptionItem(it.name, it.id) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // ── 1. Header ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Good morning · v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "UniShuttle",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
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
                        .border(BorderStroke(2.dp, MaterialTheme.colorScheme.outline), CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClick = { showSignOutDialog = true },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = "Sign out",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp),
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
                        .background(UniColors.Sun)
                        .border(BorderStroke(2.dp, MaterialTheme.colorScheme.outline), CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClick = onNavigateToNotifications,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Notifications,
                        contentDescription = "Notifications",
                        tint = UniColors.Ink,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }

        // ── 2. Interactive Route Filter Chips ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            routeOptions.forEach { option ->
                AlertChip(
                    text = option.name,
                    selected = option.id == selectedRouteId,
                    onClick = { onRouteChange(option.id) },
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // ── 3. Map ──
        val isDark = isSystemInDarkTheme()
        val controller = remember { CampusMapController() }
        val density = LocalDensity.current
        var mapReady by remember { mutableStateOf(false) }
        var cameraFittedToStops by remember { mutableStateOf(false) }
        var cameraFittedToLiveShuttle by remember { mutableStateOf(false) }

        LaunchedEffect(onStopSelected) {
            controller.setOnStopClick(onStopSelected)
        }
        LaunchedEffect(stops, selectedStopId) {
            controller.setStops(stops, selectedStopId)
        }
        LaunchedEffect(shuttles) {
            controller.setShuttles(shuttles)
        }
        LaunchedEffect(routeGeometries, routes) {
            if (routeGeometries.isNotEmpty()) {
                controller.setRoutes(routeGeometries, routes)
            } else if (stops.size >= 2) {
                controller.setRoute(
                    stops.map { CampusLatLng(it.latitude, it.longitude) },
                    isFallback = true,
                )
            } else {
                controller.setRoute(emptyList(), isFallback = false)
            }
        }
        // Fit camera once when data is ready. When Firestore stops are unseeded (fallback
        // stops at default campus coordinates) and a live shuttle is streaming elsewhere,
        // auto-center once on the live shuttle so it is immediately visible on screen.
        LaunchedEffect(mapReady, stops, shuttles, isUsingFallbackStops) {
            if (!mapReady) return@LaunchedEffect
            val paddingPx = with(density) { 64.dp.roundToPx() }
            val shuttlePoints = shuttles.map { CampusLatLng(it.latitude, it.longitude) }
            val stopPoints = stops.map { CampusLatLng(it.latitude, it.longitude) }

            if (isUsingFallbackStops && shuttlePoints.isNotEmpty() && !cameraFittedToLiveShuttle) {
                cameraFittedToLiveShuttle = true
                cameraFittedToStops = true
                controller.fitCameraTo(shuttlePoints, paddingPx)
            } else if (!cameraFittedToStops && stopPoints.isNotEmpty()) {
                cameraFittedToStops = true
                if (shuttlePoints.isNotEmpty() && !isUsingFallbackStops) {
                    cameraFittedToLiveShuttle = true
                    controller.fitCameraTo(stopPoints + shuttlePoints, paddingPx)
                } else {
                    controller.fitCameraTo(stopPoints, paddingPx)
                }
            }
        }

        MapFrame(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            if (isMapPreview) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "MapLibre campus map",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                MapLibreCampusMap(
                    controller = controller,
                    styleUri = if (isDark) {
                        MapProviderConfig.DARK_STYLE_URL
                    } else {
                        MapProviderConfig.LIGHT_STYLE_URL
                    },
                    initialCenter = CampusMapDefaults.CampusCenter,
                    initialZoom = CampusMapDefaults.DefaultZoom,
                    modifier = Modifier.fillMaxSize(),
                    onMapReady = { mapReady = true },
                )
            }

            // Loading / error status strip sits at the top of the map frame.
            val status = when {
                stops.isEmpty() && errorMessage != null -> errorMessage
                stops.isEmpty() && isLoading -> "Loading campus…"
                else -> null
            }
            if (status != null) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp),
                )
            } else if (shuttleErrorMessage != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .border(BorderStroke(1.5.dp, MaterialTheme.colorScheme.error), RoundedCornerShape(999.dp))
                        .clickable(
                            enabled = !isRetryingShuttles,
                            role = Role.Button,
                            onClick = onRetryShuttles,
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (isRetryingShuttles) {
                            "Retrying live shuttles…"
                        } else {
                            "⚠ $shuttleErrorMessage · Tap to retry"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (routeGeometries.any { it.isFallback }) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(UniColors.Sun)
                        .border(BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isUsingFallbackStops && shuttles.isNotEmpty()) {
                            "Default stops · Centered on live shuttle · Approx. routes"
                        } else {
                            "Approximate cached route paths · live ETAs may be unavailable"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = UniColors.Ink,
                        textAlign = TextAlign.Center,
                    )
                }
            } else if (isUsingFallbackStops || isUsingFallbackRoutes) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(UniColors.Sun)
                        .border(BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isUsingFallbackStops && shuttles.isNotEmpty()) {
                            "Default stops · Centered on live shuttle"
                        } else {
                            "⚡ Default campus routes & stops"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = UniColors.Ink,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // ── 5. Stop detail sheet ──
        val sheetStop = stops.firstOrNull { it.id == selectedStopId }
        if (sheetStop != null) {
            val activeAlert = activeAlerts.firstOrNull { it.stopId == sheetStop.id }
            val selectedRoute = routes.firstOrNull { it.id == selectedRouteId }
            StopDetailSheet(
                stop = sheetStop.toSheetModel(stops, selectedRoute, routes),
                isAlertArmed = activeAlert != null,
                armedThresholdMinutes = activeAlert?.thresholdMinutes,
                onSubscribeAlert = onSubscribeAlert,
                onUnsubscribeAlert = onUnsubscribeAlert,
                onDismiss = onStopSheetDismiss,
            )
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
}

// ── Light and Dark Previews ──

private val PreviewStops = listOf(
    ShuttleStop(id = "stop_main_gate", name = "Main Gate", latitude = 12.9692, longitude = 79.1559, order = 1),
    ShuttleStop(id = "stop_tech_tower", name = "Technology Tower", latitude = 12.9712, longitude = 79.1594, order = 2),
    ShuttleStop(id = "stop_sjt", name = "Silver Jubilee Tower", latitude = 12.9735, longitude = 79.1635, order = 3),
)

@Preview(name = "StudentMap - Light", showBackground = true, widthDp = 380, heightDp = 820)
@Composable
fun StudentMapPreviewLight() {
    UniShuttleTheme(darkTheme = false) {
        StudentMapContent(
            stops = PreviewStops,
            shuttles = emptyList(),
            routes = CampusMapDefaults.DefaultRoutes,
            selectedRouteId = null,
            routeGeometries = emptyList(),
            selectedStopId = null,
            isLoading = false,
            errorMessage = null,
            onRouteChange = {},
            onStopSelected = {},
            onStopSheetDismiss = {},
            onNavigateToNotifications = {},
            onLogout = {},
            isMapPreview = true,
        )
    }
}

@Preview(name = "StudentMap - Dark", showBackground = true, widthDp = 380, heightDp = 820)
@Composable
fun StudentMapPreviewDark() {
    UniShuttleTheme(darkTheme = true) {
        StudentMapContent(
            stops = PreviewStops,
            shuttles = emptyList(),
            routes = CampusMapDefaults.DefaultRoutes,
            selectedRouteId = null,
            routeGeometries = emptyList(),
            selectedStopId = null,
            isLoading = false,
            errorMessage = null,
            onRouteChange = {},
            onStopSelected = {},
            onStopSheetDismiss = {},
            onNavigateToNotifications = {},
            onLogout = {},
            isMapPreview = true,
        )
    }
}
