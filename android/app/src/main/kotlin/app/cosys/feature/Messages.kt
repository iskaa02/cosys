package app.cosys.feature

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import app.cosys.core.Hub
import app.cosys.core.Sims
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * SMS on the Mac (docs/PROTOCOL.md, "Messages"): conversations and threads read from the phone's SMS store when the
 * Mac asks, texts sent with SmsManager (the system saves them to the store, as it does for any app that isn't the
 * default SMS app), and a nudge to the Mac whenever the store changes. MMS and RCS chats aren't included.
 */
object Messages {
    private const val TAG = "CosysSms"
    private const val ACTION_SENT = "app.cosys.SMS_SENT"
    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS, Manifest.permission.READ_PHONE_STATE,
    )
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val requestCodes = AtomicInteger(1)
    private lateinit var app: Context
    private var observing = false

    fun granted(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        app.registerReceiver(sentReceiver, IntentFilter(ACTION_SENT), Context.RECEIVER_NOT_EXPORTED)
        observe()
    }

    /** Starts watching the SMS store once READ_SMS is granted (called again after the user allows it). */
    fun observe() {
        if (!::app.isInitialized || observing || !has(Manifest.permission.READ_SMS)) return
        observing = true
        app.contentResolver.registerContentObserver(Uri.parse("content://sms"), true, object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.removeCallbacks(changed)
                main.postDelayed(changed, 400)
            }
        })
    }

    private val changed = Runnable { if (Hub.connected) Hub.send(JSONObject().put("t", "sms_changed")) }

    fun onMessage(m: JSONObject) {
        if (!::app.isInitialized) return
        when (m.optString("t")) {
            "sms_threads_get" -> io.execute { Hub.send(threads()) }
            "sms_thread_get" -> io.execute { Hub.send(thread(m.optLong("thread"), m.optLong("before", 0))) }
            "sms_send" -> io.execute { send(m.optString("to"), m.optString("body"), m.optInt("sub", -1), m.optInt("slot", -1), m.optString("ref")) }
        }
    }

    private fun denied(t: String) = JSONObject().put("t", t).put("allowed", false).put("items", JSONArray())

    /** The newest message of each conversation, newest conversation first, with unread counts. */
    private fun threads(): JSONObject {
        if (!has(Manifest.permission.READ_SMS)) return denied("sms_threads")
        val latest = LinkedHashMap<Long, JSONObject>()
        val unread = HashMap<Long, Int>()
        val S = Telephony.Sms.CONTENT_URI
        val cols = arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.READ)
        runCatching {
            app.contentResolver.query(S, cols, null, null, Telephony.Sms.DATE + " DESC")?.use { c ->
                var n = 0
                while (c.moveToNext() && n++ < 20000) {
                    val t = c.getLong(0)
                    val type = c.getInt(4)
                    if (type == Telephony.Sms.MESSAGE_TYPE_INBOX && c.getInt(5) == 0) unread[t] = (unread[t] ?: 0) + 1
                    if (t in latest || latest.size >= 300) continue
                    latest[t] = JSONObject().put("thread", t).put("address", c.getString(1).orEmpty()).put("snippet", c.getString(2).orEmpty().take(140))
                        .put("date", c.getLong(3)).put("out", type != Telephony.Sms.MESSAGE_TYPE_INBOX)
                }
            }
        }.onFailure { Log.w(TAG, "threads", it) }
        latest.forEach { (t, o) -> o.put("unread", unread[t] ?: 0) }
        return JSONObject().put("t", "sms_threads").put("allowed", true).put("items", JSONArray(latest.values))
    }

    /** One conversation, oldest first: the newest 200 messages, or the 200 before [before] (ms) when paging back. */
    private fun thread(id: Long, before: Long): JSONObject {
        if (!has(Manifest.permission.READ_SMS)) return denied("sms_thread").put("thread", id)
        val slots = subSlots()
        val items = ArrayList<JSONObject>()
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, Telephony.Sms.THREAD_ID + "=?" + if (before > 0) " AND " + Telephony.Sms.DATE + "<?" else "")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, if (before > 0) arrayOf(id.toString(), before.toString()) else arrayOf(id.toString()))
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(Telephony.Sms.DATE))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, 200)
        }
        val cols = arrayOf(Telephony.Sms._ID, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE, Telephony.Sms.SUBSCRIPTION_ID, Telephony.Sms.ADDRESS)
        var address = ""
        runCatching {
            app.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, args, null)?.use { c ->
                // Samsung's SMS store ignores QUERY_ARG_LIMIT, so stop here.
                while (items.size < 200 && c.moveToNext()) {
                    if (address.isEmpty()) address = c.getString(5).orEmpty()
                    val status = when (c.getInt(3)) {
                        Telephony.Sms.MESSAGE_TYPE_INBOX -> "received"
                        Telephony.Sms.MESSAGE_TYPE_FAILED -> "failed"
                        Telephony.Sms.MESSAGE_TYPE_OUTBOX, Telephony.Sms.MESSAGE_TYPE_QUEUED -> "pending"
                        Telephony.Sms.MESSAGE_TYPE_DRAFT -> "draft"
                        else -> "sent"
                    }
                    if (status == "draft") continue
                    val o = JSONObject().put("id", c.getLong(0)).put("body", c.getString(1).orEmpty()).put("date", c.getLong(2)).put("status", status)
                    slots[c.getInt(4)]?.let { o.put("slot", it) }
                    items.add(o)
                }
            }
        }.onFailure { Log.w(TAG, "thread", it) }
        items.reverse()
        return JSONObject().put("t", "sms_thread").put("allowed", true).put("thread", id).put("address", address)
            .put("paged", before > 0).put("more", items.size >= 200).put("items", JSONArray(items))
    }

    @SuppressLint("MissingPermission")
    private fun subSlots(): Map<Int, Int> {
        if (!has(Manifest.permission.READ_PHONE_STATE)) return emptyMap()
        val subs = runCatching { app.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList }.getOrNull().orEmpty()
        return subs.associate { it.subscriptionId to it.simSlotIndex }
    }

    @SuppressLint("MissingPermission")
    private fun send(to: String, body: String, sub: Int, slot: Int, ref: String) {
        fun reply(ok: Boolean, why: String = "", thread: Long = 0) {
            Hub.send(JSONObject().put("t", "sms_sent").put("ref", ref).put("ok", ok).put("why", why).put("thread", thread))
        }
        // Named senders ("NCB") can't be texted: stripping the letters would leave nothing, or worse, the wrong number.
        if (to.any { it.isLetter() }) return reply(false, "This sender doesn't accept replies")
        val address = to.filter { it.isDigit() || it == '+' }
        if (address.isEmpty() || body.isBlank()) return reply(false, "Nothing to send")
        if (!has(Manifest.permission.SEND_SMS)) return reply(false, "Allow Messages in Cosys on your phone")
        val thread = runCatching { Telephony.Threads.getOrCreateThreadId(app, address) }.getOrDefault(0L)
        runCatching {
            val base = app.getSystemService(SmsManager::class.java)
            val sm = Sims.pick(app, sub, slot)?.let(base::createForSubscriptionId) ?: base
            val parts = sm.divideMessage(body)
            val sent = ArrayList<PendingIntent>()
            parts.forEachIndexed { i, _ ->
                val intent = Intent(ACTION_SENT).setPackage(app.packageName).putExtra("ref", ref).putExtra("thread", thread)
                    .putExtra("last", i == parts.size - 1)
                sent.add(PendingIntent.getBroadcast(app, requestCodes.getAndIncrement(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT))
            }
            sm.sendMultipartTextMessage(address, null, parts, sent, null)
            Log.i(TAG, "sending " + parts.size + " part(s) (sub " + sub + ", slot " + slot + ")")
        }.onFailure { Log.w(TAG, "send", it); reply(false, "The phone couldn't send it", thread) }
    }

    /** Reports each text once: a failed part right away, or success with the last part. */
    private val failedRefs = java.util.Collections.synchronizedSet(HashSet<String>())
    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val ref = i.getStringExtra("ref") ?: return
            val thread = i.getLongExtra("thread", 0)
            if (resultCode != Activity.RESULT_OK) {
                if (failedRefs.add(ref)) {
                    val why = when (resultCode) {
                        SmsManager.RESULT_ERROR_NO_SERVICE -> "No service"
                        SmsManager.RESULT_ERROR_RADIO_OFF -> "The phone's radio is off"
                        else -> "Not sent (error " + resultCode + ")"
                    }
                    Hub.send(JSONObject().put("t", "sms_sent").put("ref", ref).put("ok", false).put("why", why).put("thread", thread))
                }
            } else if (i.getBooleanExtra("last", true) && ref !in failedRefs) {
                Log.i(TAG, "sent")
                Hub.send(JSONObject().put("t", "sms_sent").put("ref", ref).put("ok", true).put("thread", thread))
            }
        }
    }
}
