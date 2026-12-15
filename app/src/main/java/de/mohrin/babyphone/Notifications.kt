package de.mohrin.babyphone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat

object Notifications {
    const val CHANNEL_RUNNING = "running"
    const val ID_BABY = 1
    const val ID_PARENT = 2
    const val ID_ALARM = 3
    const val CHANNEL_ALARM = "alarm"
    const val ID_WARNING = 4
    /** Baby battery low / too hot: default importance WITH the channel's (short) sound. */
    const val CHANNEL_WARNING = "warning"
    /**
     * Alarm WITH the channel's own looping sound (FLAG_INSISTENT): used when the app itself cannot
     * sound the alarm - the parent unit was stopped by the system or by a fatal error, or the
     * app's alarm tone could not be started.
     */
    const val CHANNEL_ALARM_SOUND = "alarm_sound"
    const val ID_STOPPED = 5
    /**
     * Normal (non-alarm) information without sound. No longer posted to ("baby unit was stopped"
     * now uses [CHANNEL_WARNING]); still created so existing installs keep a consistent list.
     */
    const val CHANNEL_INFO = "info"
    const val ID_BABY_STOPPED = 6

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_RUNNING,
            context.getString(R.string.channel_running),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_running_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
        // High importance (heads-up). No channel sound/vibration: the service plays its own
        // looping USAGE_ALARM tone and vibration, which also works with notifications blocked.
        val alarm = NotificationChannel(
            CHANNEL_ALARM,
            context.getString(R.string.channel_alarm),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_alarm_desc)
            setSound(null, null)
            enableVibration(false)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(alarm)
        val warning = NotificationChannel(
            CHANNEL_WARNING,
            context.getString(R.string.channel_warning),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_warning_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(warning)
        val alarmSound = NotificationChannel(
            CHANNEL_ALARM_SOUND,
            context.getString(R.string.channel_alarm_sound),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_alarm_sound_desc)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            setSound(
                uri,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 700, 400, 700, 400)
            setBypassDnd(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(alarmSound)
        // Default importance (in the shade, no heads-up), no channel sound.
        val info = NotificationChannel(
            CHANNEL_INFO,
            context.getString(R.string.channel_info),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.channel_info_desc)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(info)
    }

    /**
     * "The baby unit was stopped - nobody is monitoring now" on the parent: not an alarm, but it
     * must not go unnoticed. Heads-up on [CHANNEL_WARNING] (with its short sound unless [silent]),
     * stays in the shade until it is opened or swiped away. [silent] (debug test hook) = no sound.
     */
    fun buildStopNotice(context: Context, title: String, text: String, silent: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 6,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_WARNING)
            .setSmallIcon(R.drawable.ic_stat_babyphone)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFFF9A825.toInt())
            .setAutoCancel(true)
            .setContentIntent(open)
        if (silent) b.setSilent(true) else b.setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
        return b.build()
    }

    /**
     * Loud notification whose sound repeats until it is opened or dismissed (FLAG_INSISTENT),
     * on [CHANNEL_ALARM_SOUND]. [silent] (debug test hook) posts it without sound.
     */
    fun buildSoundAlarm(context: Context, title: String, text: String, silent: Boolean, ongoing: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 5,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_ALARM_SOUND)
            .setSmallIcon(R.drawable.ic_stat_babyphone)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFFC62828.toInt())
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(open)
        if (silent) {
            b.setSilent(true)
        } else {
            b.setDefaults(NotificationCompat.DEFAULT_VIBRATE)
            // Below API 26 there are no channels: set the sound on the notification itself.
            b.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioManager.STREAM_ALARM)
        }
        val n = b.build()
        if (!silent) n.flags = n.flags or Notification.FLAG_INSISTENT
        return n
    }

    /**
     * Baby-unit warning (battery low, too hot): one short notification sound (channel default),
     * no looping. [silent] (debug test hook) posts it without sound.
     */
    fun buildWarning(context: Context, title: String, text: String, silent: Boolean): Notification {
        val open = PendingIntent.getActivity(
            context, 4,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_WARNING)
            .setSmallIcon(R.drawable.ic_stat_babyphone)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFFF9A825.toInt())
            .setAutoCancel(true)
            .setContentIntent(open)
        if (silent) b.setSilent(true) else b.setDefaults(NotificationCompat.DEFAULT_SOUND)
        return b.build()
    }

    /** Heads-up alarm notification with a "Mute alarm" action (plain startService to [serviceClass]). */
    fun buildAlarm(
        context: Context,
        serviceClass: Class<out Service>,
        muteAction: String,
        title: String,
        text: String,
        muted: Boolean,
    ): Notification {
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_babyphone)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFFC62828.toInt())
            .setContentIntent(open)
        if (!muted) {
            val mute = PendingIntent.getService(
                context, 3,
                Intent(context, serviceClass).setAction(muteAction),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, context.getString(R.string.alarm_mute), mute)
        }
        return b.build()
    }

    /** Posts or replaces a notification; ignores a missing POST_NOTIFICATIONS permission. */
    fun post(context: Context, id: Int, notification: Notification) {
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(id, notification)
        } catch (_: SecurityException) {
        }
    }

    fun cancel(context: Context, id: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    fun build(
        context: Context,
        serviceClass: Class<out Service>,
        stopAction: String,
        title: String,
        text: String,
        /**
         * true (baby unit): "Stop" does not stop the service but opens the app with a
         * confirmation ([MainActivity.ACTION_CONFIRM_BABY_STOP]) - a stray tap must not end
         * the monitoring. false: plain startService with [stopAction].
         */
        confirmStopInApp: Boolean = false,
    ): Notification {
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = if (confirmStopInApp) {
            PendingIntent.getActivity(
                context, 7,
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_CONFIRM_BABY_STOP)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            PendingIntent.getService(
                context, 1,
                Intent(context, serviceClass).setAction(stopAction),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_babyphone)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.stop), stop)
            .build()
    }
}
