package de.mohrin.babyphone.ui

import android.content.ComponentName
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioManager
import android.os.IBinder
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.compose.BackHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.mohrin.babyphone.R
import de.mohrin.babyphone.light.Brightness
import de.mohrin.babyphone.light.BrightnessSummaries
import de.mohrin.babyphone.light.BrightnessSummary
import de.mohrin.babyphone.light.DisplayBoost
import de.mohrin.babyphone.lookback.LookbackView
import de.mohrin.babyphone.net.NsdBrowser
import de.mohrin.babyphone.parent.AlarmState
import de.mohrin.babyphone.parent.BabyWarning
import de.mohrin.babyphone.protocol.DeviceHealth
import de.mohrin.babyphone.parent.OutageCause
import de.mohrin.babyphone.parent.ParentService
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.parent.ParentTexts
import de.mohrin.babyphone.parent.SupervisionLevel
import de.mohrin.babyphone.parent.VolumeCheck
import de.mohrin.babyphone.parent.VolumeStatus
import de.mohrin.babyphone.parent.VideoZoom
import de.mohrin.babyphone.parent.AppVolume
import de.mohrin.babyphone.parent.MotionUiState
import de.mohrin.babyphone.parent.ParentMotion
import de.mohrin.babyphone.motion.MotionArea
import de.mohrin.babyphone.motion.MotionSettings
import de.mohrin.babyphone.parent.formatDuration
import de.mohrin.babyphone.parent.levelMeterFraction
import de.mohrin.babyphone.protocol.Protocol
import org.webrtc.BoostGlDrawer
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.util.Locale

@Composable
fun ParentScreen(
    state: ParentState,
    initialHost: String,
    onConnect: (host: String, port: Int, name: String) -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onAudioOnlyChange: (Boolean) -> Unit,
    onDiagnostics: () -> Unit,
    onBrightnessChange: (Int) -> Unit = {},
    onCameraSwitch: () -> Unit = {},
    onPairCode: (String) -> Unit = {},
    onMonitor: (Boolean) -> Unit = {},
) {
    val actions = ParentActions(onStop, onAudioOnlyChange, onDiagnostics, onBrightnessChange, onCameraSwitch, onMonitor)
    // Fullscreen picture: kept across rotation, ended by Back, the button or the end of the session.
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    if (!state.running) fullscreen = false
    BackHandler(enabled = fullscreen) { fullscreen = false }
    HideSystemBars(fullscreen)
    Surface(Modifier.fillMaxSize()) {
        if (state.running && state.pairing != de.mohrin.babyphone.pairing.PairingPrompt.NONE) {
            // Not paired yet (or again): only the code entry, no alarm, no picture.
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ParentPairingContent(state, onPairCode, onStop)
                OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
            }
        } else if (state.running && state.babyStandby) {
            // Standby: nothing is monitored on purpose; one tap starts monitoring.
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.role_parent), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.parent_unit, state.unitName.ifBlank { "${state.host}:${state.port}" }),
                    style = MaterialTheme.typography.bodyMedium,
                )
                ParentStandbyCard(state) { onMonitor(true) }
                BabyStatusLine(state)
                Text(stringResource(R.string.standby_parent_leave), style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = onStop,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) { Text(stringResource(R.string.standby_parent_disconnect)) }
                OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
            }
        } else if (state.running) {
            RunningLayout(state, actions, fullscreen) { fullscreen = it }
        } else {
            Column(
                Modifier
                    .safeDrawingPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.role_parent), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (state.stoppedByBaby) BabyStoppedCard(state.babyStoppedAtWallMs)
                PickUnitContent(state, initialHost, onConnect, onBack)
                OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
            }
        }
    }
}

/**
 * Running parent unit. Portrait: status card, video (at most about half the height), controls.
 * Landscape: the video over the whole width (taller than the screen), controls below, scrolling;
 * a status strip above it stays in view while something is not fine. Fullscreen: only the picture
 * (fitted), the alarm banner and that status strip. The red alarm banner spans the full width
 * above everything.
 */
private class ParentActions(
    val onStop: () -> Unit,
    val onAudioOnlyChange: (Boolean) -> Unit,
    val onDiagnostics: () -> Unit,
    val onBrightnessChange: (Int) -> Unit,
    val onCameraSwitch: () -> Unit,
    val onMonitor: (Boolean) -> Unit,
)

