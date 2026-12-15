package de.mohrin.babyphone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mohrin.babyphone.R
import de.mohrin.babyphone.baby.BabyState
import de.mohrin.babyphone.pairing.BabyPairingState
import de.mohrin.babyphone.pairing.PairingCode
import de.mohrin.babyphone.pairing.PairingPrompt
import de.mohrin.babyphone.parent.ParentState

// --- baby unit ---

/**
 * The code a new parent unit types once, the paired parent units, "New code" (also lifts a
 * block after too many wrong codes) and "Remove all" (with confirmation).
 */
@Composable
fun BabyPairingCard(pairing: BabyPairingState, onNewCode: () -> Unit, onRemoveAll: () -> Unit) {
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.pair_remove_all_title)) },
            text = { Text(stringResource(R.string.pair_remove_all_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRemove = false
                        onRemoveAll()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusBad, contentColor = Color.White),
                ) { Text(stringResource(R.string.pair_remove_all_yes)) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.baby_stop_confirm_no)) } },
        )
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.pair_baby_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val code = pairing.code
            if (code != null) {
                Text(
                    code.toCharArray().joinToString(" "),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp),
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Text(stringResource(R.string.pair_baby_how), style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(stringResource(R.string.pair_baby_blocked), color = statusText(StatusBad), fontWeight = FontWeight.Bold)
            }
            if (pairing.wrongAttempts > 0 && !pairing.blocked) {
                Text(stringResource(R.string.pair_baby_wrong, pairing.wrongAttempts), color = statusText(StatusWarn), style = MaterialTheme.typography.bodySmall)
            }
            pairing.justPaired?.let {
                Text(stringResource(R.string.pair_baby_just_paired, it), color = statusText(StatusGood), fontWeight = FontWeight.Bold)
            }
            if (pairing.parents.isEmpty()) {
                Text(stringResource(R.string.pair_baby_none), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    stringResource(R.string.pair_baby_paired, pairing.parents.joinToString(", ") { it.name }),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(onClick = onNewCode) { Text(stringResource(R.string.pair_new_code)) }
            if (pairing.parents.isNotEmpty()) {
                TextButton(onClick = { confirmRemove = true }) { Text(stringResource(R.string.pair_remove_all)) }
            }
        }
    }
}

/** Monitoring / standby on the baby unit itself; the parent units can switch it too. */
@Composable
fun BabyStandbyCard(state: BabyState, onMonitor: (Boolean) -> Unit) {
    val by = state.monitoringBy?.takeIf { it != de.mohrin.babyphone.baby.BabyService.BY_BABY }
    if (!state.monitoring) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.standby_baby_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    by?.let { stringResource(R.string.standby_baby_text_by, it) } ?: stringResource(R.string.standby_baby_text),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = { onMonitor(true) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Text(stringResource(R.string.standby_start_here))
                }
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = { onMonitor(false) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.standby_baby_button))
            }
            Text(stringResource(R.string.standby_baby_button_desc), style = MaterialTheme.typography.bodySmall)
        }
    }
}

// --- parent unit ---

/** Asks for the code shown on the baby unit (first connection, wrong code, baby forgot us, ...). */
@Composable
fun ParentPairingContent(state: ParentState, onCode: (String) -> Unit, onStop: () -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    val valid = PairingCode.normalize(code) != null
    val submit = {
        if (valid && !state.pairingInProgress) {
            onCode(code)
            code = ""
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.pair_parent_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        state.pairingUnit?.let { Text(stringResource(R.string.parent_unit, it), style = MaterialTheme.typography.bodyMedium) }
        val (msg, color) = when (state.pairing) {
            PairingPrompt.WRONG_CODE -> stringResource(R.string.pair_parent_wrong) to statusText(StatusBad)
            PairingPrompt.BLOCKED -> stringResource(R.string.pair_parent_blocked) to statusText(StatusBad)
            PairingPrompt.NOT_VERIFIED -> stringResource(R.string.pair_parent_not_verified) to statusText(StatusBad)
            else -> stringResource(R.string.pair_parent_how) to Color.Unspecified
        }
        Text(msg, color = color, fontWeight = if (color == Color.Unspecified) FontWeight.Normal else FontWeight.Bold)
        OutlinedTextField(
            value = code,
            onValueChange = { code = PairingCode.filterInput(it) },
            label = { Text(stringResource(R.string.pair_parent_field)) },
            singleLine = true,
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 28.sp, letterSpacing = 6.sp),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = submit,
            enabled = valid && !state.pairingInProgress,
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text(stringResource(if (state.pairingInProgress) R.string.pair_parent_busy else R.string.pair_parent_connect)) }
        Text(stringResource(R.string.pair_parent_once), style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.back)) }
    }
}

/** The baby unit is on standby: nothing is monitored; one tap starts monitoring. */
@Composable
fun ParentStandbyCard(state: ParentState, onStart: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.standby_parent_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                state.standbyBy?.let { stringResource(R.string.standby_parent_text_by, it) } ?: stringResource(R.string.standby_parent_text),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (state.connectedForMs < 0) {
                Text(stringResource(R.string.standby_parent_unreachable), color = statusText(StatusWarn), style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = onStart,
                enabled = state.connectedForMs >= 0 && state.monitorPending != true && state.babyStandbyControl,
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) {
                Text(stringResource(if (state.monitorPending == true) R.string.standby_parent_starting else R.string.standby_parent_start))
            }
        }
    }
}

/** "Put baby unit on standby" (with confirmation: monitoring really stops). */
@Composable
fun ParentStandbyButton(state: ParentState, onStandby: () -> Unit) {
    if (!state.babyStandbyControl || state.connectedForMs < 0) return
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.standby_confirm_title)) },
            text = { Text(stringResource(R.string.standby_confirm_text)) },
            confirmButton = {
                Button(onClick = {
                    confirm = false
                    onStandby()
                }) { Text(stringResource(R.string.standby_confirm_yes)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.baby_stop_confirm_no)) } },
        )
    }
    OutlinedButton(
        onClick = { confirm = true },
        enabled = state.monitorPending != false,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.standby_parent_button)) }
}
