package app.cosys.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

enum class LinkPhase { Starting, Waiting, Connected }

data class LinkState(
    val phase: LinkPhase = LinkPhase.Starting,
    val peerName: String? = null,
    val transport: String? = null,
)

data class PairRequest(val macName: String, val code: String, val waitingForMac: Boolean = false)

/** One active SIM: its subscription id (stays the same while the SIM is in the phone, unlike the slot), the name the user gave it in SIM settings, the network's name, network generation ("5G", "LTE+", "LTE", "3G", "2G" or "" when unknown), bars 0-4. */
data class SimStatus(val sub: Int, val slot: Int, val name: String, val carrier: String, val type: String, val signal: Int, val data: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("sub", sub).put("slot", slot).put("name", name).put("carrier", carrier).put("type", type).put("signal", signal).put("data", data)
}

data class PhoneStatus(
    val battery: Int = -1,
    val charging: Boolean = false,
    /** Plugged in and done charging: at 100%, or held lower by battery protection. */
    val full: Boolean = false,
    val net: String = "none",
    val signal: Int = -1,
    val carrier: String = "",
    val hotspot: String = "unknown",
    val sims: List<SimStatus> = emptyList(),
) {
    fun toJson(name: String, model: String, ssid: String, hasCreds: Boolean): JSONObject = JSONObject()
        .put("t", "status").put("name", name).put("model", model)
        .put("battery", battery).put("charging", charging).put("full", full).put("net", net).put("signal", signal)
        .put("carrier", carrier).put("hotspot", hotspot).put("hotspotSsid", ssid).put("hasHotspotCreds", hasCreds)
        .put("sims", org.json.JSONArray().apply { sims.forEach { put(it.toJson()) } })
}

/** In-process state shared by the service, the notification listener, the tile and the UI. */
object Hub {
    val link = MutableStateFlow(LinkState())
    val pair = MutableStateFlow<PairRequest?>(null)
    val status = MutableStateFlow(PhoneStatus())

    /** Set by the service while a Mac session is up. Returns false if nothing is connected. */
    @Volatile var sender: ((JSONObject) -> Boolean)? = null
    /** Called by the UI when the user accepts or rejects the pairing code. */
    @Volatile var pairDecision: ((Boolean) -> Unit)? = null

    val connected: Boolean get() = link.value.phase == LinkPhase.Connected

    fun send(msg: JSONObject): Boolean { debugTap?.invoke(msg); return sender?.invoke(msg) ?: false }

    /** Debug builds: sees every message sent, so the emulator can be tested without a Mac. */
    @Volatile var debugTap: ((JSONObject) -> Unit)? = null

    /** Clipboard text above this is refused: it would take minutes over Bluetooth, and frames are capped at 16 MiB. */
    const val MAX_CLIP_BYTES = 1_000_000

    /** Sends clipboard text to the Mac and returns the message to show the user. */
    fun sendClip(text: String?): String {
        val peer = link.value.peerName ?: "your Mac"
        return when {
            text.isNullOrEmpty() -> "Clipboard is empty"
            text.toByteArray().size > MAX_CLIP_BYTES -> "Too big to send (over 1 MB)"
            send(JSONObject().put("t", "clip").put("text", text)) -> "Sent to $peer"
            else -> "Your Mac isn't connected"
        }
    }

    val linkFlow: StateFlow<LinkState> get() = link
}
