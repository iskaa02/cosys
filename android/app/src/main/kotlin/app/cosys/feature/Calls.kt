package app.cosys.feature

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone as P
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.Log
import app.cosys.core.Hub
import app.cosys.core.Sims
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Calls placed from the Mac (docs/PROTOCOL.md, "Calls"): the phone dials, and the call's audio goes wherever the
 * phone sends it. The Mac only offers calling when the phone and the Mac are connected to the same Bluetooth headset,
 * so the phone reports its connected call headsets. Recents and contacts are read only when the Mac asks, and the
 * Mac keeps them in memory only.
 */
object Calls {
    private const val TAG = "CosysCalls"
    val PERMISSIONS = arrayOf(
        Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE,
        Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE,
    )
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var app: Context
    private var headsetProxy: BluetoothHeadset? = null
    private var lastHeadsets = ""

    fun granted(ctx: Context) = PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        runCatching {
            adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { headsetProxy = proxy as BluetoothHeadset; publishHeadsets() }
                override fun onServiceDisconnected(profile: Int) { headsetProxy = null; publishHeadsets() }
            }, BluetoothProfile.HEADSET)
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = publishHeadsets()
        }, filter, Context.RECEIVER_EXPORTED)
    }

    // --- headsets ---

    /** Headsets connected for calls (the hands-free profile), by Bluetooth address. */
    @SuppressLint("MissingPermission")
    private fun headsets(): JSONArray {
        val out = JSONArray()
        if (!has(Manifest.permission.BLUETOOTH_CONNECT)) return out
        runCatching {
            headsetProxy?.connectedDevices?.forEach { d: BluetoothDevice ->
                out.put(JSONObject().put("addr", d.address.uppercase()).put("name", d.alias ?: d.name ?: "Headset"))
            }
        }
        return out
    }

    /** Sends the headset list when it changed, or always with [force] (a new session). */
    fun publishHeadsets(force: Boolean = false) {
        if (!::app.isInitialized) return
        val list = headsets()
        val sig = list.toString()
        if (!force && sig == lastHeadsets) return
        lastHeadsets = sig
        Hub.send(JSONObject().put("t", "headsets").put("devices", list).put("allowed", granted(app)))
    }

    // --- requests from the Mac ---

    fun onMessage(m: JSONObject) {
        if (!::app.isInitialized) return
        when (m.optString("t")) {
            "calls_get" -> io.execute { Hub.send(recents()) }
            "contacts_get" -> io.execute { Hub.send(contacts()) }
            "contact_photo" -> io.execute { photo(m.optLong("id"))?.let(Hub::send) }
            "dial" -> dial(m.optString("number"), m.optInt("sub", -1), m.optInt("slot", -1))
            "call_end" -> endCall()
            "call_answer" -> answer()
        }
    }

    private fun denied(t: String) = JSONObject().put("t", t).put("allowed", false).put("items", JSONArray())

    private fun recents(): JSONObject {
        if (!has(Manifest.permission.READ_CALL_LOG)) return denied("calls")
        val slots = accountSlots()
        val items = JSONArray()
        val args = Bundle().apply {
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(CallLog.Calls.DATE))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 300)
        }
        val cols = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE,
            CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID, CallLog.Calls.CACHED_NUMBER_LABEL, CallLog.Calls.CACHED_LOOKUP_URI)
        runCatching {
            app.contentResolver.query(CallLog.Calls.CONTENT_URI, cols, args, null)?.use { c ->
                while (items.length() < 300 && c.moveToNext()) {
                    val type = when (c.getInt(2)) {
                        CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> "in"
                        CallLog.Calls.OUTGOING_TYPE -> "out"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        CallLog.Calls.BLOCKED_TYPE -> "blocked"
                        CallLog.Calls.VOICEMAIL_TYPE -> "voicemail"
                        else -> "in"
                    }
                    val o = JSONObject().put("number", c.getString(0).orEmpty()).put("name", c.getString(1).orEmpty())
                        .put("type", type).put("date", c.getLong(3)).put("dur", c.getLong(4))
                        .put("label", c.getString(6).orEmpty())
                    slots[c.getString(5).orEmpty()]?.let { o.put("slot", it) }
                    contactId(c.getString(7))?.let { o.put("contact", it) }
                    items.put(o)
                }
            }
        }.onFailure { Log.w(TAG, "call log", it) }
        return JSONObject().put("t", "calls").put("allowed", true).put("items", items)
    }

    private fun contactId(lookupUri: String?): Long? =
        lookupUri?.let { runCatching { Uri.parse(it).lastPathSegment?.toLongOrNull() }.getOrNull() }

    private fun contacts(): JSONObject {
        if (!has(Manifest.permission.READ_CONTACTS)) return denied("contacts")
        val byId = LinkedHashMap<Long, JSONObject>()
        val seen = HashMap<Long, MutableSet<String>>()
        val cols = arrayOf(P.CONTACT_ID, P.DISPLAY_NAME_PRIMARY, P.NUMBER, P.NORMALIZED_NUMBER, P.TYPE, P.LABEL, P.STARRED, P.PHOTO_THUMBNAIL_URI)
        runCatching {
            app.contentResolver.query(P.CONTENT_URI, cols, null, null, P.DISPLAY_NAME_PRIMARY + " COLLATE LOCALIZED ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val number = c.getString(2) ?: continue
                    val key = c.getString(3) ?: number.filter { it.isDigit() || it == '+' }
                    if (!seen.getOrPut(id) { mutableSetOf() }.add(key)) continue
                    val o = byId.getOrPut(id) {
                        JSONObject().put("id", id).put("name", c.getString(1) ?: number).put("star", c.getInt(6) == 1)
                            .put("photo", c.getString(7) != null).put("phones", JSONArray())
                    }
                    val label = P.getTypeLabel(app.resources, c.getInt(4), c.getString(5)).toString()
                    o.getJSONArray("phones").put(JSONObject().put("n", number).put("label", label))
                }
            }
        }.onFailure { Log.w(TAG, "contacts", it) }
        // The same person saved twice (SIM and Google account, say) shows once.
        val unique = byId.values.distinctBy { o ->
            val phones = o.getJSONArray("phones")
            o.getString("name") + "|" + (0 until phones.length()).map { phones.getJSONObject(it).getString("n").filter(Char::isDigit).takeLast(9) }.sorted()
        }
        return JSONObject().put("t", "contacts").put("allowed", true).put("items", JSONArray(unique))
    }

    private fun photo(id: Long): JSONObject? {
        if (!has(Manifest.permission.READ_CONTACTS)) return null
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id)
        val bytes = runCatching {
            ContactsContract.Contacts.openContactPhotoInputStream(app.contentResolver, uri, false)?.use { it.readBytes() }
        }.getOrNull() ?: return JSONObject().put("t", "contact_photo").put("id", id).put("jpg", "")
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val scaled = Bitmap.createScaledBitmap(bmp, 96, 96 * bmp.height / bmp.width.coerceAtLeast(1), true)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return JSONObject().put("t", "contact_photo").put("id", id).put("jpg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    /** Call log PHONE_ACCOUNT_ID -> SIM slot. The id is the subscription id on current phones, the ICCID on older ones. */
    @SuppressLint("MissingPermission")
    private fun accountSlots(): Map<String, Int> {
        if (!has(Manifest.permission.READ_PHONE_STATE)) return emptyMap()
        val subs = runCatching { app.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList }.getOrNull().orEmpty()
        return buildMap { subs.forEach { put(it.subscriptionId.toString(), it.simSlotIndex); it.iccId?.let { icc -> put(icc, it.simSlotIndex) } } }
    }

    // --- calling ---

    @SuppressLint("MissingPermission")
    private fun dial(number: String, sub: Int, slot: Int) {
        val clean = number.filter { it.isDigit() || it in "+*#," }
        if (clean.isEmpty()) return
        if (!has(Manifest.permission.CALL_PHONE)) return toast("Allow calls in Cosys on your phone")
        val tm = app.getSystemService(TelecomManager::class.java)
        val extras = Bundle()
        Sims.pick(app, sub, slot)?.let(::handleFor)?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
        runCatching { tm.placeCall(Uri.fromParts("tel", clean, null), extras) }
            .onSuccess { Log.i(TAG, "placed call (sub $sub, slot $slot)") }
            .onFailure { Log.w(TAG, "placeCall", it); toast("The phone couldn't place the call") }
    }

    @SuppressLint("MissingPermission")
    private fun handleFor(sub: Int): PhoneAccountHandle? = runCatching {
        val tm = app.getSystemService(TelecomManager::class.java)
        val tel = app.getSystemService(TelephonyManager::class.java)
        tm.callCapablePhoneAccounts.firstOrNull { tel.getSubscriptionId(it) == sub }
    }.getOrNull()

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun endCall() {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) return toast("Allow calls in Cosys on your phone")
        // Rejects a ringing call too. (Samsung's "Hang up" button on a ringing call's notification doesn't.)
        runCatching { app.getSystemService(TelecomManager::class.java).endCall() }
            .onSuccess { Log.i(TAG, "endCall: $it") }.onFailure { Log.w(TAG, "endCall", it) }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun answer() {
        if (!has(Manifest.permission.ANSWER_PHONE_CALLS)) return toast("Allow calls in Cosys on your phone")
        runCatching { app.getSystemService(TelecomManager::class.java).acceptRingingCall() }.onFailure { Log.w(TAG, "answer", it) }
    }

    private fun toast(text: String) { Hub.send(JSONObject().put("t", "toast").put("text", text)) }
}
