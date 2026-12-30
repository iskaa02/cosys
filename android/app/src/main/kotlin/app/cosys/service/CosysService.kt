package app.cosys.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.cosys.R
import app.cosys.core.Hub
import app.cosys.core.LinkPhase
import app.cosys.core.LinkState
import app.cosys.core.MacInfo
import app.cosys.core.PairRequest
import app.cosys.core.PairWindow
import app.cosys.core.StatusMonitor
import app.cosys.core.Store
import app.cosys.feature.AppLinks
import app.cosys.feature.ClipSendActivity
import app.cosys.feature.FindPhone
import app.cosys.feature.HotspotTrigger
import app.cosys.feature.NotificationMirror
import app.cosys.feature.Transfers
import app.cosys.feature.MacAlerts
import app.cosys.feature.MediaBridge
import app.cosys.feature.CallWatch
import app.cosys.feature.Calls
import app.cosys.feature.Messages
import app.cosys.net.BleServer
import app.cosys.net.TcpServer
import app.cosys.proto.Pipe
import app.cosys.proto.SecureChannel
import app.cosys.proto.b64
import app.cosys.ui.MainActivity
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Keeps Cosys reachable: listens over TCP and BLE, runs the handshake, holds the one active Mac session and
 * dispatches its messages. Runs as a connectedDevice foreground service with a minimal, silent notification.
 */
class CosysService : LifecycleService() {
    private lateinit var store: Store
    private var tcp: TcpServer? = null
    private var ble: BleServer? = null
    private var monitor: StatusMonitor? = null
    @Volatile private var active: Session? = null
    private val main = Handler(Looper.getMainLooper())

    private val deviceName: String
        get() = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL

    /** One authenticated connection to a Mac. */
    inner class Session(val ch: SecureChannel) {
        private val out = Executors.newSingleThreadExecutor()
        @Volatile var lastRx = System.currentTimeMillis()
        @Volatile var closed = false
        val iconsSent = mutableSetOf<String>()

        fun send(msg: JSONObject): Boolean {
            if (closed) return false
            out.execute { runCatching { ch.send(msg) }.onFailure { close() } }
            return true
        }

        fun sendRaw(bytes: ByteArray): Boolean {
            if (closed) return false
            out.execute { runCatching { ch.sendRaw(bytes) }.onFailure { close() } }
            return true
        }

        val files = Transfers.Link(ch.transport, ::send, ::sendRaw)
        val apps = AppLinks(ch.transport, ::send, ::sendRaw)

        fun close() {
            if (closed) return
            closed = true
            out.shutdown()
            ch.close()
        }
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        store = Store.get(this)
        Transfers.init(this)
        Calls.init(this)
        Messages.init(this)
        createChannels()
        startForeground(NOTIF_ID, buildNotification(Hub.link.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        Hub.link.value = LinkState(LinkPhase.Waiting)

        val fp = store.identity.fingerprint
        tcp = TcpServer(this, deviceName, fp, ::handlePipe).also { runCatching { it.start() }.onFailure { e -> Log.e(TAG, "tcp", e) } }
        startBle()
        registerReceiver(btState, android.content.IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED))
        monitor = StatusMonitor(this).also { it.start() }

        lifecycleScope.launch {
            combine(Hub.status, store.hotspot) { _, _ -> }.debounce(400).collect { sendStatus() }
        }
        // Forgetting a Mac on the phone also ends its current session; it then gets refused when it reconnects.
        lifecycleScope.launch {
            store.peers.collect { peers ->
                val s = active ?: return@collect
                if (peers.none { it.key == b64(s.ch.peerStatic) }) s.close()
            }
        }
        lifecycleScope.launch {
            Hub.link.collect { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(it)) }
        }
    }

    private fun startBle() {
        ble?.stop()
        ble = BleServer(this, store.identity.fingerprint, ::handlePipe).takeIf { it.start() }
    }

