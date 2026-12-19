package app.cosys.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.Manifest
import android.content.pm.PackageManager
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import java.util.concurrent.Executors

/** Watches battery, network, signal and hotspot state and publishes them to [Hub.status]. */
class StatusMonitor(private val ctx: Context) {
    private val exec = Executors.newSingleThreadExecutor()
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val tm = ctx.getSystemService(TelephonyManager::class.java)
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val subs = ctx.getSystemService(SubscriptionManager::class.java)
    private var wifiLevel = -1
    /** One per active SIM, keyed by subscription id. Touched from several threads, so guarded by itself. */
    private val sims = mutableMapOf<Int, SimWatch>()

    /** Signal and network generation of one SIM. Display info is what the status bar shows (it says 5G for NR NSA). */
    private inner class SimWatch(val subId: Int, val slot: Int, val name: String, val tm: TelephonyManager) {
        @Volatile var level = -1
        @Volatile var type = ""
        private val full = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.DisplayInfoListener {
            override fun onSignalStrengthsChanged(s: SignalStrength) { level = s.level; publishNet() }
            override fun onDisplayInfoChanged(d: TelephonyDisplayInfo) { type = displayLabel(d); publishNet() }
        }
        private val signalOnly = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
            override fun onSignalStrengthsChanged(s: SignalStrength) { level = s.level; publishNet() }
        }
        private var registered: TelephonyCallback? = null

        fun start() {
            registered = runCatching { tm.registerTelephonyCallback(exec, full); full as TelephonyCallback }
                .recoverCatching { tm.registerTelephonyCallback(exec, signalOnly); signalOnly }.getOrNull()
        }
        fun stop() { registered?.let { runCatching { tm.unregisterTelephonyCallback(it) } } }