@Composable
private fun RunningLayout(
    state: ParentState,
    actions: ParentActions,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
) {
    val service = rememberBoundParentService()
    val egl = service?.eglContext?.collectAsStateWithLifecycle()?.value
    val lookback = rememberLookbackView(service)
    val motion by ParentMotion.ui.collectAsStateWithLifecycle()
    // Area editor and night view: kept across rotation, ended with the session.
    var editor by rememberSaveable { mutableStateOf(false) }
    var night by rememberSaveable { mutableStateOf(false) }
    if (!state.running) editor = false
    // Kept here, so the page is where it was after the area editor closes.
    val scroll = rememberScrollState()
    NightViewEnds(state, motion, night) { night = false }
    if (editor) {
        BackHandler { editor = false }
        val video: (@Composable (Modifier) -> Unit)? = if (service != null && egl != null) {
            { m -> Box(m) { key(service, egl) { RemoteVideo(service, egl, applyZoom = false) } } }
        } else null
        MotionAreaEditor(
            initial = motion.status.area,
            videoWidth = state.frameWidth,
            videoHeight = state.frameHeight,
            video = video,
            onDone = { a ->
                editor = false
                val s = motion.status
                service?.setMotionSettings(MotionSettings(s.enabled, s.sensitivity, if (a.isWhole) null else a))
            },
            onCancel = { editor = false },
        )
        return
    }
    val motionActions = MotionActions(onChooseArea = { editor = true }, onNightView = { night = true })
    Box(Modifier.fillMaxSize()) {
        RunningContent(state, actions, fullscreen, onFullscreen, service, egl, lookback, motion, motionActions, scroll)
        if (night) {
            BackHandler { night = false }
            NightView(motion.status, state.frameWidth, state.frameHeight) { night = false }
        }
    }
}

/** Callbacks of the motion block. */
private class MotionActions(val onChooseArea: () -> Unit, val onNightView: () -> Unit)

/**
 * Night view ends on anything the parent must see: alarm, warning, baby warnings, a motion event,
 * the "paused" notice, switching the alert off, the end of the session, leaving the app.
 */
@Composable
private fun NightViewEnds(state: ParentState, motion: MotionUiState, night: Boolean, end: () -> Unit) {
    if (!night) return
    val mustEnd = !state.running || state.alarm != AlarmState.OFF || state.level != SupervisionLevel.OK ||
        state.babyWarnings.isNotEmpty() || !motion.status.enabled || motion.pausedNotice
    val eventId = motion.status.lastEvent?.id
    val startEvent = remember { eventId }
    LaunchedEffect(mustEnd, eventId) {
        if (mustEnd || eventId != startEvent) end()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) end() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun RunningContent(
    state: ParentState,
    actions: ParentActions,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
    service: ParentService?,
    egl: EglBase.Context?,
    lookback: LookbackView?,
    motion: MotionUiState,
    motionActions: MotionActions,
    scroll: androidx.compose.foundation.ScrollState,
) {
    if (fullscreen) {
        // Only the picture (whole picture, fitted), the alarm banner and - if not all is well - the status.
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            AlarmBanner(state)
            MotionBanner(motion, state, service)
            StatusStrip(state)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                VideoBox(state, service, egl, lookback, Modifier.fillMaxSize(), fullscreen = true, motion = motion) { onFullscreen(false) }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        AlarmBanner(state)
        MotionBanner(motion, state, service)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val landscape = maxWidth > maxHeight
            if (landscape) Column(Modifier.fillMaxSize()) {
                // The status card is below the picture here: this strip keeps a warning in view.
                StatusStrip(state)
                // Landscape: the picture takes the whole width (taller than the screen), everything
                // else follows below; scrolling shows the rest of the picture and the controls.
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VideoBox(
                        state, service, egl, lookback,
                        Modifier.fillMaxWidth().aspectRatio(videoAspect(state.frameWidth, state.frameHeight)),
                        motion = motion,
                    ) { onFullscreen(true) }
                    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LookbackControls(state, lookback, service)
                        InfoPanel(state, actions, service, motion = motion, motionActions = motionActions)
                    }
                }
            } else {
                val videoHeight = minOf(maxWidth * 0.75f, maxHeight * 0.55f)
                Column(
                    Modifier.fillMaxSize().verticalScroll(scroll).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusCard(state)
                    VideoBox(state, service, egl, lookback, Modifier.fillMaxWidth().height(videoHeight), motion = motion) { onFullscreen(true) }
                    LookbackControls(state, lookback, service)
                    InfoPanel(state, actions, service, withStatus = false, motion = motion, motionActions = motionActions)
                }
            }
        }
    }
}

