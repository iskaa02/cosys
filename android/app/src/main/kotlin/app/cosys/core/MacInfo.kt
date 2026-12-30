package app.cosys.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONArray
import org.json.JSONObject

/** The Mac's load as last reported; null fields are ones it doesn't know. [ok] false: Vorssaint isn't running there. */
data class MacStats(
    val ok: Boolean,
    val cpu: Float? = null,
    val cpuTemp: Float? = null,
    val memUsed: Long? = null,
    val memTotal: Long? = null,
    val memPressure: String = "",
    val diskFree: Long? = null,
    val diskTotal: Long? = null,
    val netDown: Long? = null,
    val netUp: Long? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
    val plugged: Boolean = false,
)

/** Whether the Mac is kept awake, [until] when (ms, null: until turned off), and by which other apps. */
data class MacAwake(val on: Boolean, val available: Boolean, val until: Long?, val others: List<String>)

data class MacOutput(val id: String, val name: String)
data class MacApp(val id: String, val name: String, val volume: Float, val playing: Boolean)

/** [on] false: the feature is off in Vorssaint. Null fields: this output has no such control. */
data class MacSound(
    val on: Boolean, val outputs: List<MacOutput>, val output: String?, val volume: Float?, val muted: Boolean?,
    val apps: List<MacApp>, val micMuted: Boolean?,
)

data class MacDisplay(val id: Long, val name: String, val level: Float)
/** [value]: percent of one core, or bytes. [start] is there when the app can be quit from here. */
data class MacProcess(val name: String, val value: Double, val pid: Int, val start: String?)
data class MacClip(val id: String, val kind: String, val text: String, val at: Long)
data class MacDownload(val name: String, val done: Boolean, val fraction: Float?, val bytes: Long?)
data class MacLimit(val kind: String, val scope: String?, val used: Float, val resets: Long?)
data class MacAgent(val name: String, val working: List<String>, val limits: List<MacLimit>)

/** A list that depends on a feature: null [items] when it's off in Vorssaint. */
data class MacList<T>(val items: List<T>?, val asleep: Boolean = false)

/** What the Mac says about itself while the app shows it (docs/PROTOCOL.md, "Mac"). */
object MacInfo {
    val stats = MutableStateFlow<MacStats?>(null)
    val awake = MutableStateFlow<MacAwake?>(null)

    val sound = MutableStateFlow<MacSound?>(null)
    val displays = MutableStateFlow<MacList<MacDisplay>?>(null)
    val downloads = MutableStateFlow<MacList<MacDownload>?>(null)
    val agents = MutableStateFlow<MacList<MacAgent>?>(null)
    val clips = MutableStateFlow<MacList<MacClip>?>(null)
    /** Busiest by processor, by memory. */
    val busy = MutableStateFlow<Pair<List<MacProcess>, List<MacProcess>>?>(null)
    /** How the last thing asked for went, to show once. */
    val said = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun clear() {
        stats.value = null; awake.value = null; sound.value = null; displays.value = null
        downloads.value = null; agents.value = null; clips.value = null; busy.value = null
    }

    /** Asks the Mac for something (docs/PROTOCOL.md, `mac_do`). */
    fun ask(cmd: String, vararg args: Pair<String, Any>) {
        val sent = Hub.send(JSONObject().put("t", "mac_do").put("cmd", cmd).apply { args.forEach { (k, v) -> put(k, v) } })
        if (!sent) said.tryEmit("Your Mac isn't connected")
    }

    fun watch(on: Boolean) = Hub.send(JSONObject().put("t", "mac_watch").put("on", on))

    /** [minutes] 0: until turned off. */
    fun setAwake(on: Boolean, minutes: Int = 0) =
        Hub.send(JSONObject().put("t", "mac_awake_set").put("on", on).put("minutes", minutes))

    fun onMessage(m: JSONObject) {
        fun num(k: String): Double? = m.optDouble(k).takeIf { it.isFinite() }
        when (m.optString("t")) {
            "mac_stats" -> {
                val ok = m.optBoolean("ok")
                if (!ok) awake.value = null
                stats.value = MacStats(
                    ok, num("cpu")?.toFloat(), num("cpuTemp")?.toFloat(), num("memUsed")?.toLong(), num("memTotal")?.toLong(),
                    m.optString("memPressure"), num("diskFree")?.toLong(), num("diskTotal")?.toLong(),
                    num("netDown")?.toLong(), num("netUp")?.toLong(), num("battery")?.toInt(), m.optBoolean("charging"), m.optBoolean("plugged"),
                )
            }
            "mac_info" -> onInfo(m)
            "mac_awake" -> awake.value = MacAwake(
                m.optBoolean("on"), m.optBoolean("available", true), num("until")?.toLong(),
                m.optJSONArray("others")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty(),
            )
        }
    }

    private fun <T> JSONArray?.map(f: (JSONObject) -> T): List<T> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it)?.let(f) }
    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k)
    private fun JSONObject.float(k: String): Float? = optDouble(k).takeIf { it.isFinite() }?.toFloat()
    private fun JSONObject.bool(k: String): Boolean? = if (has(k)) optBoolean(k) else null
    private fun <T> JSONObject.items(f: (JSONObject) -> T) = MacList(if (optBoolean("on")) optJSONArray("items").map(f) else null, optBoolean("asleep"))

    private fun onInfo(m: JSONObject) {
        fun processes(k: String) = m.optJSONArray(k).map { MacProcess(it.optString("name"), it.optDouble("value", 0.0), it.optInt("pid"), it.text("start")) }
        when (m.optString("info")) {
            "sound" -> sound.value = MacSound(
                m.optBoolean("on"), m.optJSONArray("outputs").map { MacOutput(it.optString("id"), it.optString("name")) }, m.text("output"),
                m.float("volume"), m.bool("muted"),
                m.optJSONArray("apps").map { MacApp(it.optString("id"), it.optString("name"), it.float("volume") ?: 1f, it.optBoolean("playing")) },
                m.bool("micMuted"),
            )
            "displays" -> displays.value = m.items { MacDisplay(it.optLong("id"), it.optString("name"), it.float("level") ?: 0f) }
            "downloads" -> downloads.value = m.items { MacDownload(it.optString("name"), it.optBoolean("done"), it.float("fraction"), if (it.has("bytes")) it.optLong("bytes") else null) }
            "agents" -> agents.value = m.items { a ->
                MacAgent(
                    a.optString("name"), a.optJSONArray("working")?.let { w -> List(w.length()) { w.optString(it) } }.orEmpty(),
                    a.optJSONArray("limits").map { MacLimit(it.optString("kind"), it.text("scope"), it.float("used") ?: 0f, if (it.has("resets")) it.optLong("resets") else null) },
                )
            }
            "clips" -> clips.value = m.items { MacClip(it.optString("id"), it.optString("kind"), it.optString("text"), it.optLong("at")) }
            "busy" -> busy.value = processes("cpu") to processes("memory")
            "copied" -> said.tryEmit("Copied to this phone")
            "sending" -> said.tryEmit("Your Mac is sending it")
            "quitting" -> said.tryEmit("Asked ${m.optString("name")} to quit")
            "failed" -> said.tryEmit(m.optString("why"))
        }
    }
}
