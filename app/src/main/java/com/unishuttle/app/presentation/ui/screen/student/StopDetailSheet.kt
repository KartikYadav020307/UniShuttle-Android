package com.unishuttle.app.presentation.ui.screen.student

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.unishuttle.app.presentation.ui.component.AlertChip
import com.unishuttle.app.presentation.ui.component.EtaBadge
import com.unishuttle.app.presentation.ui.component.UniBottomSheet
import com.unishuttle.app.presentation.ui.component.UniButton
import com.unishuttle.app.presentation.ui.component.UniButtonVariant
import com.unishuttle.app.presentation.ui.theme.UniColors
import com.unishuttle.app.presentation.ui.theme.UniShuttleTheme

private val AlertThresholds = listOf(10, 5, 2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopDetailSheet(
    stop: CampusStop,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isAlertArmed: Boolean = false,
    armedThresholdMinutes: Int? = null,
    onSubscribeAlert: (stopId: String, stopName: String, thresholdMinutes: Int) -> Unit = { _, _, _ -> },
    onUnsubscribeAlert: (stopId: String) -> Unit = {},
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = Color.Transparent,
        scrimColor = UniColors.Ink.copy(alpha = 0.35f),
        dragHandle = null,
    ) {
        UniBottomSheet {
            StopDetailSheetContent(
                stop = stop,
                isAlertArmed = isAlertArmed,
                armedThresholdMinutes = armedThresholdMinutes,
                onSubscribeAlert = onSubscribeAlert,
                onUnsubscribeAlert = onUnsubscribeAlert,
            )
        }
    }
}

@Composable
private fun StopDetailSheetContent(
    stop: CampusStop,
    isAlertArmed: Boolean,
    armedThresholdMinutes: Int?,
    onSubscribeAlert: (stopId: String, stopName: String, thresholdMinutes: Int) -> Unit,
    onUnsubscribeAlert: (stopId: String) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var selectedThreshold by rememberSaveable(stop.id, armedThresholdMinutes) {
        mutableStateOf(armedThresholdMinutes ?: AlertThresholds.last())
    }
    val isArmedAtCurrentThreshold = isAlertArmed && selectedThreshold == armedThresholdMinutes

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stop.name,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = stop.routePosition + " · " + stop.routeName,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        if (isAlertArmed && armedThresholdMinutes != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EtaBadge(
                    text = "Alert armed (" + armedThresholdMinutes + "m)",
                    containerColor = UniColors.Sun,
                    showIcon = true,
                )
            }
        }
        Text(
            text = "Alert me before arrival",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AlertThresholds.forEach { minutes ->
                AlertChip(
                    text = "$minutes min",
                    selected = minutes == selectedThreshold,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedThreshold = minutes
                    },
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        UniButton(
            text = when {
                isArmedAtCurrentThreshold -> "Cancel alert (" + armedThresholdMinutes + " min)"
                isAlertArmed -> "Update alert to " + selectedThreshold + " min"
                else -> "Alert me at " + selectedThreshold + " min"
            },
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                if (isArmedAtCurrentThreshold) onUnsubscribeAlert(stop.id)
                else onSubscribeAlert(stop.id, stop.name, selectedThreshold)
            },
            variant = if (isArmedAtCurrentThreshold) UniButtonVariant.Secondary else UniButtonVariant.Primary,
        )
        Spacer(modifier = Modifier.height(16.dp))
    }
}

private val PreviewStop = CampusStop(id = "stop_main_gate", name = "Main Gate")

@Preview(name = "StopDetailSheet - Light", showBackground = true, widthDp = 380, heightDp = 400)
@Composable
fun StopDetailSheetPreviewLight() {
    UniShuttleTheme(darkTheme = false) {
        UniBottomSheet {
            StopDetailSheetContent(PreviewStop, false, null, { _, _, _ -> }, {})
        }
    }
}

@Preview(name = "StopDetailSheet - Dark", showBackground = true, widthDp = 380, heightDp = 400)
@Composable
fun StopDetailSheetPreviewDark() {
    UniShuttleTheme(darkTheme = true) {
        UniBottomSheet {
            StopDetailSheetContent(PreviewStop, true, 5, { _, _, _ -> }, {})
        }
    }
}