/** Hides status and navigation bars while [hidden] (a swipe from the edge shows them briefly). */
@Composable
private fun HideSystemBars(hidden: Boolean) {
    val view = LocalView.current
    DisposableEffect(hidden, view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (hidden && controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { if (hidden) controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Fullscreen and landscape: a full-width strip with the status title, only when something is not
 * fine (emergency channel, warning, alarm, also the media volume off). Above the picture, so it
 * never covers the picture's own hints.
 */
@Composable
private fun StatusStrip(state: ParentState) {
    // While the alarm sounds (or is muted) the red alarm banner above already says it all.
    if (state.alarm != AlarmState.OFF) return
    val emergency = state.fallbackActive && state.level != SupervisionLevel.ALARM
    if (state.level == SupervisionLevel.OK && !emergency) return
    val bad = state.level == SupervisionLevel.ALARM
    val textColor = if (bad) Color.White else Color.Black
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (bad) StatusBad else StatusWarn)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            if (emergency) stringResource(R.string.status_emergency)
            else stringResource(ParentTexts.statusTitle(state.level, state.cause, state.silenceMs)),
            color = textColor,
            fontWeight = FontWeight.Bold,
        )
        // The headline alone can be vague ("Problem - checking..."): the reason in one line below.
        val reason = when {
            emergency -> R.string.cause_emergency_audio
            state.cause != OutageCause.NONE -> ParentTexts.causeText(state.cause)
            else -> null
        }
        if (reason != null) {
            Text(stringResource(reason), color = textColor, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Everything below the picture, in groups (docs/UX.md): first what needs attention (status, warnings),
 * then what is changed at night (sound & picture, motion alert), then the baby unit, then the
 * rarely used (technical details, collapsed) and, last and apart, Stop (with confirmation).
 */
@Composable
private fun InfoPanel(
    state: ParentState,
    actions: ParentActions,
    service: ParentService?,
    withStatus: Boolean = true,
    motion: MotionUiState,
    motionActions: MotionActions,
) {
    // 1. Attention: right under the status, never buried between settings.
    if (withStatus) StatusCard(state)
    BabyWarnings(state)
    VolumeWarnings(state)
    state.lastError?.takeIf { state.level != SupervisionLevel.OK }?.let {
        Text(stringResource(R.string.error_text, it), style = MaterialTheme.typography.bodySmall)
    }
    val pictureControls = !(state.audioOnly && state.babyVideoControl != false)

    // 2. What I hear and see: used every night.
    SectionCard(stringResource(R.string.section_sound_picture)) {
        AppVolumeControl(state) { service?.setAppVolume(it) }
        if (pictureControls) BrightnessControl(state, actions.onBrightnessChange)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.audio_only), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.audio_only_desc), style = MaterialTheme.typography.bodySmall)
                if (state.audioOnly && state.babyVideoControl == false) {
                    Text(
                        stringResource(R.string.audio_only_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = statusText(StatusWarn),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Switch(checked = state.audioOnly, onCheckedChange = actions.onAudioOnlyChange)
        }
    }

    // 3. Motion alert with its night view (also while the picture is off: it says "paused").
    SectionCard(null) {
        MotionControl(motion, service, motionActions.onChooseArea, motionActions.onNightView)
    }

    // 4. The baby unit: which one, its battery, its camera, standby.
    SectionCard(stringResource(R.string.role_baby)) {
        Text(
            stringResource(R.string.parent_unit, state.unitName.ifBlank { "${state.host}:${state.port}" }),
            style = MaterialTheme.typography.bodyMedium,
        )
        BabyStatusLine(state)
        if (pictureControls) ParentCameraControl(state, actions.onCameraSwitch)
        ParentStandbyButton(state) { actions.onMonitor(false) }
    }

    // 5. Rarely needed, collapsed.
    TechnicalSection(state, actions.onDiagnostics)

    // 6. Last and apart from everything else; asks before it ends the monitoring.
    StopButton(actions.onStop)
}

/** A titled group of controls (title null: the group brings its own heading). */
@Composable
private fun SectionCard(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold)
            }
            content()
        }
    }
}

/** Picture and connection numbers and the diagnostics screen: collapsed until asked for. */
@Composable
private fun TechnicalSection(state: ParentState, onDiagnostics: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.section_technical),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(if (open) "\u25B4" else "\u25BE", style = MaterialTheme.typography.titleMedium)
            }
            if (open) {
                Column(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DiagnosticsRow(state)
                    OutlinedButton(onClick = onDiagnostics) { Text(stringResource(R.string.diagnostics)) }
                }
            }
        }
    }
}

/** Ends the monitoring: never a single tap (a pocket, a sleepy tap at night), it asks first. */
@Composable
private fun StopButton(onStop: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.parent_stop_confirm_title)) },
            text = { Text(stringResource(R.string.parent_stop_confirm_text)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        onStop()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = StatusBad, contentColor = Color.White),
                ) { Text(stringResource(R.string.parent_stop_confirm_yes)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.baby_stop_confirm_no)) } },
        )
    }
    Button(
        onClick = { confirm = true },
        modifier = Modifier.fillMaxWidth().height(56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = StatusBad, contentColor = Color.White),
    ) { Text(stringResource(R.string.stop), fontWeight = FontWeight.ExtraBold) }
}

