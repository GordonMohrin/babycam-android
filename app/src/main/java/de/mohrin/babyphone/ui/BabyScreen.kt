package de.mohrin.babyphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.mohrin.babyphone.R
import de.mohrin.babyphone.light.BrightnessSummaries
import de.mohrin.babyphone.baby.BabyState
import de.mohrin.babyphone.baby.NobodyListeningWatch
import de.mohrin.babyphone.parent.formatDuration
import de.mohrin.babyphone.protocol.DeviceHealth

@Composable
fun BabyScreen(
    state: BabyState,
    permissionProblem: Boolean,
    /** Start; true = on standby (a parent unit starts monitoring). */
    onStart: (Boolean) -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onDiagnostics: () -> Unit,
    onBeepChange: (Boolean) -> Unit,
    onMinutesChange: (Int) -> Unit,
    /** The notification's Stop action opened the app: ask for confirmation right away. */
    confirmStopRequested: Boolean = false,
    onConfirmStopShown: () -> Unit = {},
    /** Camera chip tapped (camera id). */
    onSelectCamera: (String) -> Unit = {},
    pairing: de.mohrin.babyphone.pairing.BabyPairingState = de.mohrin.babyphone.pairing.BabyPairingState(),
    onNewCode: () -> Unit = {},
    onRemovePairings: () -> Unit = {},
    onMonitor: (Boolean) -> Unit = {},
) {
    // Stop is never a single tap (a toddler, a pocket, a partner): it ends the parent units'
    // monitoring without alarm, so it always needs this confirmation.
    var confirmStop by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(confirmStopRequested) {
        if (confirmStopRequested) {
            if (state.running) confirmStop = true
            onConfirmStopShown()
        }
    }
    if (confirmStop && state.running) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(R.string.baby_stop_confirm_title)) },
            text = { Text(stringResource(R.string.baby_stop_confirm_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmStop = false
                        onStop()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusBad, contentColor = Color.White),
                ) { Text(stringResource(R.string.baby_stop_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.baby_stop_confirm_no)) }
            },
        )
    }
    // Dark screen: black cover; camera, microphone and service run on. Leaves when monitoring ends.
    var darkScreen by rememberSaveable { mutableStateOf(false) }
    if (darkScreen && state.running) {
        DarkScreen(onLeave = { darkScreen = false })
        return
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.role_baby), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

            if (!state.running) {
                Text(stringResource(R.string.baby_off), style = MaterialTheme.typography.titleMedium)
                if (permissionProblem) {
                    Text(stringResource(R.string.permissions_needed), color = statusText(StatusBad))
                    OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.open_settings)) }
                }
                state.error?.let { Text(stringResource(R.string.error_text, it), color = statusText(StatusBad)) }
                Button(onClick = { onStart(false) }, modifier = Modifier.fillMaxWidth().height(64.dp)) {
                    Text(stringResource(R.string.baby_start))
                }
                OutlinedButton(onClick = { onStart(true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.baby_start_standby))
                }
                Text(stringResource(R.string.baby_start_standby_desc), style = MaterialTheme.typography.bodySmall)
                BatteryOptimisationCard()
                OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
                OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                return@Column
            }

            // 1. Who listens now: the one thing to see from across the room.
            ListenersCard(state)
            if (state.audioFailed) {
                Card(colors = CardDefaults.cardColors(containerColor = StatusBad, contentColor = Color.White)) {
                    Text(
                        stringResource(R.string.baby_mic_failed),
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (state.parentsFallback > 0) {
                Text(stringResource(R.string.baby_fallback, state.parentsFallback), color = statusText(StatusWarn), fontWeight = FontWeight.Bold)
            }
            state.error?.let { Text(stringResource(R.string.error_text, it), color = statusText(StatusBad)) }
            if (state.synthetic) Text(stringResource(R.string.baby_synthetic), color = statusText(StatusWarn))
            if (state.silentHints) Text(stringResource(R.string.baby_silent_hints), color = statusText(StatusWarn))

            // 2. Is the phone safe to leave: charging, screen may go off.
            if (state.battery.percent >= 0) {
                val charging = stringResource(if (state.battery.charging) R.string.baby_status_charging else R.string.baby_status_not_charging)
                Text(
                    stringResource(R.string.baby_battery_line, state.battery.percent, charging),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (!state.battery.charging) statusText(StatusWarn) else Color.Unspecified,
                )
            }
            Text(stringResource(R.string.baby_screen_off_hint), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { darkScreen = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.dark_screen_button))
            }
            Text(stringResource(R.string.dark_screen_desc), style = MaterialTheme.typography.bodySmall)
            BatteryOptimisationCard()

            // 3. Monitoring / standby.
            BabyStandbyCard(state, onMonitor)

            // 4. Setting up: what the camera sees, and which camera it is.
            if (state.monitoring) {
                BabyPreviewCard(state)
                BabyCameraCard(state, onSelectCamera)
            }

            // 5. A new parent unit: the code (used rarely, after the setup).
            BabyPairingCard(pairing, onNewCode, onRemovePairings)

            // 6. How parent units find this phone, and what the phone uses.
            Text(stringResource(R.string.section_connection), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.baby_address), style = MaterialTheme.typography.bodyMedium)
            if (state.addresses.isEmpty()) {
                Text(stringResource(R.string.baby_no_address), color = statusText(StatusBad))
            } else {
                state.addresses.forEach {
                    Text("$it:${state.port}", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Monospace)
                }
            }
            state.nsdName?.let { Text(stringResource(R.string.baby_network_name, it)) }
            state.nsdError?.takeIf { state.nsdName == null }?.let {
                Text(stringResource(R.string.baby_nsd_error, it), color = statusText(StatusWarn))
            }
            if (!state.listening) Text(stringResource(R.string.baby_starting))

            Text(stringResource(R.string.baby_source, state.camera, state.audioSource), style = MaterialTheme.typography.bodySmall)
            when (state.cameraHealth) {
                DeviceHealth.OFF -> Text(stringResource(R.string.baby_camera_off), style = MaterialTheme.typography.bodySmall)
                DeviceHealth.FAILED -> Text(stringResource(R.string.baby_camera_failed), color = statusText(StatusWarn))
                else -> Unit
            }
            state.light?.let { light ->
                // Brightness is set on the parent units (shared; the last change wins).
                val text = if (!light.control) stringResource(R.string.baby_brightness_not_adjustable)
                else brightnessText(BrightnessSummaries.summarize(light.level, true, light, 1.0, state.cameraHealth == DeviceHealth.OFF))
                Text(
                    state.lightSetBy?.let { stringResource(R.string.baby_brightness_by, text, it) }
                        ?: stringResource(R.string.baby_brightness, text),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (light.lowLight) statusText(StatusWarn) else Color.Unspecified,
                )
            }

            // 7. The "nobody listens" hint, then Stop last and apart.
            NobodySettings(state, onBeepChange, onMinutesChange)

            Button(
                onClick = { confirmStop = true },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = StatusBad, contentColor = Color.White),
            ) { Text(stringResource(R.string.stop)) }
            OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
        }
    }
}

