package de.mohrin.babyphone.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.mohrin.babyphone.R
import de.mohrin.babyphone.baby.BabyService
import de.mohrin.babyphone.baby.BabyState
import de.mohrin.babyphone.parent.ParentState
import de.mohrin.babyphone.protocol.BabyCameras
import de.mohrin.babyphone.protocol.CameraInfo
import de.mohrin.babyphone.protocol.DeviceHealth
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.rtc.CameraCatalog
import de.mohrin.babyphone.rtc.CameraWords
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** Camera label words in the phone's language. */
@Composable
internal fun cameraWords(): CameraWords = CameraWords(
    back = stringResource(R.string.camera_back),
    front = stringResource(R.string.camera_front),
    external = stringResource(R.string.camera_external),
    wide = stringResource(R.string.camera_wide),
    numbered = stringResource(R.string.camera_numbered),
)

private fun labelOf(cams: BabyCameras, id: String?, words: CameraWords, unknown: String): String =
    cams.list.firstOrNull { it.id == id }?.let { CameraCatalog.label(it, words) } ?: unknown

/** "X could not be opened – Y is used again" / "the saved camera is gone"; nothing without a failure. */
@Composable
internal fun CameraFailureText(cams: BabyCameras) {
    val failed = cams.failedId ?: return
    val words = cameraWords()
    val unknown = stringResource(R.string.camera_unknown)
    val current = labelOf(cams, cams.current, words, unknown)
    val text = when (cams.failReason) {
        Protocol.CAMERA_FAIL_MISSING -> stringResource(R.string.camera_missing, current)
        else -> stringResource(R.string.camera_failed, labelOf(cams, failed, words, failed), current)
    }
    Text(text, color = statusText(StatusWarn), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
}

/** Baby screen: which camera films, and chips to choose another one (persisted on this phone). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BabyCameraCard(state: BabyState, onSelectCamera: (String) -> Unit) {
    val cams = state.cameras ?: return
    val words = cameraWords()
    val current = labelOf(cams, cams.current, words, stringResource(R.string.camera_unknown))
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Choices made on this phone are stored as [BabyService.BY_BABY]: "chosen here" in the
            // phone's language; a parent's (or the debug hook's) name otherwise.
            val line = when (val by = state.cameraSetBy) {
                null -> stringResource(R.string.camera_current, current)
                BabyService.BY_BABY -> stringResource(R.string.camera_current_here, current)
                else -> stringResource(R.string.camera_current_by, current, by)
            }
            Text(
                if (cams.switching) "$line · ${stringResource(R.string.camera_switching)}" else line,
                style = MaterialTheme.typography.titleSmall,
            )
            if (cams.list.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    cams.list.forEach { c: CameraInfo ->
                        FilterChip(
                            selected = c.id == cams.current,
                            onClick = { onSelectCamera(c.id) },
                            label = { Text(CameraCatalog.label(c, words), maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Text(stringResource(R.string.baby_camera_desc), style = MaterialTheme.typography.bodySmall)
            }
            CameraFailureText(cams)
        }
    }
}

/**
 * Baby screen: live preview of exactly the picture that is sent (same frames, landscape), for
 * placing the phone. Collapsible, shown by default. While it is on screen the camera runs even
 * without any parent; locking the screen / leaving the app stops the activity, which releases
 * the renderer, and the camera goes back to "only while a parent wants video".
 */
@Composable
internal fun BabyPreviewCard(state: BabyState) {
    var visible by rememberSaveable { mutableStateOf(true) }
    val egl by BabyService.previewEgl.collectAsStateWithLifecycle()
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.baby_preview_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { visible = !visible }) {
                    Text(stringResource(if (visible) R.string.baby_preview_hide else R.string.baby_preview_show))
                }
            }
            if (visible) {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(videoAspect(state.pictureWidth, state.pictureHeight)).background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    egl?.let { e -> key(e) { PreviewRenderer(e) } }
                    if (state.cameraHealth != DeviceHealth.OK) {
                        Text(
                            stringResource(R.string.baby_preview_waiting),
                            color = Color.White,
                            modifier = Modifier.background(Color(0x99000000), MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
                Text(stringResource(R.string.baby_preview_desc), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** The preview renderer; attached to the baby service only while the activity is started. */
@Composable
private fun PreviewRenderer(egl: EglBase.Context) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        factory = { ctx: Context ->
            SurfaceViewRenderer(ctx).apply {
                init(egl, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                // The frames are un-mirrored like the parents get them: no mirror here either.
                setMirror(false)
                setEnableHardwareScaler(true)
            }.also { renderer = it }
        },
        onRelease = { r ->
            BabyService.clearPreview(r)
            r.release()
        },
        modifier = Modifier.fillMaxSize(),
    )
    val r = renderer
    DisposableEffect(lifecycleOwner, r) {
        if (r == null) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> BabyService.setPreview(r)
                Lifecycle.Event.ON_STOP -> BabyService.clearPreview(r)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            BabyService.clearPreview(r)
        }
    }
}

/** Parent screen: the baby's camera and a "Switch camera" button (only if the baby can switch). */
@Composable
internal fun ParentCameraControl(state: ParentState, onSwitch: () -> Unit) {
    val cams = state.babyStatus?.cameras ?: return
    if (!state.babyCameraSwitch) return
    val words = cameraWords()
    val current = labelOf(cams, cams.current, words, stringResource(R.string.camera_unknown))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val line = stringResource(R.string.parent_camera_line, current)
            Text(
                if (cams.switching) "$line · ${stringResource(R.string.camera_switching)}" else line,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            if (cams.list.size > 1) {
                OutlinedButton(onClick = onSwitch) { Text(stringResource(R.string.parent_camera_switch)) }
            }
        }
        CameraFailureText(cams)
    }
}