/**
 * The ONE brightness slider (0 = Auto … 10) with an "Auto" reset and a short text of what is in
 * effect (camera EV, low-light mode with its lower frame rate, display gain). See light/Brightness.kt.
 */
@Composable
private fun BrightnessControl(state: ParentState, onChange: (Int) -> Unit) {
    // Local position while dragging; follows the service (and other parent units) otherwise.
    var pos by remember(state.brightness) { mutableIntStateOf(state.brightness) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brightness_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { pos = 0; onChange(0) }, enabled = pos != 0) {
                Text(stringResource(R.string.brightness_auto_button))
            }
        }
        Slider(
            value = pos.toFloat(),
            onValueChange = { v ->
                val i = Brightness.clampSlider(Math.round(v))
                if (i != pos) {
                    pos = i
                    onChange(i)
                }
            },
            valueRange = 0f..Brightness.SLIDER_MAX.toFloat(),
            steps = Brightness.SLIDER_MAX - 1,
        )
        val summary = BrightnessSummaries.summarize(
            state.brightness, state.cameraControl, state.babyStatus?.light, state.displayGain,
            cameraOff = state.babyStatus?.camera == DeviceHealth.OFF,
        )
        Text(
            brightnessText(summary),
            style = MaterialTheme.typography.bodySmall,
            color = if (summary.lowLight || summary.cameraAtLimit) statusText(StatusWarn) else Color.Unspecified,
        )
        Text(stringResource(R.string.brightness_desc), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun brightnessText(s: BrightnessSummary): String {
    if (s.auto) return stringResource(R.string.brightness_auto)
    val sep = java.text.DecimalFormatSymbols.getInstance().decimalSeparator
    val parts = buildList {
        if (s.waiting) add(stringResource(R.string.brightness_waiting))
        if (s.cameraOff) add(stringResource(R.string.brightness_camera_off))
        if (s.cameraNotAdjustable) add(stringResource(R.string.brightness_camera_fixed))
        if (s.cameraEv > 0) add(stringResource(R.string.brightness_camera_ev, BrightnessSummaries.formatEv(s.cameraEv).replace('.', sep)))
        if (s.lowLight) {
            add(
                if (s.minFps > 0) stringResource(R.string.brightness_low_light_fps, s.minFps)
                else stringResource(R.string.brightness_low_light),
            )
        }
        if (s.night) add(stringResource(R.string.brightness_night))
        if (s.cameraAtLimit) add(stringResource(R.string.brightness_camera_limit))
        if (s.displayGain > 1.001) add(stringResource(R.string.brightness_display, BrightnessSummaries.formatGain(s.displayGain).replace('.', sep)))
    }
    return if (parts.isEmpty()) stringResource(R.string.brightness_auto) else parts.joinToString(" · ")
}

/** Battery, charging and temperature of the baby unit (from its status messages). */
@Composable
private fun BabyStatusLine(state: ParentState) {
    val st = state.babyStatus
    if (st == null) {
        if (state.level == SupervisionLevel.OK) {
            Text(stringResource(R.string.baby_status_none), style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    val parts = buildList {
        add(
            if (st.batteryPercent >= 0) stringResource(R.string.baby_status_battery, st.batteryPercent)
            else stringResource(R.string.baby_status_battery_unknown),
        )
        add(stringResource(if (st.charging) R.string.baby_status_charging else R.string.baby_status_not_charging))
        st.temperatureC?.let { add(stringResource(R.string.baby_status_temp, String.format(Locale.getDefault(), "%.0f", it))) }
    }
    val low = BabyWarning.LOW_BATTERY in state.babyWarnings
    Text(
        parts.joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = if (low) StatusBad else if (!st.charging) statusText(StatusWarn) else Color.Unspecified,
        fontWeight = if (low) FontWeight.Bold else FontWeight.Normal,
    )
}

/** Low battery / too hot / camera failed on the baby unit: visible cards. */
@Composable
private fun BabyWarnings(state: ParentState) {
    val st = state.babyStatus ?: return
    for (w in state.babyWarnings.sorted()) {
        val text = when (w) {
            BabyWarning.LOW_BATTERY -> stringResource(R.string.baby_warn_battery, st.batteryPercent)
            BabyWarning.HOT -> stringResource(R.string.baby_warn_hot, String.format(Locale.getDefault(), "%.0f", st.temperatureC ?: 0.0))
            BabyWarning.CAMERA_FAILED -> stringResource(R.string.baby_warn_camera)
        }
        val bad = w != BabyWarning.CAMERA_FAILED
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (bad) StatusBad else StatusWarn,
                contentColor = if (bad) Color.White else Color.Black,
            ),
        ) {
            Text(text, Modifier.fillMaxWidth().padding(12.dp), fontWeight = FontWeight.Bold)
        }
    }
}

/** Full-width red banner while the alarm is on or muted, with the concrete reason. */
@Composable
private fun AlarmBanner(state: ParentState) {
    if (state.alarm == AlarmState.OFF) return
    val context = LocalContext.current
    val secs = (state.silenceMs / 1000).toInt()
    val title = when {
        state.cause == OutageCause.MIC_FAILED -> stringResource(R.string.banner_title_mic)
        !state.everHadAudio -> stringResource(R.string.banner_title_never, secs)
        ParentTexts.showsSilence(state.silenceMs) -> stringResource(R.string.banner_title, secs)
        else -> stringResource(R.string.banner_title_other)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(StatusBad)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        if (state.cause != OutageCause.NONE) {
            Text(stringResource(ParentTexts.causeText(state.cause)), color = Color.White)
        }
        if (state.alarm == AlarmState.ON) {
            Button(
                onClick = { ParentService.muteAlarm(context) },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = StatusBad),
            ) { Text(stringResource(R.string.alarm_mute), fontWeight = FontWeight.Bold) }
        } else {
            Text(stringResource(R.string.banner_muted), color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
        if (state.silentAlarm) {
            Text(stringResource(R.string.banner_silent_test), color = Color.White, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StatusCard(state: ParentState) {
    val color = when (state.level) {
        SupervisionLevel.OK -> StatusGood
        SupervisionLevel.STARTING, SupervisionLevel.WARNING, SupervisionLevel.RECOVERING -> StatusWarn
        SupervisionLevel.ALARM -> StatusBad
    }
    // Emergency channel: sound arrives, but it is not "all good" (no picture, WebRTC rebuilding).
    val emergency = state.fallbackActive && state.level != SupervisionLevel.ALARM
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .padding(end = 12.dp)
                        .size(20.dp)
                        .background(color, MaterialTheme.shapes.small),
                )
                Text(
                    if (emergency) stringResource(R.string.status_emergency)
                    else stringResource(ParentTexts.statusTitle(state.level, state.cause, state.silenceMs)),
                    style = MaterialTheme.typography.titleLarge,
                    color = statusText(color),
                    fontWeight = FontWeight.Bold,
                )
            }
            if (emergency) {
                LevelMeter(state.audioLevel)
                Text(stringResource(R.string.cause_emergency_audio), style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            when (state.level) {
                SupervisionLevel.OK -> {
                    LevelMeter(state.audioLevel)
                    if (state.connectedForMs >= 0) {
                        Text(
                            stringResource(R.string.status_connected_for, formatDuration(state.connectedForMs)),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                SupervisionLevel.STARTING -> {
                    Text(stringResource(R.string.status_waiting_first))
                    ErrorKindText(state)
                }
                else -> {
                    // Only claim silence when sound really is missing (not for a late heartbeat,
                    // a failed baby mic or volume 0 while packets still arrive).
                    if (ParentTexts.showsSilence(state.silenceMs)) {
                        Text(stringResource(R.string.status_silence, (state.silenceMs / 1000).toInt()))
                    } else if (state.level != SupervisionLevel.ALARM) {
                        LevelMeter(state.audioLevel)
                    }
                    if (state.cause != OutageCause.NONE && state.alarm == AlarmState.OFF) {
                        Text(stringResource(ParentTexts.causeText(state.cause)), style = MaterialTheme.typography.bodyMedium)
                    }
                    ErrorKindText(state)
                }
            }
        }
    }
}

/** The concrete reason of the last connection failure ("port refused", "different Wi-Fi?" ...). */
@Composable
private fun ErrorKindText(state: ParentState) {
    val kind = state.errorKind ?: return
    Text(
        stringResource(ParentTexts.errorText(kind), state.host),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Bold,
    )
}

/** Live level of the sound that really arrives (inbound audioLevel stats, dB scale). */
@Composable
private fun LevelMeter(level: Double) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.audio_level), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 8.dp))
        LinearProgressIndicator(
            progress = { levelMeterFraction(level) },
            modifier = Modifier.fillMaxWidth().height(10.dp),
            color = statusText(StatusGood),
            drawStopIndicator = {},
        )
    }
}

/**
 * The app's own volume for the baby's sound (10 ... 200 %, on top of the phone's media volume), so
 * the monitor can be quieter or louder than other things on the phone. The alarm is not affected.
 */
@Composable
private fun AppVolumeControl(state: ParentState, onChange: (Int) -> Unit) {
    // Local position while dragging; follows the service otherwise.
    var pos by remember(state.appVolume) { mutableIntStateOf(state.appVolume) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.app_volume_title, pos),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { pos = AppVolume.DEFAULT; onChange(AppVolume.DEFAULT) }, enabled = pos != AppVolume.DEFAULT) {
                Text(stringResource(R.string.app_volume_reset))
            }
        }
        Slider(
            value = pos.toFloat(),
            onValueChange = { v ->
                val p = AppVolume.clamp(Math.round(v))
                if (p != pos) {
                    pos = p
                    onChange(p)
                }
            },
            valueRange = AppVolume.MIN.toFloat()..AppVolume.MAX.toFloat(),
            steps = (AppVolume.MAX - AppVolume.MIN) / AppVolume.STEP - 1,
        )
        if (AppVolume.isLow(pos)) {
            Text(
                stringResource(R.string.app_volume_low),
                style = MaterialTheme.typography.bodySmall,
                color = statusText(StatusWarn),
                fontWeight = FontWeight.Bold,
            )
        }
        Text(stringResource(R.string.app_volume_desc), style = MaterialTheme.typography.bodySmall)
    }
}