/** Who is listening; "Nobody is listening" becomes a big red card after the configured time. */
@Composable
private fun ListenersCard(state: BabyState) {
    if (state.nobodyAlert) {
        Column(
            Modifier.fillMaxWidth().background(StatusBad, MaterialTheme.shapes.medium).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.baby_nobody), color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.baby_nobody_long, formatDuration(state.nobodyForMs)), color = Color.White)
        }
        return
    }
    if (state.parentsConnected == 0) {
        Text(stringResource(R.string.baby_nobody), style = MaterialTheme.typography.titleLarge, color = statusText(StatusWarn), fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.baby_waiting))
        return
    }
    Text(
        pluralStringResource(R.plurals.baby_parents_count, state.parentsConnected, state.parentsConnected),
        style = MaterialTheme.typography.titleLarge,
        color = if (state.parentsStreaming > 0) StatusGood else Color.Unspecified,
        fontWeight = FontWeight.Bold,
    )
    Text(
        stringResource(R.string.baby_parents, state.parentsConnected, state.parentsStreaming),
        style = MaterialTheme.typography.bodySmall,
    )
    state.parentNames.forEach { Text("• $it") }
}

@Composable
private fun NobodySettings(state: BabyState, onBeepChange: (Boolean) -> Unit, onMinutesChange: (Int) -> Unit) {
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.baby_beep_setting), Modifier.weight(1f).padding(end = 8.dp))
                Switch(checked = state.beepEnabled, onCheckedChange = onBeepChange)
            }
            // Label on its own line: next to it, four chips do not fit and "10 min" wrapped.
            Text(stringResource(R.string.baby_nobody_after), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NobodyListeningWatch.THRESHOLD_CHOICES_MIN.forEach { m ->
                    FilterChip(
                        selected = state.nobodyMinutes == m,
                        onClick = { onMinutesChange(m) },
                        label = { Text(stringResource(R.string.baby_minutes, m), maxLines = 1, softWrap = false) },
                    )
                }
            }
        }
    }
}
