package app.cosys.feature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import app.cosys.R

/**
 * Turns the hotspot on or off without privileged APIs: posts a notification containing a keyword that a
 * Samsung Modes and Routines routine reacts to ("If notification received from Cosys containing
 * CosysHotspotOn, then Mobile Hotspot on"; a second routine for CosysHotspotOff). The notification is
 * silent and removes itself after [holdMs]. The keywords must not be substrings of each other.
 */
object HotspotTrigger {
    const val KEYWORD_ON = "CosysHotspotOn"
    const val KEYWORD_OFF = "CosysHotspotOff"
    const val CHANNEL = "hotspot_trigger"

    fun createChannel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Hotspot trigger", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Shown for a few seconds so a Modes and Routines routine can switch the hotspot"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
    }

    /** Samsung's routine engine ignores a trigger posted while the previous routine still runs (about 1 s). */
    private const val COOLDOWN_MS = 3_000L
    @Volatile private var lastFire = 0L

    /** Returns false, doing nothing, if the previous trigger was under [COOLDOWN_MS] ago. */
    fun fire(ctx: Context, on: Boolean, holdMs: Long = 5_000): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (now - lastFire < COOLDOWN_MS) return false
            lastFire = now
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val keyword = if (on) KEYWORD_ON else KEYWORD_OFF
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_wifi_tethering)
            .setContentTitle(keyword)
            .setContentText(if (on) "$keyword: turning hotspot on" else "$keyword: turning hotspot off")
            .setTimeoutAfter(holdMs)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .build()
        // A fresh id each time, so the routine sees a new notification rather than an update.
        nm.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), n)
        return true
    }
}
