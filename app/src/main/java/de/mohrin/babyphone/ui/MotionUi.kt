package de.mohrin.babyphone.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.mohrin.babyphone.R
import de.mohrin.babyphone.lookback.LookbackMode
import de.mohrin.babyphone.motion.MotionArea
import de.mohrin.babyphone.motion.MotionAreaDrag
import de.mohrin.babyphone.motion.MotionAreaPreset
import de.mohrin.babyphone.motion.MotionPhase
import de.mohrin.babyphone.motion.MotionRect
import de.mohrin.babyphone.motion.MotionSensitivity
import de.mohrin.babyphone.motion.MotionSettings
import de.mohrin.babyphone.motion.MotionStatus
import de.mohrin.babyphone.motion.MotionText
import de.mohrin.babyphone.motion.MotionTexts
import de.mohrin.babyphone.parent.MotionUiState
import de.mohrin.babyphone.parent.ParentMotion
import de.mohrin.babyphone.parent.ParentService
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.parent.Zoom
import kotlinx.coroutines.delay

/** Colour of the motion banner: clearly not the red connection alarm, not the purple look-back. */
val MotionColor = Color(0xFF1565C0)

@Composable
private fun text(t: MotionText): String = stringResource(t.res)

private fun MotionStatus.settings(): MotionSettings = MotionSettings(enabled, sensitivity, area)

/**
 * The motion alert block below the brightness control: switch, state line, notices, sensitivity,
 * area, hint card with night view, and the last movements.
 */
