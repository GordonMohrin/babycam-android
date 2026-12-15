package de.mohrin.babyphone.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.ImageBitmap
import de.mohrin.babyphone.light.DisplayBoost
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.mohrin.babyphone.R
import de.mohrin.babyphone.lookback.Lookback
import de.mohrin.babyphone.lookback.LookbackFrame
import de.mohrin.babyphone.lookback.LookbackMode
import de.mohrin.babyphone.lookback.LookbackView
import de.mohrin.babyphone.motion.MotionArea
import de.mohrin.babyphone.parent.ParentService
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.parent.ParentTexts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Colour of everything that is NOT live (replay frame, banner, progress): clearly not the live look. */
val LookbackColor = Color(0xFF6A1B9A)

/**
 * Polls the service's look-back state while the screen is visible (cheap: one locked snapshot;
 * slowly while live, fast only during a replay).
 * When the activity stops (screen off, app left) a replay ends: waking the phone shows live first.
 */
@Composable
internal fun rememberLookbackView(service: ParentService?): LookbackView? {
    val lifecycleOwner = LocalLifecycleOwner.current
    var view by remember { mutableStateOf<LookbackView?>(null) }
    LaunchedEffect(service, lifecycleOwner) {
        val s = service
        if (s == null) {
            view = null
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                // Coarse while live: the state only changes when something visible changes.
                val v = s.lookbackView().forUi()
                view = v
                delay(if (v.live) LIVE_POLL_MS else REPLAY_POLL_MS)
            }
        }
    }
    DisposableEffect(service, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) service?.lookbackLive("screen off / app left")
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return view
}

/** Live: only the button states and the buffered seconds change; a tap on "-10 s" shows within this. */
private const val LIVE_POLL_MS = 250L
private const val REPLAY_POLL_MS = 50L

