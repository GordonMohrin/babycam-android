package de.mohrin.babyphone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import de.mohrin.babyphone.baby.BabyService
import de.mohrin.babyphone.pairing.BabyPairing
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.parent.ParentMotion
import de.mohrin.babyphone.parent.ParentService
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.rtc.CameraChoice
import de.mohrin.babyphone.rtc.SyntheticScene

import de.mohrin.babyphone.ui.BabyScreen
import de.mohrin.babyphone.ui.BabyphoneTheme
import de.mohrin.babyphone.ui.DiagnosticsScreen
import de.mohrin.babyphone.ui.ParentScreen
import de.mohrin.babyphone.ui.StartScreen

enum class Screen { START, BABY, PARENT, DIAGNOSTICS }

/**
 * Single activity. Test hooks (debug builds only, ignored in release):
 * ```
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --es role baby --ez synthetic true [--ez silentAlarm true] [--ei simulateMicFail 30]
 *     [--es gravity "-9.8,0,0"] [--ez darkRoom true]
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --es role parent --es host 10.0.2.16 [--ei port 47900]
 *     [--ez silentAlarm true] [--ez blockRtcAudio true] [--ez audioOnly true]
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --es lookback back|back5|fwd5|fwd|live|trim   (running parent unit)
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --ei brightness 0..10           (running parent unit)
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --es camera <id|next>           (running baby or parent unit)
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --ez motion true [--es motionSens low|medium|high]
 *     [--es motionArea "x,y,w,h"|full]                                                 (parent unit, also with role parent)
 * adb shell am start -n de.mohrin.babyphone/.MainActivity --es role baby --ez synthetic true --ez brokenCamera true
 * ```
 */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var screen by mutableStateOf(Screen.START)
    private var permissionProblem by mutableStateOf(false)
    private var pendingSynthetic = false
    /** The baby unit starts on standby (button "Start on standby", debug `--ez standby true`). */
    private var pendingStandby = false
    /** Debug test hook: alarm logic runs, but without sound and vibration (real-phone tests). */
    private var silentAlarm = false
    /** Debug test hooks (see the class comment). */
    private var blockRtcAudio = false
    private var simulateMicFail = 0
    private var gravity: String? = null
    private var darkRoom = false
    private var brokenCamera = false
    /** The baby notification's Stop opened the app: the baby screen asks for confirmation. */
    private var confirmBabyStop by mutableStateOf(false)
    /** Where "Back" on the diagnostics screen returns to. */
    private var diagReturn = Screen.START

    private val babyPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onBabyPermissionsResult() }
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = Prefs(this)
        volumeControlStream = AudioManager.STREAM_MUSIC
        screen = savedInstanceState?.getString(KEY_SCREEN)?.let { runCatching { Screen.valueOf(it) }.getOrNull() }
            ?: initialScreen()

        setContent {
            BabyphoneTheme {
                val babyState by BabyService.state.collectAsStateWithLifecycle()
                val parentState by ParentService.state.collectAsStateWithLifecycle()
                val babyPairing by BabyPairing.get(this).state.collectAsStateWithLifecycle()
                when (screen) {
                    Screen.START -> StartScreen(
                        lastRole = prefs.lastRole,
                        babyStoppedAtMs = parentState.babyStoppedAtWallMs.takeIf { parentState.stoppedByBaby && !parentState.running },
                        onBaby = { requestBabyStart(synthetic = false) },
                        onParent = { openParent() },
                    )
                    Screen.BABY -> {
                        BackHandler {
                            if (babyState.running) moveTaskToBack(true) else screen = Screen.START
                        }
                        BabyScreen(
                            state = babyState,
                            permissionProblem = permissionProblem,
                            onStart = { standby ->
                                pendingStandby = standby
                                requestBabyStart(pendingSynthetic)
                            },
                            onStop = { BabyService.stop(this) },
                            onBack = { screen = Screen.START },
                            onOpenSettings = { openAppSettings() },
                            onDiagnostics = { openDiagnostics() },
                            onBeepChange = {
                                prefs.nobodyBeep = it
                                BabyService.settingsChanged(this)
                            },
                            onMinutesChange = {
                                prefs.nobodyMinutes = it
                                BabyService.settingsChanged(this)
                            },
                            confirmStopRequested = confirmBabyStop,
                            onConfirmStopShown = { confirmBabyStop = false },
                            onSelectCamera = { BabyService.selectCamera(this, it) },
                            pairing = babyPairing,
                            onNewCode = { BabyPairing.get(this).newCode() },
                            onRemovePairings = { BabyPairing.get(this).removeAll() },
                            onMonitor = { BabyService.setMonitoring(this, it) },
                        )
                    }
                    Screen.PARENT -> {
                        BackHandler {
                            if (parentState.running) moveTaskToBack(true) else screen = Screen.START
                        }
                        ParentScreen(
                            state = parentState,
                            initialHost = prefs.lastHost,
                            onConnect = { host, port, name -> startParent(host, port, name) },
                            onStop = { ParentService.stop(this) },
                            onBack = { screen = Screen.START },
                            onAudioOnlyChange = {
                                prefs.audioOnly = it
                                ParentService.setAudioOnly(this, it)
                            },
                            onDiagnostics = { openDiagnostics() },
                            onBrightnessChange = { ParentService.setBrightness(this, it) },
                            onCameraSwitch = { ParentService.selectCamera(this, CameraChoice.NEXT) },
                            onPairCode = { ParentService.submitPairCode(this, it) },
                            onMonitor = { ParentService.setMonitoring(this, it) },
                        )
                    }
                    Screen.DIAGNOSTICS -> {
                        BackHandler { screen = diagReturn }
                        DiagnosticsScreen(onShare = { shareDiagnostics() }, onBack = { screen = diagReturn })
                    }
                }
            }
        }
        if (savedInstanceState == null) {
            handleStopIntent(intent)
            handleTestIntent(intent)
        }
    }

    override fun onStart() {
        super.onStart()
        // The motion alert pauses as "app in the background" instead of "no picture" while stopped.
        ParentMotion.foreground = true
        // A parent unit that Android killed (and could not restart in the background) resumes as
        // soon as the user opens the app: a start from the foreground is always allowed.
        if (prefs.parentActive && prefs.lastRole == UnitRole.PARENT &&
            !ParentService.state.value.running && !BabyService.state.value.running
        ) {
            Log.i(TAG, "resuming the parent unit that was ended by the system")
            if (ParentService.restore(this)) screen = Screen.PARENT
        }
    }

    override fun onStop() {
        ParentMotion.foreground = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStopIntent(intent)
        handleTestIntent(intent)
    }

    /** Stop in the baby unit's notification: show the baby screen with the confirmation dialog. */
    private fun handleStopIntent(intent: Intent?) {
        if (intent?.action != ACTION_CONFIRM_BABY_STOP) return
        if (!BabyService.state.value.running) return
        screen = Screen.BABY
        confirmBabyStop = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_SCREEN, screen.name)
    }

    private fun initialScreen(): Screen = when {
        BabyService.state.value.running -> Screen.BABY
        ParentService.state.value.running -> Screen.PARENT
        else -> Screen.START
    }

    /** Debug hook: one [SyntheticScene] command; the result goes to the stats and diagnostics logs. */
    private fun syntheticSceneCommand(cmd: String) {
        val result = SyntheticScene.command(cmd)
        val running = BabyService.state.value.running
        val line = "synthScene cmd=\"$cmd\" result=\"$result\" babyRunning=$running ${SyntheticScene.stats()}"
        StatsLog.line(line)
        DiagLog.log("SCENE", line)
    }

    /** Debug-only auto start, so emulator tests need no taps. */
    private fun handleTestIntent(intent: Intent?) {
        if (intent == null || !BuildConfig.DEBUG) return
        // Look-back on a running parent unit: --es lookback back|back5|fwd5|fwd|live|trim (no role needed).
        intent.getStringExtra("lookback")?.let { cmd ->
            Log.i(TAG, "test intent: lookback=$cmd")
            ParentService.lookbackCommand(this, cmd)
        }
        // Brightness slider on a running parent unit: --ei brightness 0..10 (no role needed).
        if (intent.hasExtra("brightness")) {
            val level = intent.getIntExtra("brightness", 0)
            Log.i(TAG, "test intent: brightness=$level")
            ParentService.setBrightness(this, level, source = "debug")
        }
        // Monitoring / standby on a running unit: --ez monitor true|false (baby: directly; parent: asks the baby).
        if (intent.hasExtra("monitor") && intent.getStringExtra("role") == null) {
            val on = intent.getBooleanExtra("monitor", true)
            Log.i(TAG, "test intent: monitor=$on")
            when {
                BabyService.state.value.running -> BabyService.setMonitoring(this, on)
                ParentService.state.value.running -> ParentService.setMonitoring(this, on)
                else -> Log.w(TAG, "monitor hook: no unit running")
            }
        }
        // Pairing: parent --es pairCode ABCD (running parent unit); baby --es pairing newCode|removeAll.
        if (intent.getStringExtra("role") == null) {
            intent.getStringExtra("pairCode")?.let { ParentService.submitPairCode(this, it) }
        }
        when (intent.getStringExtra("pairing")) {
            "newCode" -> BabyPairing.get(this).newCode()
            "removeAll" -> BabyPairing.get(this).removeAll()
            "forgetBabies" -> de.mohrin.babyphone.pairing.ParentPairing.forgetAll(this)
        }
        // Camera switch on a running unit: --es camera <id|next> (baby: directly; parent: asks the baby).
        intent.getStringExtra("camera")?.let { cam ->
            Log.i(TAG, "test intent: camera=$cam")
            when {
                BabyService.state.value.running -> BabyService.selectCamera(this, cam, by = "debug")
                ParentService.state.value.running -> ParentService.selectCamera(this, cam, source = "debug")
                else -> Log.w(TAG, "camera hook: no unit running")
            }
        }
        // Synthetic camera scenes (motion alert tests): --es scene still, --es motionCmd "move 0.4 0.4 0.2 0.2 4".
        // A baby start (role=baby) resets the scene first, so both can be given in one intent.
        if (intent.getStringExtra("role") == "baby") SyntheticScene.reset()
        intent.getStringExtra("scene")?.let { syntheticSceneCommand("scene $it") }
        intent.getStringExtra("motionCmd")?.let { syntheticSceneCommand(it) }
        // Parent motion alert settings: --ez motion true --es motionSens medium --es motionArea "0,0,0.5,1"
        // (after a parent start in the same intent, so the service exists when it arrives).
        val motionHook = intent.hasExtra("motion") || intent.hasExtra("motionSens") || intent.hasExtra("motionArea")
        val sendMotion = {
            val enabled = if (intent.hasExtra("motion")) intent.getBooleanExtra("motion", false) else null
            Log.i(TAG, "test intent: motion=$enabled sens=${intent.getStringExtra("motionSens")} area=${intent.getStringExtra("motionArea")}")
            ParentService.motionDebug(this, enabled, intent.getStringExtra("motionSens"), intent.getStringExtra("motionArea"))
        }
        val role = intent.getStringExtra("role")
        if (role == null) {
            if (motionHook) sendMotion()
            return
        }
        Log.i(TAG, "test intent: role=$role extras=${intent.extras?.keySet()}")
        when (role) {
            "baby" -> {
                silentAlarm = intent.getBooleanExtra("silentAlarm", false)
                simulateMicFail = intent.getIntExtra("simulateMicFail", 0)
                gravity = intent.getStringExtra("gravity")
                darkRoom = intent.getBooleanExtra("darkRoom", false)
                brokenCamera = intent.getBooleanExtra("brokenCamera", false)
                pendingStandby = intent.getBooleanExtra("standby", false)
                requestBabyStart(intent.getBooleanExtra("synthetic", false))
            }
            "parent" -> {
                openParent()
                silentAlarm = intent.getBooleanExtra("silentAlarm", false)
                blockRtcAudio = intent.getBooleanExtra("blockRtcAudio", false)
                if (intent.hasExtra("audioOnly")) prefs.audioOnly = intent.getBooleanExtra("audioOnly", false)
                val host = intent.getStringExtra("host")?.trim().orEmpty()
                val port = intent.getIntExtra("port", Protocol.DEFAULT_PORT)
                if (host.isNotEmpty()) startParent(host, port, "", pairCode = intent.getStringExtra("pairCode"))
            }
        }
        if (motionHook) sendMotion()
    }

    private fun requestBabyStart(synthetic: Boolean) {
        pendingSynthetic = synthetic
        prefs.lastRole = UnitRole.BABY
        screen = Screen.BABY
        val wanted = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = wanted.filterNot { granted(it) }
        if (missing.isEmpty()) startBaby() else babyPermissionLauncher.launch(missing.toTypedArray())
    }

    private fun onBabyPermissionsResult() {
        // Notifications are optional (the service still runs); camera + microphone are required.
        if (granted(Manifest.permission.CAMERA) && granted(Manifest.permission.RECORD_AUDIO)) {
            startBaby()
        } else {
            permissionProblem = true
        }
    }

    private fun startBaby() {
        permissionProblem = false
        BabyService.start(
            this, pendingSynthetic,
            silentAlarm = silentAlarm && BuildConfig.DEBUG,
            simulateMicFailS = if (BuildConfig.DEBUG) simulateMicFail else 0,
            gravity = if (BuildConfig.DEBUG) gravity else null,
            darkRoom = BuildConfig.DEBUG && darkRoom,
            brokenCamera = BuildConfig.DEBUG && brokenCamera,
            standby = pendingStandby,
        )
    }

    private fun openParent() {
        prefs.lastRole = UnitRole.PARENT
        screen = Screen.PARENT
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun startParent(host: String, port: Int, name: String, pairCode: String? = null) {
        prefs.lastHost = host
        ParentService.start(
            this, host, port, name,
            pairCode = pairCode,
            silentAlarm = silentAlarm && BuildConfig.DEBUG,
            audioOnly = prefs.audioOnly,
            blockRtcAudio = blockRtcAudio && BuildConfig.DEBUG,
        )
    }

    private fun openDiagnostics() {
        if (screen != Screen.DIAGNOSTICS) diagReturn = screen
        screen = Screen.DIAGNOSTICS
    }

    /** Builds the text file off the main thread, then opens the system share sheet. */
    private fun shareDiagnostics() {
        val role = if (diagReturn == Screen.BABY) "baby" else if (diagReturn == Screen.PARENT) "parent" else "-"
        Thread({
            val send = DiagLog.buildShareIntent(applicationContext, role)
            runOnUiThread {
                if (send == null) {
                    Toast.makeText(this, R.string.diag_share_failed, Toast.LENGTH_LONG).show()
                } else {
                    try {
                        startActivity(Intent.createChooser(send, getString(R.string.diag_share)))
                    } catch (e: android.content.ActivityNotFoundException) {
                        Toast.makeText(this, R.string.diag_share_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, "diag-share").start()
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_SCREEN = "screen"

        /** Notification action of the baby unit: open the app and ask before stopping. */
        const val ACTION_CONFIRM_BABY_STOP = "de.mohrin.babyphone.action.CONFIRM_BABY_STOP"
    }
}
