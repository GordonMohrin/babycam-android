package de.mohrin.babyphone.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.mohrin.babyphone.R
import kotlinx.coroutines.delay

/** How long the "long press to leave" hint stays visible on the dark screen. */
const val DARK_HINT_VISIBLE_MS = 6_000L

/** Window brightness while the screen is dark: as low as the system allows, never fully off. */
const val DARK_SCREEN_BRIGHTNESS = 0.01f

/**
 * Dark screen: a black full-screen cover for the baby unit. The screen stays on (camera, microphone and
 * the service keep running either way), but it shows nothing and is at minimum brightness, so the room
 * stays dark. A long press (not a tap: a toddler, a pocket) or the back gesture leaves it.
 */
@Composable
fun DarkScreen(onLeave: () -> Unit) {
    val view = LocalView.current
    val activity = view.context.findActivity()
    DisposableEffect(view) {
        val previousKeepOn = view.keepScreenOn
        val previousBrightness = activity?.window?.attributes?.screenBrightness
        view.keepScreenOn = true
        activity?.window?.let { w ->
            val lp = w.attributes
            lp.screenBrightness = DARK_SCREEN_BRIGHTNESS
            w.attributes = lp
        }
        onDispose {
            view.keepScreenOn = previousKeepOn
            activity?.window?.let { w ->
                val lp = w.attributes
                lp.screenBrightness = previousBrightness ?: android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                w.attributes = lp
            }
        }
    }
    BackHandler(onBack = onLeave)

    var hintShown by remember { mutableIntStateOf(1) } // counts up on each tap: restarts the timer
    var hintVisible by remember { mutableStateOf(true) }
    LaunchedEffect(hintShown) {
        hintVisible = true
        delay(DARK_HINT_VISIBLE_MS)
        hintVisible = false
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                onClick = { hintShown++ },
                onLongClick = onLeave,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (hintVisible) {
            Text(
                stringResource(R.string.dark_screen_hint),
                Modifier.padding(32.dp),
                color = Color(0xFF3A3A3A),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** True when the system may restrict this app in the background (battery optimisation is on). */
fun batteryOptimisationActive(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return !pm.isIgnoringBatteryOptimizations(context.packageName)
}

/** The system screen with the list of apps and their battery optimisation; needs no permission. */
fun batterySettingsIntent(context: Context): Intent {
    val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    val ok = list.resolveActivity(context.packageManager) != null
    return if (ok) list else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}

/**
 * Hint for the baby unit: some phones end background apps despite the notification. Shown only while the
 * optimisation is active for this app; it checks again each time the app comes back from the settings.
 */
@Composable
fun BatteryOptimisationCard() {
    val context = LocalContext.current
    var active by remember { mutableStateOf(batteryOptimisationActive(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) active = batteryOptimisationActive(context)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    if (!active || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.battery_opt_title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.battery_opt_text), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { runCatching { context.startActivity(batterySettingsIntent(context)) } }) {
                Text(stringResource(R.string.battery_opt_button))
            }
        }
    }
}
