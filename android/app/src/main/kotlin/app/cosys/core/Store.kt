package app.cosys.core

import android.content.Context
import android.content.SharedPreferences
import app.cosys.proto.Crypto
import app.cosys.proto.Identity
import app.cosys.proto.b64
import app.cosys.proto.b64d
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

data class Peer(val key: String, val name: String, val pairedAt: Long)

/** Everything Cosys keeps on the phone. Small, so SharedPreferences is enough. */
class Store private constructor(ctx: Context) {
    private val prefs: SharedPreferences = ctx.getSharedPreferences("cosys", Context.MODE_PRIVATE)

    val identity: Identity by lazy {
        val priv = prefs.getString("id_priv", null)
        val pub = prefs.getString("id_pub", null)
        if (priv != null && pub != null) Identity(Crypto.privateFromPkcs8(b64d(priv)), b64d(pub))
        else Crypto.newKeyPair().let { kp ->
            val raw = Crypto.rawPublic(kp.public)
            prefs.edit().putString("id_priv", b64(kp.private.encoded)).putString("id_pub", b64(raw)).apply()
            Identity(kp.private, raw)
        }
    }

    private val _peers = MutableStateFlow(loadPeers())
    val peers: StateFlow<List<Peer>> = _peers

    private fun loadPeers(): List<Peer> {
        val arr = JSONArray(prefs.getString("peers", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Peer(o.getString("key"), o.getString("name"), o.optLong("at")) } }
    }

    private fun savePeers(list: List<Peer>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("key", it.key).put("name", it.name).put("at", it.pairedAt)) }
        prefs.edit().putString("peers", arr.toString()).apply()
        _peers.value = list
    }

    fun isPaired(key: ByteArray) = _peers.value.any { it.key == b64(key) }

    fun addPeer(key: ByteArray, name: String) =
        savePeers(_peers.value.filterNot { it.key == b64(key) } + Peer(b64(key), name, System.currentTimeMillis()))

    fun renamePeer(key: ByteArray, name: String) {
        val k = b64(key)
        if (_peers.value.any { it.key == k && it.name != name }) savePeers(_peers.value.map { if (it.key == k) it.copy(name = name) else it })
    }

    fun removePeer(key: String) = savePeers(_peers.value.filterNot { it.key == key })

    // Notification mirroring
    private val _allowed = MutableStateFlow(prefs.getStringSet("allowed_apps", null)?.toSet())
    /** null until the user (or the first-run defaults) has chosen. */
    val allowedApps: StateFlow<Set<String>?> = _allowed
    fun setAllowed(pkgs: Set<String>) { prefs.edit().putStringSet("allowed_apps", pkgs).apply(); _allowed.value = pkgs }
    fun setAppAllowed(pkg: String, on: Boolean) = setAllowed((_allowed.value ?: emptySet()).let { if (on) it + pkg else it - pkg })

    private val _mirrorWhileUsing = MutableStateFlow(prefs.getBoolean("mirror_while_using", false))
    val mirrorWhileUsing: StateFlow<Boolean> = _mirrorWhileUsing
    fun setMirrorWhileUsing(v: Boolean) { prefs.edit().putBoolean("mirror_while_using", v).apply(); _mirrorWhileUsing.value = v }

    // Hotspot credentials, entered once by the user (the app can't read them without privileges)
    private val _hotspot = MutableStateFlow(prefs.getString("hs_ssid", "").orEmpty() to prefs.getString("hs_pass", "").orEmpty())
    val hotspot: StateFlow<Pair<String, String>> = _hotspot
    fun setHotspot(ssid: String, pass: String) {
        prefs.edit().putString("hs_ssid", ssid).putString("hs_pass", pass).apply(); _hotspot.value = ssid to pass
    }

    companion object {
        @Volatile private var instance: Store? = null
        fun get(ctx: Context): Store = instance ?: synchronized(this) { instance ?: Store(ctx.applicationContext).also { instance = it } }
    }
}