@Composable
internal fun MotionControl(
    ui: MotionUiState,
    service: ParentService?,
    onChooseArea: () -> Unit,
    onNightView: () -> Unit,
) {
    val status = ui.status
    val context = LocalContext.current
    val set: (MotionSettings) -> Unit = { service?.setMotionSettings(it) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("motion.control")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(text(MotionText.TOGGLE), style = MaterialTheme.typography.titleSmall)
                Text(
                    text(MotionTexts.state(status)),
                    style = MaterialTheme.typography.bodySmall,
                    color = stateColor(status),
                    fontWeight = if (status.phase is MotionPhase.Paused || status.moving) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.testTag("motion.state"),
                )
            }
            Switch(
                checked = status.enabled,
                onCheckedChange = { set(status.settings().copy(enabled = it)) },
                enabled = ui.ready && service != null,
                modifier = Modifier.testTag("motion.toggle"),
            )
        }
        if (ui.pausedNotice) NoticeText(text(MotionText.PAUSED_NOTICE))
        if (ui.backgroundNoticeMs > 0) {
            NoticeText(MotionTexts.backgroundNotice(ui.backgroundNoticeMs).resolve(context))
        }
        if (!status.enabled) return@Column
        Text(text(MotionText.SENSITIVITY), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in MotionSensitivity.entries) {
                ChoiceButton(text(MotionTexts.sensitivity(s)), status.sensitivity == s, Modifier.weight(1f)) {
                    set(status.settings().copy(sensitivity = s))
                }
            }
        }
        Text(text(MotionText.AREA_LABEL), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChoiceButton(text(MotionText.AREA_WHOLE), status.area.isWhole, Modifier.weight(1f)) {
                set(status.settings().copy(area = null))
            }
            ChoiceButton(text(MotionText.AREA_CHOOSE), !status.area.isWhole, Modifier.weight(1f), onChooseArea)
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text(MotionText.HINT), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onNightView) { Text(text(MotionText.NIGHT_VIEW)) }
            }
        }
        if (status.events.isNotEmpty()) {
            Text(text(MotionText.EVENTS_TITLE), style = MaterialTheme.typography.titleSmall)
            for (e in status.events.take(20)) {
                Text(MotionTexts.eventRow(e).resolve(context), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun stateColor(s: MotionStatus): Color = when {
    s.phase is MotionPhase.Paused -> StatusWarn
    s.phase == MotionPhase.Active && s.moving -> MotionColor
    s.phase == MotionPhase.Active -> StatusGood
    else -> Color.Unspecified
}

@Composable
private fun NoticeText(t: String) {
    Card(colors = CardDefaults.cardColors(containerColor = StatusWarn, contentColor = Color.Black)) {
        Text(t, Modifier.fillMaxWidth().padding(8.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ChoiceButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val pad = PaddingValues(horizontal = 6.dp)
    if (selected) {
        Button(onClick = onClick, modifier = modifier, contentPadding = pad) { Text(label, maxLines = 1) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = pad) { Text(label, maxLines = 1) }
    }
}

/**
 * Below the alarm banner (never above it): "Movement detected 21:43:07 · still moving" with Look
 * back and OK; and the orange "paused for over a minute" notice.
 */
@Composable
internal fun MotionBanner(ui: MotionUiState, state: ParentState, service: ParentService?) {
    val context = LocalContext.current
    if (ui.pausedNotice) {
        Text(
            text(MotionText.PAUSED_NOTICE),
            color = Color.Black,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().background(StatusWarn).padding(horizontal = 12.dp, vertical = 6.dp).testTag("motion.notice"),
        )
    }
    val e = ui.banner ?: return
    // The "Look back" button disappears when the event leaves the buffer.
    var now by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(e.id) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val canLookBack = state.lookbackMode == LookbackMode.ON && ParentMotion.canLookBack(e, now)
    Column(
        Modifier.fillMaxWidth().background(MotionColor).padding(horizontal = 16.dp, vertical = 8.dp).testTag("motion.banner"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            MotionTexts.banner(e, ui.status.moving).resolve(context),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canLookBack) {
                Button(
                    onClick = { service?.lookbackSeek(e.startMono - ParentMotion.LOOKBACK_LEAD_MS, "motion banner") },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = LookbackColor),
                ) { Text(text(MotionText.BANNER_LOOKBACK), fontWeight = FontWeight.Bold) }
            }
            Button(
                onClick = { service?.dismissMotionBanner(e.id) },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = MotionColor),
            ) { Text(text(MotionText.BANNER_DISMISS), fontWeight = FontWeight.Bold) }
        }
    }
}

/** Dashed outline of [area] over a picture filling this box, through [zoom] (null: unzoomed). */
@Composable
internal fun MotionAreaOverlay(area: MotionArea, zoom: Zoom?, modifier: Modifier = Modifier, alpha: Float = 0.6f) {
    Canvas(modifier.testTag("motion.area.overlay")) {
        val z = zoom ?: Zoom()
        val l = z.viewX(area.x.toFloat()) * size.width
        val t = z.viewY(area.y.toFloat()) * size.height
        val r = z.viewX((area.x + area.w).toFloat()) * size.width
        val b = z.viewY((area.y + area.h).toFloat()) * size.height
        dashedRect(l, t, r, b, Color.White.copy(alpha = alpha))
    }
}

/** Dashed outline of [area] over a picture shown aspect-fit ([videoWidth] x [videoHeight]) in this box. */
@Composable
internal fun MotionAreaFitOverlay(area: MotionArea, videoWidth: Int, videoHeight: Int, modifier: Modifier = Modifier, alpha: Float = 0.6f) {
    Canvas(modifier) {
        val pic = MotionArea.pictureFrame(size.width.toDouble(), size.height.toDouble(), videoWidth.toDouble(), videoHeight.toDouble())
        val r = area.rectIn(pic)
        dashedRect(r.x.toFloat(), r.y.toFloat(), r.right.toFloat(), r.bottom.toFloat(), Color.White.copy(alpha = alpha))
    }
}

private fun DrawScope.dashedRect(l: Float, t: Float, r: Float, b: Float, color: Color) {
    val w = 2.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 6.dp.toPx()))
    drawRect(color, topLeft = Offset(l, t), size = Size(r - l, b - t), style = Stroke(width = w, pathEffect = dash))
}

/**
 * Full-screen area editor: the live picture (unzoomed, aspect fit, inset so the handles never sit
 * on the screen edge) with the rectangle, its four corner handles, presets, Done and Cancel.
 * Portrait: title and help above, presets and buttons below. Landscape: everything but the
 * picture in a scrolling side column.
 */
@Composable
internal fun MotionAreaEditor(
    initial: MotionArea,
    videoWidth: Int,
    videoHeight: Int,
    video: (@Composable (Modifier) -> Unit)?,
    onDone: (MotionArea) -> Unit,
    onCancel: () -> Unit,
) {
    var area by rememberSaveable(stateSaver = AreaSaver) { mutableStateOf(initial) }
    Surface(Modifier.fillMaxSize().testTag("motion.area.editor")) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight
            val picture: @Composable (Modifier) -> Unit = { m ->
                AreaCanvas(area, videoWidth, videoHeight, video, m) { area = it }
            }
            if (landscape) {
                Row(Modifier.fillMaxSize()) {
                    picture(Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EditorHeader()
                        Presets(area, columns = 2) { area = it }
                        EditorButtons(onDone = { onDone(area) }, onCancel = onCancel)
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorHeader()
                    picture(Modifier.fillMaxWidth().weight(1f))
                    Presets(area, columns = 3) { area = it }
                    EditorButtons(onDone = { onDone(area) }, onCancel = onCancel)
                }
            }
        }
    }
}

private val AreaSaver = androidx.compose.runtime.saveable.Saver<MotionArea, List<Double>>(
    save = { listOf(it.x, it.y, it.w, it.h) },
    restore = { MotionArea(it[0], it[1], it[2], it[3]) },
)