/** "−10 s", "−5 s", "+5 s", "+10 s" and "Live" under the video, plus how much is buffered (or why nothing is). */
@Composable
internal fun LookbackControls(state: ParentState, view: LookbackView?, service: ParentService?) {
    when (state.lookbackMode) {
        LookbackMode.OFF, LookbackMode.AUDIO_ONLY -> return
        LookbackMode.LOW_MEMORY -> {
            Card(colors = CardDefaults.cardColors(containerColor = StatusWarn, contentColor = Color.Black)) {
                Text(
                    stringResource(R.string.lookback_low_memory),
                    Modifier.fillMaxWidth().padding(8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            return
        }
        LookbackMode.ON -> Unit
    }
    val v = view ?: return
    val on = v.mode == LookbackMode.ON
    BoxWithConstraints {
    // Five buttons in one row need about 44 dp per button for "−10 s" (more with a large font):
    // narrower, "Live" gets its own row, so no label is ever cut.
    val oneRow = (maxWidth - 24.dp) / 5.1f >= 44.dp * LocalDensity.current.fontScale
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            JumpButton(R.string.lookback_back, v.canJumpBack && on, Modifier.weight(1f)) {
                service?.lookbackJump(-Lookback.STEP_MS, "button")
            }
            JumpButton(R.string.lookback_back5, v.canJumpBack && on, Modifier.weight(1f)) {
                service?.lookbackJump(-Lookback.SHORT_STEP_MS, "button")
            }
            JumpButton(R.string.lookback_fwd5, v.canJumpForward && on, Modifier.weight(1f)) {
                service?.lookbackJump(Lookback.SHORT_STEP_MS, "button")
            }
            JumpButton(R.string.lookback_fwd, v.canJumpForward && on, Modifier.weight(1f)) {
                service?.lookbackJump(Lookback.STEP_MS, "button")
            }
            if (oneRow) LiveButton(v, service, Modifier.weight(1.1f))
        }
        if (!oneRow) LiveButton(v, service, Modifier.fillMaxWidth())
        Text(
            if (v.bufferedMs >= 1_000) stringResource(R.string.lookback_buffered, (v.bufferedMs / 1000).toInt())
            else stringResource(R.string.lookback_empty),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    }
}

@Composable
private fun LiveButton(v: LookbackView, service: ParentService?, modifier: Modifier) {
    Button(
        onClick = { service?.lookbackLive("button") },
        enabled = !v.live,
        colors = ButtonDefaults.buttonColors(containerColor = StatusGood, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = modifier,
    ) { Text(stringResource(R.string.lookback_live), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
}

@Composable
private fun JumpButton(label: Int, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(containerColor = LookbackColor, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = modifier,
    ) { Text(stringResource(label), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
}

/**
 * Covers the live renderer completely while looking back: the buffered picture (or "no picture
 * in this stretch"), a big "−20 s · not live" banner with the wall-clock time, the LIVE status if
 * it is not OK, and a progress bar of the buffer. The alarm banner of the screen stays above it.
 */
@Composable
internal fun LookbackOverlay(view: LookbackView, state: ParentState, motionArea: MotionArea? = null) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var shown by remember { mutableStateOf<Pair<Long, ImageBitmap>?>(null) }
    val frame = view.frame
    // The same digital brightening as the live picture (DisplayBoost curve), applied per frame.
    val gain = state.displayGain
    LaunchedEffect(frame?.id, gain) {
        val f = frame ?: return@LaunchedEffect
        val img = withContext(Dispatchers.Default) { decodeFrame(f, gain) }
        if (img != null) shown = f.id to img
    }
    // Banner, picture and progress are stacked (not on top of each other): nothing of the
    // buffered picture is hidden behind the labels.
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().background(LookbackColor).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.lookback_label, ((view.delayMs + 500) / 1000).toInt()),
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Text(
                timeFormat.format(Date(view.positionWallMs)),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        LiveStatusStrip(state)
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val img = shown
            if (frame != null && img != null) {
                Image(img.second, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                // The motion area over the replayed picture too.
                if (motionArea != null) MotionAreaFitOverlay(motionArea, img.second.width, img.second.height, Modifier.fillMaxSize())
            } else if (view.inGap) {
                Text(
                    stringResource(R.string.lookback_gap),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .padding(16.dp)
                        .background(Color(0xFF333333), MaterialTheme.shapes.small)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .background(LookbackColor)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                stringResource(
                    if (LiveStrip.of(state).soundProblem) R.string.lookback_footer_sound_problem else R.string.lookback_footer,
                    ((view.remainingMs + 999) / 1000).toInt(),
                ),
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
            )
            LinearProgressIndicator(
                progress = { view.progress },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.3f),
                drawStopIndicator = {},
            )
        }
    }
}

/**
 * While looking back, a LIVE problem stays visible on the picture too: warning, alarm, emergency
 * channel, and also a stale live picture / failed camera (those keep the level at OK, see [LiveStrip]).
 */
@Composable
private fun LiveStatusStrip(state: ParentState) {
    val strip = LiveStrip.of(state)
    if (!strip.visible) return
    if (strip.supervision || strip.emergency) {
        val text = if (strip.emergency) stringResource(R.string.status_emergency)
        else stringResource(ParentTexts.statusTitle(state.level, state.cause, state.silenceMs))
        StripLine(stringResource(R.string.lookback_live_status, text), strip.bad)
    }
    if (strip.videoStale) {
        StripLine(
            if (strip.frameAgeMs < 0) stringResource(R.string.lookback_live_no_picture)
            else stringResource(R.string.lookback_live_video_stale, liveSeconds(strip.frameAgeMs)),
            bad = true,
        )
    }
    if (strip.cameraFailed) StripLine(stringResource(R.string.lookback_live_status, stringResource(R.string.baby_warn_camera)), bad = false)
}

@Composable
private fun StripLine(text: String, bad: Boolean) {
    Text(
        text,
        color = if (bad) Color.White else Color.Black,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (bad) StatusBad else StatusWarn)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Volatile private var cachedLut: Pair<Double, IntArray>? = null

private fun lutFor(gain: Double): IntArray {
    cachedLut?.let { if (it.first == gain) return it.second }
    return DisplayBoost.lut(gain).also { cachedLut = gain to it }
}

private fun liveSeconds(ms: Long): String = String.format(Locale.getDefault(), "%.0f", ms / 1000.0)

/** JPEG -> bitmap (background thread), brightened like the live picture ([gain]), rotated like it. */
private fun decodeFrame(f: LookbackFrame, gain: Double): ImageBitmap? {
    val opts = BitmapFactory.Options().apply { inMutable = true }
    val bmp = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, opts) ?: return null
    if (gain > 1.001 && bmp.isMutable) {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        DisplayBoost.applyArgb(px, lutFor(gain))
        bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    }
    val r = ((f.rotation % 360) + 360) % 360
    if (r == 0) return bmp.asImageBitmap()
    val m = Matrix().apply { postRotate(r.toFloat()) }
    val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    if (rotated !== bmp) bmp.recycle()
    return rotated.asImageBitmap()
}