/** Never changes the volume silently: the user presses the button, the system volume UI shows. */
@Composable
private fun VolumeWarnings(state: ParentState) {
    val context = LocalContext.current
    val media = VolumeCheck.classify(state.mediaVolume, state.mediaVolumeMax)
    if (media == VolumeStatus.OFF || media == VolumeStatus.LOW) {
        WarningCard(
            text = stringResource(if (media == VolumeStatus.OFF) R.string.volume_off else R.string.volume_low),
            button = stringResource(R.string.volume_raise),
            onClick = { raiseVolume(context, AudioManager.STREAM_MUSIC) },
        )
    }
    if (VolumeCheck.classify(state.alarmVolume, state.alarmVolumeMax) == VolumeStatus.OFF) {
        WarningCard(
            text = stringResource(R.string.alarm_volume_off),
            button = stringResource(R.string.alarm_volume_raise),
            onClick = { raiseVolume(context, AudioManager.STREAM_ALARM) },
        )
    }
}

@Composable
private fun WarningCard(text: String, button: String, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = StatusWarn, contentColor = Color.Black)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text, fontWeight = FontWeight.Bold)
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White),
            ) { Text(button) }
        }
    }
}

private fun raiseVolume(context: Context, stream: Int) {
    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val target = VolumeCheck.raiseTarget(am.getStreamVolume(stream), am.getStreamMaxVolume(stream))
    try {
        // FLAG_SHOW_UI: the system volume slider appears, so the change is visible.
        am.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
    } catch (_: SecurityException) {
        // Do-not-disturb policy may forbid it; the warning stays visible.
    }
}

