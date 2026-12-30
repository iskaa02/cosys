package app.cosys.feature

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import app.cosys.core.Hub
import app.cosys.service.CosysService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * File sending in both directions (docs/PROTOCOL.md, "Files"). Runs over whatever session is up:
 * on Wi-Fi it sends right away; over Bluetooth only while what's left is small ([SMALL_BYTES]), otherwise the
 * transfer waits until the session moves to Wi-Fi (same network, or the Mac joins the phone's hotspot).
 * A transfer resumes where it stopped when the session changes, and every file is checked with SHA-256.
 */
object Transfers {
    /** Only transfers under this go over Bluetooth (measured about 22 KB/s on the A56, so about 1.5 s); bigger ones ask for Wi-Fi. */
    const val SMALL_BYTES = 30L * 1024
    private const val TAG = "CosysFiles"
    private const val CH_PROGRESS = "transfers"
    private const val CH_DONE = "transfers_done"
    const val ACTION_CANCEL = "app.cosys.CANCEL_TRANSFER"
    const val ACTION_USE_HOTSPOT = "app.cosys.TRANSFER_USE_HOTSPOT"
    const val EXTRA_ID = "id"

    /** One session, as the transfer code sees it. */
    class Link(val transport: String, val send: (JSONObject) -> Boolean, val sendRaw: (ByteArray) -> Boolean) {
        val bluetooth get() = transport == "Bluetooth"
        val chunk get() = if (bluetooth) 16 * 1024 else 256 * 1024
        /** Bytes sent but not yet acknowledged. */
        val window get() = if (bluetooth) 96 * 1024L else 4L shl 20
    }

    private class OutFile(val name: String, val size: Long, val sha: String, val file: File)

    private class Outgoing(val id: String, val files: List<OutFile>, val dir: File) {
        val total = files.sumOf { it.size }
        @Volatile var acked = 0L
        var have = LongArray(files.size)
        /** queued, offered, sending */
        @Volatile var state = "queued"
        @Volatile var link: Link? = null
        @Volatile var cancelled = false
        val title get() = if (files.size == 1) files[0].name else "${files.size} files"
    }

    private class InFile(val name: String, val size: Long, val sha: String, val part: File) {
        var have = 0L
        val md: MessageDigest = MessageDigest.getInstance("SHA-256")
        var out: FileOutputStream? = null
    }

    private class Incoming(val id: String, val files: List<InFile>, val dir: File) {
        val total = files.sumOf { it.size }
        var firstChunkAt = 0L
        fun got() = files.sumOf { it.have }
        var finishing = false
        val title get() = if (files.size == 1) files[0].name else "${files.size} files"
    }

    private lateinit var app: Context
    private val lock = Object()
    @Volatile private var link: Link? = null
    private val outQ = ArrayList<Outgoing>()
    private val incoming = HashMap<String, Incoming>()
    /** Finished incoming ids, so a re-offer after a lost file_ok doesn't receive the files twice. */
    private val completed = LinkedHashSet<String>()
    private val io = Executors.newSingleThreadExecutor()
    private val lastNotify = HashMap<String, Long>()

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        File(app.cacheDir, "in").deleteRecursively()
        File(app.cacheDir, "out").deleteRecursively()
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "File transfers", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progress of files sent to or from your Mac"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Received files", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When a file from your Mac has arrived"
        })
    }

    // --- session hooks (called by CosysService) ---

    fun attach(l: Link) {
        synchronized(lock) {
            link = l
            outQ.firstOrNull()?.let { if (it.link !== l) { it.state = "queued"; it.link = null } }
            lock.notifyAll()
        }
        pump()
    }

    fun detach(l: Link) {
        synchronized(lock) {
            if (link !== l) return
            link = null
            outQ.firstOrNull()?.let { if (it.link === l) { it.state = "queued"; it.link = null } }
            lock.notifyAll()
        }
        outQ.firstOrNull()?.let { notifyOut(it, force = true) }
        for (inc in incoming.values) notifyIn(inc, force = true, paused = true)
    }

    fun onMessage(l: Link, m: JSONObject) {
        val id = m.optString("id")
        when (m.optString("t")) {
            "file_offer" -> onOffer(l, m)
            "file_accept" -> {
                val o = synchronized(lock) { outQ.firstOrNull()?.takeIf { it.id == id && it.state == "offered" && it.link === l } } ?: return
                val arr = m.optJSONArray("have")
                for (i in o.files.indices) o.have[i] = (arr?.optLong(i) ?: 0L).coerceIn(0, o.files[i].size)
                o.acked = o.have.sum()
                o.state = "sending"
                sendLoop(o, l)
            }
            "file_ack" -> synchronized(lock) {
                val o = outQ.firstOrNull { it.id == id } ?: return
                o.acked = maxOf(o.acked, m.optLong("got"))
                lock.notifyAll()
                notifyOut(o)
            }
            "file_ok" -> finishOut(id, null)
            "file_fail" -> finishOut(id, m.optString("why", "The Mac couldn't save it"))
            "file_cancel" -> { finishOut(id, "Cancelled on the Mac"); dropIncoming(id, "Cancelled on the Mac") }
        }
    }

    // --- sending ---

    data class Picked(val uri: Uri, val name: String, val size: Long)

    fun describe(ctx: Context, uris: List<Uri>): List<Picked> = uris.map { u ->
        var name = u.lastPathSegment ?: "file"
        var size = -1L
        runCatching {
            ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        Picked(u, name.substringAfterLast('/'), size)
    }

    /**
     * Copies the shared files into the cache (the share grant ends with the activity, and a transfer may wait for
     * Wi-Fi), hashing them on the way, then queues them. Blocking: call from a background thread.
     */
    fun queue(ctx: Context, picked: List<Picked>): Boolean {
        init(ctx)
        val id = newId()
        val dir = File(app.cacheDir, "out/$id").apply { mkdirs() }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.notify(nid(id), progress("Preparing ${if (picked.size == 1) picked[0].name else "${picked.size} files"}…", null, 0, 0, id, false))
        return try {
            val files = picked.mapIndexed { i, p ->
                val f = File(dir, i.toString())
                val md = MessageDigest.getInstance("SHA-256")
                var n = 0L
                (ctx.contentResolver.openInputStream(p.uri) ?: throw IOException("can't open ${p.name}")).use { input ->
                    FileOutputStream(f).use { out ->
                        val buf = ByteArray(256 * 1024)
                        while (true) {
                            val r = input.read(buf); if (r < 0) break
                            md.update(buf, 0, r); out.write(buf, 0, r); n += r
                        }
                    }
                }
                OutFile(p.name, n, hex(md.digest()), f)
            }
            val o = Outgoing(id, files, dir)
            synchronized(lock) { outQ.add(o) }
            notifyOut(o, force = true)
            pump()
            true
        } catch (e: Exception) {
            Log.w(TAG, "prepare", e)
            dir.deleteRecursively()
            done(id, "Couldn't read the file", e.message ?: "", null)
            false
        }
    }

    private fun pump() {
        val o: Outgoing
        val l: Link
        synchronized(lock) {
            o = outQ.firstOrNull() ?: return
            if (o.state != "queued") return
            l = link ?: return
            // Over Bluetooth, only send what's quick; the rest waits for Wi-Fi.
            if (l.bluetooth && o.total - o.acked >= SMALL_BYTES) { notifyOut(o, force = true); return }
            o.state = "offered"
            o.link = l
        }
        val files = JSONArray()
        o.files.forEach { files.put(JSONObject().put("name", it.name).put("size", it.size).put("sha256", it.sha)) }
        l.send(JSONObject().put("t", "file_offer").put("id", o.id).put("files", files))
        notifyOut(o, force = true)
    }

    private fun sendLoop(o: Outgoing, l: Link) = thread(name = "cosys-file-send", isDaemon = true) {
        try {
            val buf = ByteArray(l.chunk)
            var sent = o.acked
            for ((i, f) in o.files.withIndex()) {
                var off = o.have[i]
                if (off >= f.size) continue
                RandomAccessFile(f.file, "r").use { raf ->
                    raf.seek(off)
                    while (off < f.size) {
                        synchronized(lock) {
                            while (!o.cancelled && link === l && o.link === l && sent - o.acked >= l.window) lock.wait(1000)
                        }
                        if (o.cancelled || link !== l || o.link !== l) return@thread
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), f.size - off).toInt())
                        if (n <= 0) throw IOException("short read")
                        if (!l.sendRaw(chunkFrame(o.id, i, off, buf, n))) return@thread
                        off += n; sent += n
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "send", e)
            finishOut(o.id, "Couldn't send: ${e.message}")
        }
    }

    private fun finishOut(id: String, error: String?) {
        val o = synchronized(lock) {
            val o = outQ.firstOrNull { it.id == id } ?: return
            outQ.remove(o); o.cancelled = true; lock.notifyAll(); o
        }
        io.execute { o.dir.deleteRecursively() }
        val mac = Hub.link.value.peerName ?: "your Mac"
        if (error == null) done(id, "Sent ${o.title}", "To $mac", null)
        else done(id, "${o.title} wasn't sent", error, null)
        pump()
    }

    /** Cancel from the notification, either direction. */
    fun cancel(id: String) {
        val wasOut = synchronized(lock) { outQ.any { it.id == id } }
        if (wasOut) {
            link?.send(JSONObject().put("t", "file_cancel").put("id", id))
            finishOut(id, "Cancelled")
        } else if (incoming.containsKey(id)) {
            link?.send(JSONObject().put("t", "file_cancel").put("id", id))
            dropIncoming(id, "Cancelled")
        }
    }

    /** Ask the Mac to join this phone's hotspot (it turns the hotspot on first), so a waiting transfer can go. */
    fun useHotspot(): Boolean = Hub.send(JSONObject().put("t", "join_hotspot"))

    // --- receiving ---

    private fun onOffer(l: Link, m: JSONObject) {
        val id = m.optString("id")
        if (id in completed) { l.send(JSONObject().put("t", "file_ok").put("id", id)); return }
        val inc = synchronized(incoming) {
            incoming.getOrPut(id) {
                val dir = File(app.cacheDir, "in/$id").apply { mkdirs() }
                val arr = m.getJSONArray("files")
                Incoming(id, (0 until arr.length()).map { i ->
                    val f = arr.getJSONObject(i)
                    InFile(safeName(f.optString("name")), f.getLong("size"), f.optString("sha256"), File(dir, i.toString()))
                }, dir)
            }
        }
        val have = JSONArray(); inc.files.forEach { have.put(it.have) }
        l.send(JSONObject().put("t", "file_accept").put("id", id).put("have", have))
        notifyIn(inc, force = true)
        if (inc.got() == inc.total) finishIn(inc, l)
    }

    fun onChunk(l: Link, b: ByteArray) {
        if (b.size < 27) return
        val bb = ByteBuffer.wrap(b)
        bb.get()
        val idBytes = ByteArray(16).also { bb.get(it) }
        val idx = bb.short.toInt() and 0xffff
        val off = bb.long
        val id = hex(idBytes)
        val inc = incoming[id] ?: return
        val f = inc.files.getOrNull(idx) ?: return
        val n = b.size - 27
        if (off != f.have || inc.finishing) {
            // Out of step (a resend after a reconnect): tell the sender where we are.
            l.send(JSONObject().put("t", "file_ack").put("id", id).put("got", inc.got()))
            return
        }
        if (inc.firstChunkAt == 0L) inc.firstChunkAt = SystemClock.elapsedRealtime()
        try {
            val out = f.out ?: FileOutputStream(f.part, true).also { f.out = it }
            out.write(b, 27, n)
            f.md.update(b, 27, n)
            f.have += n
            if (f.have >= f.size) { out.close(); f.out = null }
        } catch (e: IOException) {
            l.send(JSONObject().put("t", "file_fail").put("id", id).put("why", "The phone couldn't save it: ${e.message}"))
            dropIncoming(id, "Couldn't save: ${e.message}")
            return
        }
        l.send(JSONObject().put("t", "file_ack").put("id", id).put("got", inc.got()))
        notifyIn(inc)
        if (inc.got() == inc.total) finishIn(inc, l)
    }

    private fun finishIn(inc: Incoming, l: Link) {
        if (inc.finishing) return
        inc.finishing = true
        val ms = SystemClock.elapsedRealtime() - inc.firstChunkAt
        Log.i(TAG, "received ${inc.total} B over ${l.transport} in $ms ms = ${if (ms > 0) inc.total * 1000 / ms / 1024 else 0} KB/s")
        io.execute {
            val bad = inc.files.firstOrNull { it.sha.isNotEmpty() && hex(it.md.digest()) != it.sha }
            if (bad != null) {
                (link ?: l).send(JSONObject().put("t", "file_fail").put("id", inc.id).put("why", "${bad.name} arrived damaged. Try again."))
                dropIncoming(inc.id, "${bad.name} arrived damaged")
                return@execute
            }
            val saved = try { inc.files.map { save(it) } } catch (e: Exception) {
                Log.w(TAG, "save", e)
                (link ?: l).send(JSONObject().put("t", "file_fail").put("id", inc.id).put("why", "The phone couldn't save it"))
                dropIncoming(inc.id, "Couldn't save to Downloads")
                return@execute
            }
            synchronized(incoming) { incoming.remove(inc.id) }
            completed.add(inc.id); if (completed.size > 50) completed.remove(completed.first())
            inc.dir.deleteRecursively()
            (link ?: l).send(JSONObject().put("t", "file_ok").put("id", inc.id))
            val open = OpenFileActivity.intent(app, saved.singleOrNull(), saved.singleOrNull()?.let { mime(inc.files[0].name) })
            done(inc.id, "Received ${inc.title}", "From ${Hub.link.value.peerName ?: "your Mac"} · Downloads/Cosys", open)
        }
    }

    /** Debug builds (ReceivedDebugReceiver): saves [text] and shows its notification as if a Mac had sent it. */
    internal fun debugReceived(ctx: Context, name: String, text: String) {
        init(ctx)
        io.execute {
            val part = File.createTempFile("debug", null, app.cacheDir).apply { writeText(text) }
            val uri = save(InFile(safeName(name), part.length(), "", part))
            part.delete()
            done(newId(), "Received $name", "Debug · Downloads/Cosys", OpenFileActivity.intent(app, uri, mime(name)))
        }
    }

    private fun save(f: InFile): Uri {
        val cr = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime(f.name))
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Cosys")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("MediaStore insert failed")
        try {
            (cr.openOutputStream(uri) ?: throw IOException("can't write")).use { out -> f.part.inputStream().use { it.copyTo(out, 256 * 1024) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null); throw e
        }
        return uri
    }

    private fun dropIncoming(id: String, why: String) {
        val inc = synchronized(incoming) { incoming.remove(id) } ?: return
        inc.files.forEach { runCatching { it.out?.close() } }
        io.execute { inc.dir.deleteRecursively() }
        done(id, "${inc.title} wasn't received", why, null)
    }

    // --- notifications ---

    private fun notifyOut(o: Outgoing, force: Boolean = false) {
        if (!throttle(o.id, force)) return
        val l = link
        val mac = Hub.link.value.peerName ?: "your Mac"
        val waiting = o.state == "queued" && (l == null || (l.bluetooth && o.total - o.acked >= SMALL_BYTES))
        val n = when {
            waiting && l == null -> progress("${o.title}: waiting for $mac", "Sends when your Mac connects", 0, 0, o.id, false)
            waiting -> progress(
                "${o.title}: waiting for Wi-Fi", "Too big for Bluetooth. Sends when your Mac is on the same Wi-Fi or your hotspot.",
                0, 0, o.id, hotspotAvailable(),
            )
            else -> progress("Sending ${o.title} to $mac", "${size(o.acked)} of ${size(o.total)}", o.total, o.acked, o.id, false)
        }
        app.getSystemService(NotificationManager::class.java).notify(nid(o.id), n)
    }

    private fun notifyIn(inc: Incoming, force: Boolean = false, paused: Boolean = false) {
        if (!throttle(inc.id, force)) return
        val mac = Hub.link.value.peerName ?: "your Mac"
        val text = if (paused) "Paused: waiting for $mac" else "${size(inc.got())} of ${size(inc.total)}"
        app.getSystemService(NotificationManager::class.java)
            .notify(nid(inc.id), progress("Receiving ${inc.title}", text, inc.total, inc.got(), inc.id, false))
    }

    private fun throttle(id: String, force: Boolean): Boolean = synchronized(lastNotify) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - (lastNotify[id] ?: 0) < 500) return false
        lastNotify[id] = now; true
    }

    private fun hotspotAvailable() = app.getSharedPreferences("cosys", Context.MODE_PRIVATE).getString("hs_ssid", "").orEmpty().isNotBlank()

    private fun progress(title: String, text: String?, max: Long, cur: Long, id: String, offerHotspot: Boolean): Notification {
        val b = Notification.Builder(app, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(Notification.Action.Builder(null, "Cancel", serviceIntent(ACTION_CANCEL, id, 0)).build())
        if (text != null) b.setContentText(text)
        if (max > 0) b.setProgress(1000, (cur * 1000 / max).toInt(), false) else b.setProgress(0, 0, true)
        if (offerHotspot) b.addAction(Notification.Action.Builder(null, "Use hotspot", serviceIntent(ACTION_USE_HOTSPOT, id, 1)).build())
        return b.build()
    }

    private fun done(id: String, title: String, text: String, open: Intent?) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.cancel(nid(id))
        synchronized(lastNotify) { lastNotify.remove(id) }
        val b = Notification.Builder(app, if (open != null) CH_DONE else CH_PROGRESS)
            .setSmallIcon(if (open != null) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
        if (open != null) b.setContentIntent(PendingIntent.getActivity(app, nid(id), open, PendingIntent.FLAG_IMMUTABLE))
        else b.setTimeoutAfter(8_000)
        nm.notify(nid(id) + 1, b.build())
    }

    private fun serviceIntent(action: String, id: String, slot: Int) = PendingIntent.getForegroundService(
        app, nid(id) + slot, Intent(app, CosysService::class.java).setAction(action).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // --- helpers ---

    private fun nid(id: String) = 1000 + (id.hashCode() and 0xffff) * 2

    private fun chunkFrame(id: String, idx: Int, off: Long, data: ByteArray, n: Int): ByteArray =
        ByteBuffer.allocate(27 + n).put(1).put(unhex(id)).putShort(idx.toShort()).putLong(off).put(data, 0, n).array()

    private fun newId() = hex(ByteArray(16).also { SecureRandom().nextBytes(it) })
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun safeName(n: String) = n.substringAfterLast('/').substringAfterLast('\\').trim().trimStart('.').ifEmpty { "file" }.take(200)

    private fun mime(name: String) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1L shl 10 -> "%d KB".format(b / 1024)
        else -> "$b B"
    }

    /** "about 3 minutes" at the measured 20 KB/s over Bluetooth. */
    fun bluetoothEta(b: Long): String {
        val sec = b / (20 * 1024)
        return if (sec < 90) "about $sec seconds" else "about ${(sec + 30) / 60} minutes"
    }
}
