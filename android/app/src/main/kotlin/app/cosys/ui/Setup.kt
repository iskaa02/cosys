package app.cosys.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.cosys.feature.NotificationMirror

/** What the phone still needs before every feature works. Re-checked whenever the app comes back to the front. */
data class Setup(
    val notifications: Boolean,
    val nearby: Boolean,
    val listener: Boolean,
    val battery: Boolean,
    /** True unless the phone has room for two SIMs and Cosys can't list them yet. */
    val sims: Boolean = true,
) {
    val complete get() = notifications && nearby && listener && battery && sims

    companion object {
        /** Bluetooth to reach the Mac without Wi-Fi, and local network (Android 17+) to reach it over Wi-Fi or the hotspot. */
        val NEARBY = arrayOf(
            Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT, "android.permission.ACCESS_LOCAL_NETWORK",
        )

        fun check(ctx: Context): Setup {
            fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            val listeners = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
            return Setup(
                notifications = granted(Manifest.permission.POST_NOTIFICATIONS),
                nearby = NEARBY.all(::granted),
                listener = listeners.contains(ComponentName(ctx, NotificationMirror::class.java).flattenToString()),
                battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
                sims = ctx.getSystemService(android.telephony.TelephonyManager::class.java).activeModemCount < 2 ||
                    granted(Manifest.permission.READ_PHONE_STATE),
            )
        }

        fun listenerSettings(ctx: Context) = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(ctx, NotificationMirror::class.java).flattenToString())

        fun batterySettings(ctx: Context) =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    }
}

@Composable
fun rememberSetup(): Setup {
    val ctx = LocalContext.current
    var setup by remember { mutableStateOf(Setup.check(ctx)) }
    LifecycleResumeEffect(Unit) {
        setup = Setup.check(ctx)
        onPauseOrDispose { }
    }
    return setup
}
