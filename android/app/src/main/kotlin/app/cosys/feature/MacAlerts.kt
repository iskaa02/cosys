package app.cosys.feature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.cosys.R
import app.cosys.ui.MainActivity
import org.json.JSONObject

/** Notifications about the Mac itself: too hot, full, low on battery, or done with something. */
object MacAlerts {
    private const val CHANNEL = "mac_alerts"
    private const val NOTIF_ID = 4300

    fun createChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Your Mac", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When your Mac needs attention, or finishes something while you're away from it"
            },
        )
    }

    fun show(ctx: Context, m: JSONObject) {
        val kind = m.optString("kind")
        val open = PendingIntent.getActivity(ctx, 8, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = m.optString("text")
        // A newer alert of a kind replaces the one before.
        ctx.getSystemService(NotificationManager::class.java).notify(
            kind, NOTIF_ID,
            Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_laptop_mac)
                .setContentTitle(m.optString("title"))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
