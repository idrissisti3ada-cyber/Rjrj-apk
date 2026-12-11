package com.example.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdsClick
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.ScreenCoord
import com.example.ui.MainUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TeamCodeScreen(
    uiState: MainUiState,
    onToggleEnabled: () -> Unit,
    onToggleWaiting: () -> Unit,
    onToggleOcrWatcher: () -> Unit,
    onPickCoord: (Int) -> Unit,
    onUpdateCoord: (slot: Int, coord: ScreenCoord?) -> Unit,
    onSetTapDelay: (Long) -> Unit,
    onTestTapSequence: () -> Unit,
    onPickRegion: () -> Unit,
    onClearRegion: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val tc = uiState.preferences.teamCodeConfig
    val teamAccent = Color(0xFFA855F7)

    var x1Text by remember { mutableStateOf(tc.coord1?.x?.toInt()?.toString() ?: "") }
    var y1Text by remember { mutableStateOf(tc.coord1?.y?.toInt()?.toString() ?: "") }
    var x2Text by remember { mutableStateOf(tc.coord2?.x?.toInt()?.toString() ?: "") }
    var y2Text by remember { mutableStateOf(tc.coord2?.y?.toInt()?.toString() ?: "") }

    LaunchedEffect(tc.coord1) {
        x1Text = tc.coord1?.x?.toInt()?.toString() ?: ""
        y1Text = tc.coord1?.y?.toInt()?.toString() ?: ""
    }
    LaunchedEffect(tc.coord2) {
        x2Text = tc.coord2?.x?.toInt()?.toString() ?: ""
        y2Text = tc.coord2?.y?.toInt()?.toString() ?: ""
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Hero Toggle Card
            item {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        width = if (tc.enabled) 1.5.dp else 1.dp,
                        color = if (tc.enabled) teamAccent.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
                    ),
                    tonalElevation = 2.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(teamAccent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AdsClick,
                                    contentDescription = null,
                                    tint = teamAccent,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.nav_teamcode),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.teamcode_tagline),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = tc.enabled,
                                onCheckedChange = { onToggleEnabled() },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("switch_teamcode_enabled")
                            )
                        }

                        if (tc.enabled) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onToggleWaiting,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("teamcode_wait_toggle")
                                ) {
                                    Text(if (tc.waitingActive) "Waiting: ON" else "Wait Screen Text")
                                }
                                FilledTonalButton(
                                    onClick = onToggleOcrWatcher,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("teamcode_ocr_toggle")
                                ) {
                                    Text(if (tc.continuousOcrActive) "OCR Watch: ON" else "OCR Watch: OFF")
                                }
                            }
                        }
                    }
                }
            }

            // Saved Tap Coordinates #1 & #2
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.TouchApp,
                                contentDescription = null,
                                tint = teamAccent
                            )
                            Text(
                                text = "Saved Tap Coordinates (1st & 2nd Click)",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }

                        // Coordinate #1
                        CoordSlotEditor(
                            slotNumber = 1,
                            current = tc.coord1,
                            xText = x1Text,
                            yText = y1Text,
                            onXChange = { x1Text = it },
                            onYChange = { y1Text = it },
                            onPickFromScreen = { onPickCoord(1) },
                            onSaveManual = {
                                val x = x1Text.toFloatOrNull()
                                val y = y1Text.toFloatOrNull()
                                if (x != null && y != null && x >= 0f && y >= 0f) {
                                    onUpdateCoord(1, ScreenCoord(x, y))
                                    Toast.makeText(context, "Saved Click #1", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onClear = { onUpdateCoord(1, null) }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // Coordinate #2
                        CoordSlotEditor(
                            slotNumber = 2,
                            current = tc.coord2,
                            xText = x2Text,
                            yText = y2Text,
                            onXChange = { x2Text = it },
                            onYChange = { y2Text = it },
                            onPickFromScreen = { onPickCoord(2) },
                            onSaveManual = {
                                val x = x2Text.toFloatOrNull()
                                val y = y2Text.toFloatOrNull()
                                if (x != null && y != null && x >= 0f && y >= 0f) {
                                    onUpdateCoord(2, ScreenCoord(x, y))
                                    Toast.makeText(context, "Saved Click #2", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onClear = { onUpdateCoord(2, null) }
                        )

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Text(
                            text = "Delay Between Click #1 and Click #2: ${tc.tapDelayMs}ms",
                            style = MaterialTheme.typography.labelLarge
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(60L, 120L, 250L, 500L).forEach { ms ->
                                FilterChip(
                                    selected = tc.tapDelayMs == ms,
                                    onClick = { onSetTapDelay(ms) },
                                    label = { Text("${ms}ms") }
                                )
                            }
                        }

                        Button(
                            onClick = {
                                if (tc.coord1 == null) {
                                    Toast.makeText(context, "Pick Click #1 first", Toast.LENGTH_SHORT).show()
                                } else {
                                    onTestTapSequence()
                                }
                            },
                            enabled = tc.coord1 != null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("test_teamcode_taps_button")
                        ) {
                            Text("Test Saved Taps Now")
                        }
                    }
                }
            }

            // TeamCode Watch Area (ROI)
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CropFree,
                                contentDescription = null,
                                tint = teamAccent
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "TeamCode Watch Area",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                val r = tc.watchRegion
                                Text(
                                    text = if (r == null) {
                                        "Full Screen (Triple-tap TC bubble to draw box)"
                                    } else {
                                        "Area saved: ${(r.left * 100).toInt()}%,${(r.top * 100).toInt()}% → ${(r.right * 100).toInt()}%,${(r.bottom * 100).toInt()}%"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onPickRegion,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pick_teamcode_region_button")
                            ) {
                                Text("Select Area (Triple-tap)")
                            }
                            if (tc.watchRegion != null) {
                                OutlinedButton(onClick = onClearRegion) {
                                    Text("Full Screen")
                                }
                            }
                        }
                    }
                }
            }

            // TeamCode Gesture Guide
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DocumentScanner,
                            contentDescription = null,
                            tint = teamAccent
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Floating \"TC\" Button Controls",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "• Single-Tap: Wait on screen for a 7-digit code → auto-tap Coord #1 & #2.\n" +
                                    "• Double-Tap #1: Pick & save Click #1 coordinate.\n" +
                                    "• Double-Tap #2: Pick & save Click #2 coordinate.\n" +
                                    "• Triple-Tap: Choose specific screen Watch Area.\n" +
                                    "• Long-Press: Toggle OCR Watcher for 7-digit codes (automatically strips up to 8 middle dots like 123........4567 and taps coordinates).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun CoordSlotEditor(
    slotNumber: Int,
    current: ScreenCoord?,
    xText: String,
    yText: String,
    onXChange: (String) -> Unit,
    onYChange: (String) -> Unit,
    onPickFromScreen: () -> Unit,
    onSaveManual: () -> Unit,
    onClear: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (current != null) {
                    "Click #$slotNumber: (${current.x.toInt()}, ${current.y.toInt()})"
                } else {
                    "Click #$slotNumber: Not set"
                },
                style = MaterialTheme.typography.labelLarge
            )
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Text(
                    text = if (current != null) "Saved" else "Empty",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = xText,
                onValueChange = { if (it.all(Char::isDigit)) onXChange(it) },
                label = { Text("X") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = yText,
                onValueChange = { if (it.all(Char::isDigit)) onYChange(it) },
                label = { Text("Y") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(onClick = onSaveManual) {
                Text("Set")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPickFromScreen,
                modifier = Modifier
                    .weight(1f)
                    .testTag("pick_teamcode_coord_$slotNumber")
            ) {
                Text("Pick #$slotNumber on Screen")
            }
            if (current != null) {
                OutlinedButton(onClick = onClear) {
                    Text("Clear")
                }
            }
        }
    }
}