        fun status(dataSub: Int, only: Boolean) = SimStatus(
            sub = subId, slot = slot, name = name, carrier = tm.networkOperatorName.orEmpty(),
            // A SIM that isn't carrying data has no display info; its voice network is the next best thing.
            type = type.ifEmpty { if (hasPhoneState()) runCatching { typeLabel(tm.voiceNetworkType) }.getOrDefault("") else "" },
            signal = level, data = only || subId == dataSub,
        )
    }

    private val subsChanged = object : SubscriptionManager.OnSubscriptionsChangedListener() {
        override fun onSubscriptionsChanged() = watchSims()
    }
    private val dataSubChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = publishNet()
    }
    private var transport = "none"

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = onBattery(i)
    }
    private val ap = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = onAp(i)
    }
    private val tether = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = onTether(i, initial = isInitialStickyBroadcast)
    }
    private val netCb = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "wifi"
                else -> "none"
            }
            wifiLevel = if (transport == "wifi" && caps.signalStrength != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED)
                wm.calculateSignalLevel(caps.signalStrength).coerceIn(0, 4) else -1
            publishNet()
        }
        override fun onLost(network: Network) { transport = "none"; publishNet() }
    }

    fun start() {
        ctx.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let(::onBattery)
        // WIFI_AP_STATE_CHANGED isn't sticky on One UI 9 (nor on the emulator), so it only reports changes.
        // TETHER_STATE_CHANGED is sticky: it gives the state at start, when the hotspot may already be on.
        ctx.registerReceiver(ap, IntentFilter(AP_ACTION), Context.RECEIVER_EXPORTED)
        ctx.registerReceiver(tether, IntentFilter(TETHER_ACTION), Context.RECEIVER_EXPORTED)?.let { onTether(it, initial = true) }
        runCatching { cm.registerDefaultNetworkCallback(netCb) }
        watchSims()
        runCatching { subs.addOnSubscriptionsChangedListener(exec, subsChanged) }
        ctx.registerReceiver(dataSubChanged, IntentFilter("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED"), Context.RECEIVER_EXPORTED)
    }

    fun stop() {
        runCatching { ctx.unregisterReceiver(battery) }
        runCatching { ctx.unregisterReceiver(ap) }
        runCatching { ctx.unregisterReceiver(tether) }
        runCatching { cm.unregisterNetworkCallback(netCb) }
        runCatching { subs.removeOnSubscriptionsChangedListener(subsChanged) }
        runCatching { ctx.unregisterReceiver(dataSubChanged) }
        synchronized(sims) { sims.values.forEach { it.stop() }; sims.clear() }
        exec.shutdown()
    }

    private fun onBattery(i: Intent) {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        // Battery protection (Samsung stops at 80-95%) reports "not charging" while plugged in.
        val full = plugged && (st == BatteryManager.BATTERY_STATUS_FULL || st == BatteryManager.BATTERY_STATUS_NOT_CHARGING || pct >= 100)
        Hub.status.value = Hub.status.value.copy(battery = pct, charging = plugged, full = full)
    }

    private fun onAp(i: Intent) {
        val s = when (i.getIntExtra("wifi_state", -1)) {
            10 -> "disabling"; 11 -> "off"; 12 -> "enabling"; 13 -> "on"; 14 -> "failed"; else -> "unknown"
        }
        Hub.status.value = Hub.status.value.copy(hotspot = s)
    }

    /**
     * The list of tethered interfaces. Read in full only for the sticky state at start; after that the AP
     * broadcast reports the changes (tethering lists the interface a moment after the AP reports it, so mixing
     * the two later on would make the state flicker).
     */
    private fun onTether(i: Intent, initial: Boolean) {
        val active = i.getStringArrayListExtra(EXTRA_ACTIVE_TETHER).orEmpty()
        val wifiOn = active.any { WIFI_IFACE.matches(it) }
        val cur = Hub.status.value.hotspot
        val next = when {
            initial -> if (wifiOn) "on" else "off"
            cur == "unknown" && wifiOn -> "on"
            else -> return
        }
        Hub.status.value = Hub.status.value.copy(hotspot = next)
    }

    private fun hasPhoneState() = ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /**
     * Watches every active SIM. Listing them needs READ_PHONE_STATE ("Phone"); without it only the data SIM is
     * watched, which is all a single-SIM phone has anyway. Called again when SIMs change or the permission is granted.
     */
    fun watchSims() {
        data class Sub(val id: Int, val slot: Int, val name: String)
        val listed: List<Sub> = if (hasPhoneState()) runCatching {
            subs.activeSubscriptionInfoList.orEmpty().map { Sub(it.subscriptionId, it.simSlotIndex, it.displayName?.toString().orEmpty()) }
        }.getOrDefault(emptyList()) else emptyList()
        val list = listed.ifEmpty {
            val d = SubscriptionManager.getDefaultDataSubscriptionId()
            listOf(Sub(if (d == SubscriptionManager.INVALID_SUBSCRIPTION_ID) -1 else d, 0, ""))
        }
        synchronized(sims) {
            // Rebuilt when a SIM is renamed or moves to another slot too, so the Mac shows the right name and slot.
            (sims.keys - list.map { it.id }.toSet()).forEach { sims.remove(it)?.stop() }
            for (s in list) if (sims[s.id]?.let { it.name != s.name || it.slot != s.slot } != false) {
                sims.remove(s.id)?.stop()
                val t = if (s.id >= 0) tm.createForSubscriptionId(s.id) else tm
                sims[s.id] = SimWatch(s.id, s.slot, s.name, t).also { it.start() }
            }
        }
        publishNet()
    }

    @Synchronized
    private fun publishNet() {
        val dataSub = SubscriptionManager.getDefaultDataSubscriptionId()
        val simList = synchronized(sims) { sims.values.map { it.status(dataSub, sims.size == 1) } }.sortedBy { it.slot }
        val dataSim = simList.firstOrNull { it.data }
        val signal = if (transport == "wifi") wifiLevel else dataSim?.signal ?: -1
        Hub.status.value = Hub.status.value.copy(
            net = transport, signal = signal, carrier = dataSim?.carrier ?: tm.networkOperatorName.orEmpty(), sims = simList,
        )
    }

    private fun displayLabel(d: TelephonyDisplayInfo): String = when (d.overrideNetworkType) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "LTE+"
        else -> typeLabel(d.networkType)
    }

    private fun typeLabel(t: Int): String = when (t) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_EVDO_0,
        TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD,
        TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_CDMA,
        TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_IDEN, TelephonyManager.NETWORK_TYPE_GSM -> "2G"
        else -> ""
    }

    companion object {
        const val AP_ACTION = "android.net.wifi.WIFI_AP_STATE_CHANGED"
        const val TETHER_ACTION = "android.net.conn.TETHER_STATE_CHANGED"
        /** ConnectivityManager.EXTRA_ACTIVE_TETHER (hidden): names of the interfaces being tethered. */
        const val EXTRA_ACTIVE_TETHER = "tetherArray"
        /** Wi-Fi hotspot interfaces, from the tethering config's tetherableWifiRegexs on the phone. */
        private val WIFI_IFACE = Regex("(ap_br_)?(s?wlan|softap|ap)\\d+")
    }
}