    /** Turning Bluetooth off kills the L2CAP server socket, so rebuild the BLE server when it comes back on. */
    private val btState = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            when (i.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1)) {
                android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF -> { ble?.stop(); ble = null }
                android.bluetooth.BluetoothAdapter.STATE_ON -> startBle()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP_RING -> FindPhone.stop(this)
            ACTION_REFRESH -> { if (ble == null) startBle(); monitor?.watchSims(); Calls.publishHeadsets(force = true); Messages.observe() }
            Transfers.ACTION_CANCEL -> intent.getStringExtra(Transfers.EXTRA_ID)?.let(Transfers::cancel)
            Transfers.ACTION_USE_HOTSPOT -> if (!Transfers.useHotspot()) {
                android.widget.Toast.makeText(this, "Your Mac isn't connected", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        active?.close()
        runCatching { unregisterReceiver(btState) }
        tcp?.stop(); ble?.stop(); monitor?.stop()
        Hub.sender = null
        Hub.link.value = LinkState(LinkPhase.Starting)
        super.onDestroy()
    }

    // --- connections ---

    private fun handlePipe(pipe: Pipe) = thread(name = "cosys-session", isDaemon = true) {
        var pairing = false
        // A peer that stalls in the handshake mustn't hold the pairing slot.
        val stalled = Runnable { thread(isDaemon = true) { pipe.close() } }
        main.postDelayed(stalled, HANDSHAKE_MS)
        try {
            val ch = SecureChannel.respond(pipe, store.identity, deviceName) { h ->
                if (h.mode == "pair") PairWindow.begin().also { pairing = it } else store.isPaired(h.static)
            }
            main.removeCallbacks(stalled)
            if (ch.mode == "pair") {
                val paired = pair(ch)
                pairing = false
                PairWindow.end(paired)
                if (!paired) { ch.close(); return@thread }
            } else store.renamePeer(ch.peerStatic, ch.peerName)
            run(ch)
        } catch (e: Exception) {
            Log.i(TAG, "connection ended: ${e.message}")
            pipe.close()
        } finally {
            main.removeCallbacks(stalled)
            if (pairing) PairWindow.end(false)
        }
    }

    private fun pair(ch: SecureChannel): Boolean {
        val local = CompletableFuture<Boolean>()
        val remote = CompletableFuture<Boolean>()
        thread(isDaemon = true) {
            runCatching { remote.complete(ch.receive().optString("t") == "pair_ok") }.onFailure { remote.complete(false) }
        }
        remote.thenAccept { ok -> if (!ok) local.complete(false) }
        Hub.pairDecision = { local.complete(it) }
        Hub.pair.value = PairRequest(ch.peerName, ch.sas)
        notifyPairing(ch.peerName, ch.sas)
        try {
            val accepted = runCatching { local.get(2, TimeUnit.MINUTES) }.getOrDefault(false)
            if (!accepted) { runCatching { ch.send(JSONObject().put("t", "pair_no")) }; return false }
            ch.send(JSONObject().put("t", "pair_ok"))
            Hub.pair.value = Hub.pair.value?.copy(waitingForMac = true)
            val ok = runCatching { remote.get(2, TimeUnit.MINUTES) }.getOrDefault(false)
            if (ok) store.addPeer(ch.peerStatic, ch.peerName)
            return ok
        } finally {
            Hub.pair.value = null
            Hub.pairDecision = null
            getSystemService(NotificationManager::class.java).cancel(PAIR_NOTIF_ID)
        }
    }

    private fun run(ch: SecureChannel) {
        val s = Session(ch)
        active?.close()
        active = s
        MacInfo.clear()
        Hub.sender = s::send
        NotificationMirror.iconsSent.clear()
        Hub.link.value = LinkState(LinkPhase.Connected, ch.peerName, ch.transport)
        sendStatus()
        NotificationMirror.instance?.publishStatusBar(force = true)
        Transfers.attach(s.files)
        AppLinks.current = s.apps
        MediaBridge.publish(force = true)
        CallWatch.resend()
        Calls.publishHeadsets(force = true)
        val keepalive = thread(isDaemon = true) {
            try {
                while (!s.closed) {
                    Thread.sleep(20_000)
                    if (System.currentTimeMillis() - s.lastRx > 60_000) { s.close(); break }
                    s.send(JSONObject().put("t", "ping"))
                }
            } catch (_: InterruptedException) {}
        }
        try {
            while (!s.closed) {
                val raw = ch.receiveRaw()
                s.lastRx = System.currentTimeMillis()
                if (raw.isNotEmpty() && raw[0] == 1.toByte()) {
                    runCatching { Transfers.onChunk(s.files, raw) }.onFailure { Log.w(TAG, "chunk", it) }
                    continue
                }
                if (raw.isNotEmpty() && raw[0] == 2.toByte()) { s.apps.onData(raw); continue }
                val msg = JSONObject(String(raw))
                runCatching { dispatch(s, msg) }.onFailure { Log.w(TAG, "dispatch ${msg.optString("t")}", it) }
            }
        } catch (e: Exception) {
            Log.i(TAG, "session ended: ${e.message}")
        } finally {
            keepalive.interrupt()
            s.close()
            Transfers.detach(s.files)
            s.apps.close()
            if (AppLinks.current === s.apps) AppLinks.current = null
            if (active == null || active === s) MediaBridge.clearMac()
            if (active === s) {
                active = null
                Hub.sender = null
                MacInfo.clear()
                Hub.link.value = LinkState(LinkPhase.Waiting)
            }
        }
    }

    private fun dispatch(s: Session, m: JSONObject) {
        when (m.optString("t")) {
            "ping" -> s.send(JSONObject().put("t", "pong"))
            "hotspot" -> if (!HotspotTrigger.fire(this, m.optBoolean("on", true))) {
                s.send(JSONObject().put("t", "toast").put("text", "The hotspot is still switching. Try again in a moment."))
            }
            "get_hotspot_creds" -> {
                val (ssid, pass) = store.hotspot.value
                if (ssid.isBlank()) s.send(JSONObject().put("t", "toast").put("text", "Add your hotspot name and password in Cosys on your phone"))
                else s.send(JSONObject().put("t", "hotspot_creds").put("ssid", ssid).put("pass", pass))
            }
            "clip" -> {
                val text = m.optString("text")
                main.post {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("From ${s.ch.peerName}", text))
                }
            }
            "notif_rm" -> NotificationMirror.instance?.dismissFromMac(m.optString("key"))
            "notif_act" -> {
                val ok = NotificationMirror.instance?.act(m.optString("key"), m.optInt("i"), m.optString("reply").ifEmpty { null }) ?: false
                if (!ok) s.send(JSONObject().put("t", "toast").put("text", "That notification is no longer on your phone"))
            }
            "ring" -> if (m.optBoolean("on", true)) FindPhone.start(this) else FindPhone.stop(this)
            "sms_threads_get", "sms_thread_get", "sms_send" -> Messages.onMessage(m)
            "calls_get", "contacts_get", "contact_photo", "dial", "call_end", "call_answer" -> Calls.onMessage(m)
            "media_cmd" -> MediaBridge.command(m)
            "mac_media" -> MediaBridge.showMac(this, m)
            "mac_stats", "mac_awake", "mac_info" -> MacInfo.onMessage(m)
            "mac_alert" -> MacAlerts.show(this, m)
            "app_opened", "app_ack", "app_close" -> s.apps.onMessage(m)
            "app_push" -> AppLinks.push(this, m)
            "file_offer", "file_accept", "file_ack", "file_ok", "file_fail", "file_cancel" -> Transfers.onMessage(s.files, m)
        }
    }

    private fun sendStatus() {
        val s = active ?: return
        val (ssid, pass) = store.hotspot.value
        s.send(Hub.status.value.toJson(deviceName, Build.MODEL, ssid, ssid.isNotBlank() && pass.isNotBlank()))
    }

    // --- notifications ---

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_LINK, "Connection", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Keeps Cosys reachable from your Mac"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_PAIR, "Pairing", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "When a Mac asks to pair"
        })
        HotspotTrigger.createChannel(this)
        FindPhone.createChannel(this)
        MacAlerts.createChannel(this)
    }

    private fun buildNotification(state: LinkState): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CH_LINK)
            .setSmallIcon(R.drawable.ic_stat_cosys)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
        if (state.phase == LinkPhase.Connected) {
            val clip = PendingIntent.getActivity(
                this, 1, Intent(this, ClipSendActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
            )
            b.setContentTitle("Connected to ${state.peerName}")
                .setContentText("Over ${state.transport}")
                .addAction(Notification.Action.Builder(null, "Send clipboard", clip).build())
        } else {
            b.setContentTitle(if (store.peers.value.isEmpty()) "Ready to pair" else "Waiting for your Mac")
        }
        return b.build()
    }

    private fun notifyPairing(mac: String, code: String) {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(
            PAIR_NOTIF_ID,
            Notification.Builder(this, CH_PAIR)
                .setSmallIcon(R.drawable.ic_stat_cosys)
                .setContentTitle("Pair with $mac?")
                .setContentText("Code ${code.chunked(3).joinToString(" ")}. Tap to compare and confirm.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(120_000)
                .build(),
        )
    }

    companion object {
        const val ACTION_STOP_RING = "app.cosys.STOP_RING"
        const val ACTION_REFRESH = "app.cosys.REFRESH"
        private const val NOTIF_ID = 1
        private const val PAIR_NOTIF_ID = 2
        private const val HANDSHAKE_MS = 20_000L
        private const val CH_LINK = "link"
        private const val CH_PAIR = "pairing"
        private const val TAG = "Cosys"

        fun start(ctx: Context, action: String? = null) {
            ctx.startForegroundService(Intent(ctx, CosysService::class.java).setAction(action))
        }
    }
}