@Composable
private fun DiagnosticsRow(state: ParentState) {
    val fps = if (state.fps < 0) "-" else String.format(Locale.getDefault(), "%.0f", state.fps)
    val rate = if (state.bitrateKbps < 0) "-" else state.bitrateKbps.toString()
    val size = if (state.frameWidth > 0) "${state.frameWidth}×${state.frameHeight}" else "-"
    val rtt = if (state.rttMs < 0) "-" else state.rttMs.toString()
    Text(
        // The renderer keeps the last frame size after a PeerConnection reset: without current
        // video stats (fps unknown or 0: audio-only, reset, stall) it is "No picture", not "- · - fps · 640×480".
        if (state.frameWidth > 0 && state.fps > 0) stringResource(R.string.diag_line, state.videoCodec, fps, rate, size, rtt)
        else stringResource(R.string.diag_line_no_video, rate, rtt),
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        if (state.pingAgeMs < 0) stringResource(R.string.status_ping_none)
        else stringResource(R.string.status_ping, seconds(state.pingAgeMs)),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun VideoBox(
    state: ParentState,
    service: ParentService?,
    egl: EglBase.Context?,
    lookback: LookbackView?,
    modifier: Modifier,
    fullscreen: Boolean = false,
    motion: MotionUiState = MotionUiState(),
    onToggleFullscreen: () -> Unit,
) {
    val area = motion.status.area.takeIf { motion.status.enabled && !it.isWhole }
    val audioOnlyEffective = state.audioOnly && state.babyVideoControl != false
    val stale = state.videoStale && !audioOnlyEffective
    // Looking back: a frame in its own colour, so the replay never passes for the live picture.
    val replaying = lookback != null && !lookback.live && !audioOnlyEffective
    Box(
        modifier
            .background(Color.Black)
            .border(
                if (replaying) 6.dp else 4.dp,
                when {
                    replaying -> LookbackColor
                    stale || state.fallbackActive -> StatusBad
                    else -> Color.Transparent
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (service != null && egl != null) {
            // The renderer view gets exactly the picture's aspect ratio (fitted into the box,
            // in both orientations of this phone): a view forced to another shape would crop it.
            Box(Modifier.aspectRatio(videoAspect(state.frameWidth, state.frameHeight)), contentAlignment = Alignment.Center) {
                key(service, egl) { RemoteVideo(service, egl) }
                // Same box as the picture, so view fractions are picture fractions. Only while
                // the live picture is visible (not under the audio-only cover or a replay).
                if (!audioOnlyEffective && !replaying) {
                    // The chosen motion area, through the same zoom as the picture.
                    if (area != null) {
                        val zoom by VideoZoom.state.collectAsStateWithLifecycle()
                        MotionAreaOverlay(area, zoom, Modifier.matchParentSize())
                    }
                    ZoomLayer(Modifier.matchParentSize())
                }
            }
        }
        val age = state.frameAgeMs
        // An old baby unit cannot switch video off: then the picture keeps coming and is shown.
        if (state.audioOnly && state.babyVideoControl != false) {
            // Cover the renderer completely: its last frame stays on the surface and would look
            // like a live (frozen) picture of the baby.
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.video_audio_only),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color(0xCC000000), MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        } else if (age < 0 || state.videoStale) {
            Text(
                if (age < 0) stringResource(R.string.video_waiting) else stringResource(R.string.video_age, seconds(age)),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(8.dp)
                    .background(if (state.videoStale) StatusBad else Color(0x99000000), MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        // Drawn last: covers the live renderer (and its hints) completely while looking back.
        if (replaying && lookback != null) LookbackOverlay(lookback, state, area)
        // The fullscreen switch (always reachable in fullscreen; Back works there too).
        if (fullscreen || !replaying) {
            Text(
                stringResource(if (fullscreen) R.string.fullscreen_exit else R.string.fullscreen_enter),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelLarge,
                // Top left: in landscape the picture is taller than the screen, the top is always in view.
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .background(Color(0x99000000), MaterialTheme.shapes.small)
                    .clickable(onClick = onToggleFullscreen)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun PickUnitContent(
    state: ParentState,
    initialHost: String,
    onConnect: (String, Int, String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val browser = remember { NsdBrowser(context) }
    DisposableEffect(browser) {
        browser.start()
        onDispose { browser.stop() }
    }
    val units by browser.units.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { de.mohrin.babyphone.pairing.ParentPairing.refresh(context) }
    val paired by de.mohrin.babyphone.pairing.ParentPairing.paired.collectAsStateWithLifecycle()

    state.errorKind?.let { Text(stringResource(ParentTexts.errorText(it), state.host), color = statusText(StatusBad), fontWeight = FontWeight.Bold) }
    state.lastError?.let { Text(stringResource(R.string.error_text, it), color = statusText(StatusBad), style = MaterialTheme.typography.bodySmall) }

    Text(stringResource(R.string.parent_discovered), style = MaterialTheme.typography.titleMedium)
    if (units.isEmpty()) Text(stringResource(R.string.parent_searching))
    units.forEach { u ->
        Card(
            Modifier
                .fillMaxWidth()
                .clickable { onConnect(u.host, u.port, u.serviceName) },
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(u.serviceName, style = MaterialTheme.typography.titleMedium)
                Text("${u.host}:${u.port}", style = MaterialTheme.typography.bodyMedium)
                if (u.id != null && u.id in paired) {
                    Text(stringResource(R.string.pair_unit_paired), color = statusText(StatusGood), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                }
                if (u.proto != null && u.proto != Protocol.VERSION) {
                    Text(stringResource(R.string.pair_unit_old_version), color = statusText(StatusWarn), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    HorizontalDivider()
    Text(stringResource(R.string.parent_manual), style = MaterialTheme.typography.titleMedium)
    var host by rememberSaveable { mutableStateOf(initialHost) }
    OutlinedTextField(
        value = host,
        onValueChange = { host = it.trim() },
        label = { Text(stringResource(R.string.parent_ip_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    Button(
        onClick = {
            val (h, p) = parseHostPort(host)
            if (h.isNotEmpty()) onConnect(h, p, "")
        },
        enabled = host.isNotBlank(),
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) { Text(stringResource(R.string.parent_connect)) }
    OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
    if (paired.isNotEmpty()) {
        var confirmForget by rememberSaveable { mutableStateOf(false) }
        if (confirmForget) {
            AlertDialog(
                onDismissRequest = { confirmForget = false },
                title = { Text(stringResource(R.string.pair_forget_title)) },
                text = { Text(stringResource(R.string.pair_forget_text)) },
                confirmButton = {
                    Button(onClick = {
                        confirmForget = false
                        de.mohrin.babyphone.pairing.ParentPairing.forgetAll(context)
                    }) { Text(stringResource(R.string.pair_remove_all_yes)) }
                },
                dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.baby_stop_confirm_no)) } },
            )
        }
        TextButton(onClick = { confirmForget = true }) { Text(stringResource(R.string.pair_forget)) }
    }
}

/**
 * Width/height ratio of the received picture (rotation applied), 4:3 while unknown. Clamped, so
 * a broken size never collapses the view. The baby unit always sends landscape (> 1).
 */
internal fun videoAspect(width: Int, height: Int): Float {
    if (width <= 0 || height <= 0) return 4f / 3f
    return (width.toFloat() / height).coerceIn(0.25f, 4f)
}

/** "192.168.1.20" or "192.168.1.20:47900". */
internal fun parseHostPort(input: String): Pair<String, Int> {
    val s = input.trim()
    val i = s.lastIndexOf(':')
    if (i > 0 && s.indexOf(':') == i) { // exactly one ':' -> IPv4/hostname with port
        val port = s.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: Protocol.DEFAULT_PORT
        return s.substring(0, i) to port
    }
    return s to Protocol.DEFAULT_PORT
}

private fun seconds(ms: Long): String = String.format(Locale.getDefault(), "%.1f", ms / 1000.0)

/** Binds to a running ParentService (flag 0: never creates it). */
@Composable
private fun rememberBoundParentService(): ParentService? {
    val context = LocalContext.current
    var service by remember { mutableStateOf<ParentService?>(null) }
    DisposableEffect(context) {
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as? ParentService.LocalBinder)?.service
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
        val bound = context.bindService(Intent(context, ParentService::class.java), conn, 0)
        onDispose {
            service?.setRenderer(null)
            service = null
            if (bound) context.unbindService(conn)
        }
    }
    return service
}

/**
 * The on-screen renderer. Created/released on the main thread (Android view rules); frames reach
 * it only through the service's proxy sink, which is detached while the activity is stopped.
 * Keeps the screen on while visible.
 */
@Composable
private fun RemoteVideo(service: ParentService, egl: EglBase.Context, applyZoom: Boolean = true) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        factory = { ctx: Context ->
            SurfaceViewRenderer(ctx).apply {
                // Stage B of the brightness control: digital gain in the shader (DisplayBoost.gain).
                // Digital zoom (pinch): VideoZoom picks the visible part, per frame as well.
                init(
                    egl, null, EglBase.CONFIG_PLAIN,
                    BoostGlDrawer({ DisplayBoost.gain.toFloat() }, { m -> if (applyZoom) VideoZoom.current.applyTo(m) else m }),
                )
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setEnableHardwareScaler(true)
                keepScreenOn = true
            }.also { renderer = it }
        },
        onRelease = { r ->
            service.setRenderer(null)
            r.release()
        },
        modifier = Modifier.fillMaxSize(),
    )
    val r = renderer
    DisposableEffect(lifecycleOwner, r) {
        if (r == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> service.setRenderer(r)
                Lifecycle.Event.ON_STOP -> service.setRenderer(null)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            service.setRenderer(null)
        }
    }
}

/**
 * Pinch to zoom the live picture, drag to move it while zoomed, double tap to zoom in at that
 * point or back to the whole picture. The zoom is kept for the running session ([VideoZoom]).
 * While not zoomed, a one-finger drag is left alone, so the page still scrolls.
 */
@Composable
private fun ZoomLayer(modifier: Modifier) {
    val zoom by VideoZoom.state.collectAsStateWithLifecycle()
    Box(
        modifier
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { p ->
                    VideoZoom.update { it.toggleAt(p.x / size.width, p.y / size.height) }
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // A one-finger move counts as a drag only past the touch slop, so the small
                    // jitter of a tap never eats the tap (double tap, the zoom badge).
                    var dragged = Offset.Zero
                    var pastSlop = false
                    // A mostly vertical one-finger drag that the zoomed picture cannot follow (its
                    // edge is reached) is left to the page, so the controls below stay reachable.
                    var toPage = false
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2) { pastSlop = true; toPage = false }
                        if (!toPage && (fingers >= 2 || (fingers == 1 && VideoZoom.current.zoomed))) {
                            val factor = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (!pastSlop) {
                                dragged += pan
                                if (dragged.getDistance() > viewConfiguration.touchSlop) {
                                    pastSlop = true
                                    val z = VideoZoom.current
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val moved = z.transform(1f, 0.5f, 0.5f, 0f, dragged.y / h)
                                    toPage = fingers == 1 && abs(dragged.y) > abs(dragged.x) &&
                                        abs(moved.cy - z.cy) < 1e-4f
                                    if (toPage) continue
                                }
                            }
                            if (pastSlop && (factor != 1f || pan != Offset.Zero)) {
                                val c = event.calculateCentroid(useCurrent = false)
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val h = size.height.toFloat().coerceAtLeast(1f)
                                VideoZoom.update { it.transform(factor, c.x / w, c.y / h, pan.x / w, pan.y / h) }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        if (zoom.zoomed) {
            Text(
                stringResource(R.string.video_zoom_badge, String.format(Locale.getDefault(), "%.1f", zoom.scale)),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(Color(0x99000000), MaterialTheme.shapes.small)
                    .clickable(onClickLabel = stringResource(R.string.video_zoom_reset)) { VideoZoom.reset() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

