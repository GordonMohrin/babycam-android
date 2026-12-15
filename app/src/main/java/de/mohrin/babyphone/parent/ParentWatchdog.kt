package de.mohrin.babyphone.parent

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.Notifications
import de.mohrin.babyphone.Prefs
import de.mohrin.babyphone.R
import de.mohrin.babyphone.diag.DiagLog

/**
 * Edge detector for a heartbeat that must keep coming (pure, unit-tested). [update] returns
 * [Edge.STALLED] once when the beat is older than the threshold, [Edge.RESUMED] once when it
 * comes back.
 */
class StallWatch(private val thresholdMs: Long) {
    enum class Edge { NONE, STALLED, RESUMED }

    var stalled = false
        private set

    fun update(nowMs: Long, lastBeatMs: Long, thresholdOverrideMs: Long = thresholdMs): Edge {
        val isStalled = nowMs - lastBeatMs > thresholdOverrideMs
        return when {
            isStalled && !stalled -> { stalled = true; Edge.STALLED }
            !isStalled && stalled -> { stalled = false; Edge.RESUMED }
            else -> Edge.NONE
        }
    }
}

/** What the watchdog alarm does when it fires (pure). */
object WatchdogPolicy {
    /** The running service writes its heartbeat at least this often. */
    const val HEARTBEAT_EVERY_MS = 15_000L
    /** A heartbeat older than this means the parent service is gone. */
    const val STALE_MS = 60_000L

    enum class Decision { NOTHING, RESCHEDULE, RESTART }

    /**
     * @param heartbeatMs elapsedRealtime of the last heartbeat (0 = none); a value in the future
     *   means the phone rebooted since, which also counts as stale.
     */
    fun decide(active: Boolean, heartbeatMs: Long, nowMs: Long): Decision = when {
        !active -> Decision.NOTHING
        heartbeatMs <= 0L || heartbeatMs > nowMs || nowMs - heartbeatMs > STALE_MS -> Decision.RESTART
        else -> Decision.RESCHEDULE
    }
}

/**
 * Second line of defence behind START_STICKY: an AlarmManager alarm (survives the process) that
 * checks every [INTERVAL_MS] (inexact, while-idle; in Doze it may come later) whether the parent
 * service still writes its heartbeat. If not, it tries to start the service again; if Android
 * refuses that (background start limits), it posts a loud notification "monitoring stopped",
 * because a parent unit that silently stopped looks exactly like a quiet night.
 */
object ParentWatchdog {
    private const val TAG = "ParentWatchdog"
    const val INTERVAL_MS = 60_000L

    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        try {
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS,
                pendingIntent(context),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "scheduling the watchdog failed", e)
        }
    }

    fun cancel(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
        } catch (e: RuntimeException) {
            Log.w(TAG, "cancelling the watchdog failed", e)
        }
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 7,
        Intent(context, ParentWatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Loud "monitoring stopped" notification; the sound repeats until it is opened. */
    fun notifyStopped(context: Context, reason: String, silent: Boolean) {
        DiagLog.log("ALARM", "parent unit is not monitoring any more: $reason")
        Notifications.post(
            context, Notifications.ID_STOPPED,
            Notifications.buildSoundAlarm(
                context,
                context.getString(R.string.stopped_notif_title),
                context.getString(R.string.stopped_notif_text, reason),
                silent = silent, ongoing = false,
            ),
        )
    }
}

class ParentWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = Prefs(context)
        when (WatchdogPolicy.decide(prefs.parentActive, prefs.parentHeartbeat, SystemClock.elapsedRealtime())) {
            WatchdogPolicy.Decision.NOTHING -> Unit
            WatchdogPolicy.Decision.RESCHEDULE -> ParentWatchdog.schedule(context)
            WatchdogPolicy.Decision.RESTART -> {
                DiagLog.log("APP", "watchdog: parent unit heartbeat stale, restarting it")
                ParentWatchdog.schedule(context)
                if (!ParentService.restore(context)) {
                    ParentWatchdog.notifyStopped(
                        context, context.getString(R.string.stopped_reason_system), prefs.parentSilentAlarm,
                    )
                }
            }
        }
    }
}