@Composable
private fun EditorHeader() {
    Text(text(MotionText.EDITOR_TITLE), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    Text(text(MotionText.EDITOR_HELP), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Presets(area: MotionArea, columns: Int, onPick: (MotionArea) -> Unit) {
    val current = MotionAreaPreset.matching(area)
    Text(text(MotionText.EDITOR_PRESETS), style = MaterialTheme.typography.titleSmall)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("motion.area.presets")) {
        for (row in MotionAreaPreset.entries.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in row) {
                    ChoiceButton(text(p.text), current == p, Modifier.weight(1f).testTag("motion.area.preset.${p.key}")) { onPick(p.area) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EditorButtons(onDone: () -> Unit, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).testTag("motion.area.cancel")) { Text(text(MotionText.EDITOR_CANCEL)) }
        Button(onClick = onDone, modifier = Modifier.weight(1f).testTag("motion.area.done")) { Text(text(MotionText.EDITOR_DONE)) }
    }
}

/** The picture with the rectangle; drags edit [area] (see [MotionAreaDrag]). */
@Composable
private fun AreaCanvas(
    area: MotionArea,
    videoWidth: Int,
    videoHeight: Int,
    video: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier,
    onChange: (MotionArea) -> Unit,
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.background(Color.Black).padding(22.dp)) {
        val wPx = constraints.maxWidth.toDouble()
        val hPx = constraints.maxHeight.toDouble()
        val known = videoWidth > 0 && videoHeight > 0
        val pic = MotionArea.pictureFrame(wPx, hPx, if (known) videoWidth.toDouble() else 4.0, if (known) videoHeight.toDouble() else 3.0)
        val handleRadius = with(density) { 22.dp.toPx() }.toDouble()
        val slop = with(density) { 8.dp.toPx() }.toDouble()
        with(density) {
            val picMod = Modifier
                .offset(pic.x.toFloat().toDp(), pic.y.toFloat().toDp())
                .size(pic.width.toFloat().toDp(), pic.height.toFloat().toDp())
            if (known && video != null) {
                video(picMod)
            } else {
                Box(picMod.background(Color(0xFF222222)), contentAlignment = Alignment.Center) {
                    Text(text(MotionText.EDITOR_NO_PICTURE), color = Color.White, textAlign = TextAlign.Center)
                }
            }
        }
        val current by androidx.compose.runtime.rememberUpdatedState(area)
        val change by androidx.compose.runtime.rememberUpdatedState(onChange)
        val handleTexts = listOf(
            text(MotionText.EDITOR_HANDLE_TOP_LEFT), text(MotionText.EDITOR_HANDLE_TOP_RIGHT),
            text(MotionText.EDITOR_HANDLE_BOTTOM_LEFT), text(MotionText.EDITOR_HANDLE_BOTTOM_RIGHT),
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = "${handleTexts.joinToString()}: ${area.logValue}" }
                .testTag("motion.area.rect")
                .pointerInput(pic) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val drag = MotionAreaDrag(pic, current, down.position.x.toDouble(), down.position.y.toDouble(), handleRadius, slop)
                        do {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            drag.moveTo(c.position.x.toDouble(), c.position.y.toDouble())?.let {
                                change(it)
                                if (c.positionChange() != Offset.Zero) c.consume()
                            }
                        } while (true)
                    }
                },
        ) {
            val r = area.rectIn(pic)
            val l = r.x.toFloat()
            val t = r.y.toFloat()
            val rr = r.right.toFloat()
            val b = r.bottom.toFloat()
            // Dim outside the area.
            val dim = Color.Black.copy(alpha = 0.45f)
            val px = pic.x.toFloat()
            val py = pic.y.toFloat()
            val pr = pic.right.toFloat()
            val pb = pic.bottom.toFloat()
            drawRect(dim, Offset(px, py), Size(pr - px, t - py))
            drawRect(dim, Offset(px, b), Size(pr - px, pb - b))
            drawRect(dim, Offset(px, t), Size(l - px, b - t))
            drawRect(dim, Offset(rr, t), Size(pr - rr, b - t))
            drawRect(Color.White, Offset(l, t), Size(rr - l, b - t), style = Stroke(width = 2.dp.toPx()))
            val hr = 9.dp.toPx()
            for (p in listOf(Offset(l, t), Offset(rr, t), Offset(l, b), Offset(rr, b))) {
                drawCircle(Color.White, hr, p)
                drawCircle(MotionColor, hr, p, style = Stroke(width = 2.dp.toPx()))
            }
        }
    }
}

/**
 * Night view: black, one dim status line, the area outline at 20 %; the window brightness goes to
 * [SCREEN_BRIGHTNESS] and back when it ends. A tap ends it.
 */
@Composable
internal fun NightView(status: MotionStatus, videoWidth: Int, videoHeight: Int, onExit: () -> Unit) {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivityForMotion()?.window
        val previous = window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = SCREEN_BRIGHTNESS } }
        onDispose { window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = previous } } }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("motion.nightView.screen")
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onExit),
    ) {
        if (status.enabled && !status.area.isWhole) {
            MotionAreaFitOverlay(status.area, videoWidth, videoHeight, Modifier.fillMaxSize().padding(24.dp), alpha = 0.2f)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text(MotionTexts.nightStatus(status)),
                color = Color.White.copy(alpha = 0.3f),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("motion.nightView.status"),
            )
            Text(text(MotionText.NIGHT_VIEW_LEAVE), color = Color.White.copy(alpha = 0.2f), style = MaterialTheme.typography.bodySmall)
        }
    }
}

const val SCREEN_BRIGHTNESS = 0.02f

private tailrec fun Context.findActivityForMotion(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityForMotion()
    else -> null
}
