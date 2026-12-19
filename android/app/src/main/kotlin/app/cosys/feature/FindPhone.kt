package app.cosys.feature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import app.cosys.R
import app.cosys.service.CosysService

/** "Find my phone": rings at full alarm volume, even on silent, until stopped or for a minute. */
object FindPhone {
    private const val CHANNEL = "find_phone"
    private const val NOTIF_ID = 4201
    private var player: MediaPlayer? = null
    private var savedVolume = -1
    private val main = Handler(Looper.getMainLooper())

    fun createChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Find my phone", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                description = "Shown while your Mac is ringing this phone"
            }
        )
    }

    fun start(ctx: Context) = main.post {
        if (player != null) return@post
        val am = ctx.getSystemService(AudioManager::class.java)
        savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(ctx, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0)
        )
        val stop = PendingIntent.getService(
            ctx, 7, Intent(ctx, CosysService::class.java).setAction(CosysService.ACTION_STOP_RING), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_ring_volume)
            .setContentTitle("Your Mac is ringing this phone")
            .setContentText("Tap to stop")
            .setContentIntent(stop)
            .setDeleteIntent(stop)
            .addAction(Notification.Action.Builder(null, "Found it", stop).build())
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        main.postDelayed({ stop(ctx) }, 60_000)
    }

    fun stop(ctx: Context) = main.post {
        main.removeCallbacksAndMessages(null)
        player?.runCatching { stop(); release() }
        player = null
        ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator?.cancel()
        if (savedVolume >= 0) {
            ctx.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0)
            savedVolume = -1
        }
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
    }
}
