package app.cosys.feature

import android.app.Notification
import android.Manifest
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.StatusBarNotification
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import app.cosys.core.Hub
import org.json.JSONArray
import org.json.JSONObject

/**
 * Incoming calls for the Mac, from the dialer's call notification (no phone permissions needed). Calls are sent
 * whatever the mirroring allowlist says; the Mac decides whether to show them. The notification's own actions
 * (Answer, Decline) run through notif_act, like any mirrored notification.
 *
 * Samsung's dialer (One UI) posts a custom-view notification on its "Ongoing_call" channel even while ringing:
 * no CallStyle and no recognizable Answer button. So with READ_PHONE_STATE, the SIMs' call state decides too, and
 * a call-state listener re-sends the call when it's answered in case the dialer doesn't repost.
 */
object CallWatch {
    @Volatile private var key: String? = null
    @Volatile private var last: JSONObject? = null
    @Volatile private var lastSbn: StatusBarNotification? = null
    private var app: Context? = null
    private var listening = false

    fun start(ctx: Context) { app = ctx.applicationContext; listen() }

    private fun hasPhoneState() = app?.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    private fun telecomRinging(): Boolean {
        val c = app ?: return false
        if (!hasPhoneState()) return false
        // Every SIM: an incoming call on the second SIM rings on its own subscription.
        return runCatching<Boolean> {
            val tm = c.getSystemService(TelephonyManager::class.java)
            val subs = c.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }
            val tms = subs.map { tm.createForSubscriptionId(it) }.ifEmpty { listOf(tm) }
            val states = tms.map { runCatching { it.callStateForSubscription }.getOrElse { e -> android.util.Log.w("CosysCalls", "call state", e); -1 } }
            android.util.Log.i("CosysCalls", "SIM call states " + states + " (subs " + subs + ")")
            states.any { it == TelephonyManager.CALL_STATE_RINGING }
        }.onFailure { android.util.Log.w("CosysCalls", "call state", it) }.getOrDefault(false)
    }

    /** Re-reads the call notification when the call state changes (ringing → answered). Needs READ_PHONE_STATE. */
    private fun listen() {
        val c = app ?: return
        if (listening || !hasPhoneState()) return
        runCatching {
            c.getSystemService(TelephonyManager::class.java).registerTelephonyCallback(c.mainExecutor,
                object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) { lastSbn?.let { posted(it) } }
                })
            listening = true
        }.onFailure { android.util.Log.w("CosysCalls", "call state listener", it) }
    }

    fun isCall(sbn: StatusBarNotification) = sbn.notification.category == Notification.CATEGORY_CALL

    fun posted(sbn: StatusBarNotification) {
        val n = sbn.notification
        val titles = n.actions?.map { it.title?.toString()?.lowercase().orEmpty() }.orEmpty()
        listen()
        lastSbn = sbn
        val ringing = when (n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)) {
            Notification.CallStyle.CALL_TYPE_INCOMING -> true
            // Samsung marks its call notification ONGOING (with only "Hang up") even while ringing: the SIMs' call state decides.
            Notification.CallStyle.CALL_TYPE_ONGOING, Notification.CallStyle.CALL_TYPE_SCREENING -> telecomRinging()
            // Not a CallStyle notification: the SIMs' call state, or an Answer button means it's ringing.
            else -> telecomRinging() || titles.any { "answer" in it || "accept" in it || "رد" in it }
        }
        val person = n.extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
        val name = person?.name?.toString() ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "Unknown caller"
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val number = person?.uri?.takeIf { it.startsWith("tel:") }?.removePrefix("tel:")?.let { android.net.Uri.decode(it) }.orEmpty()
        // The dialer's chronometer starts when the call connects.
        val since = if (!ringing && n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) n.`when` else 0L
        val actions = JSONArray()
        n.actions?.forEachIndexed { i, a -> if (ringing) actions.put(JSONObject().put("i", i).put("title", a.title?.toString().orEmpty())) }
        val msg = JSONObject().put("t", "call").put("state", if (ringing) "ringing" else "active")
            .put("key", sbn.key).put("name", name).put("text", text).put("actions", actions)
            .put("number", number).put("since", since)
        android.util.Log.i("CosysCalls", "call notification raw: channel " + n.channelId + ", fullScreen " + (n.fullScreenIntent != null) +
            ", callType " + n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0) + ", titles " + titles + ", ringing " + ringing)
        if (last?.toString() == msg.toString()) return
        android.util.Log.i("CosysCalls", "call notification: " + msg.optString("state") + ", actions " +
            (0 until actions.length()).joinToString { actions.getJSONObject(it).optString("title") } + ", number " + number.isNotEmpty() + ", since " + (since > 0))
        key = sbn.key
        last = msg
        Hub.send(msg)
    }

    fun removed(sbn: StatusBarNotification) {
        if (sbn.key != key) return
        key = null
        lastSbn = null
        last = null
        Hub.send(JSONObject().put("t", "call").put("state", "ended").put("key", sbn.key))
    }

    /** For a new session: the Mac should know about a call already in progress. */
    fun resend() { last?.let { Hub.send(it) } }
}
