package app.cosys.feature

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import app.cosys.core.Hub
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Byte streams between an app on this phone and one on the Mac (docs/PROTOCOL.md, "Apps"). Cosys copies them without
 * reading them: who may do what is between the two apps. One per session; its streams end with it.
 */
class AppLinks(val transport: String, private val send: (JSONObject) -> Boolean, private val sendRaw: (ByteArray) -> Boolean) {
    /** Bluetooth carries about 22 KB/s: more in flight would only be lag. */
    private val window = if (transport == "Bluetooth") 16 * 1024 else 256 * 1024
    private val links = ConcurrentHashMap<Int, Link>()
    private val next = AtomicInteger()

    private inner class Link(val id: Int, private val ours: ParcelFileDescriptor) {
        /** Completed with why it couldn't be opened, or null. */
        val opened = CompletableFuture<String?>()
        private val input: InputStream = ParcelFileDescriptor.AutoCloseInputStream(ours)
        private val output: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(ours)
        private val incoming = LinkedBlockingQueue<ByteArray>()
        private val unwritten = AtomicInteger()
        /** How much more the Mac will take. */
        private val room = Semaphore(window)
        @Volatile private var closed = false

        fun start() {
            thread(name = "app-out", isDaemon = true) {
                runCatching {
                    val buf = ByteArray(minOf(window / 2, 32 * 1024))
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        room.acquire(n)
                        if (closed) break
                        if (!sendRaw(ByteBuffer.allocate(5 + n).put(2).putInt(id).put(buf, 0, n).array())) break
                    }
                }
                end(id)
            }
            thread(name = "app-in", isDaemon = true) {
                runCatching {
                    while (true) {
                        val bytes = incoming.take()
                        if (bytes.isEmpty()) break
                        output.write(bytes)
                        unwritten.addAndGet(-bytes.size)
                        send(JSONObject().put("t", "app_ack").put("ch", id).put("n", bytes.size))
                    }
                }
                // What came before the end has been handed over: now the app may see the end.
                hangUp()
                end(id)
            }
        }

        /** Shut down first: a close alone doesn't end a read another thread is in, nor tell the app. */
        fun hangUp() {
            runCatching { Os.shutdown(ours.fileDescriptor, OsConstants.SHUT_RDWR) }
            runCatching { ours.close() }
        }

        fun receive(bytes: ByteArray) {
            // The Mac stops at the window, so more than that isn't a slow app but a broken peer.
            if (unwritten.addAndGet(bytes.size) > 2 * window) { end(id); hangUp() } else incoming.put(bytes)
        }

        fun acked(n: Int) { if (n in 1..window) room.release(n) }

        fun close() {
            closed = true
            incoming.put(ByteArray(0))
            room.release(window)
        }
    }

    /** Opens a stream to [app] on the Mac and returns the caller's end. Blocks until the Mac has answered. */
    private fun open(app: String): ParcelFileDescriptor {
        if (links.size >= 8) throw FileNotFoundException("too many")
        val (ours, theirs) = ParcelFileDescriptor.createReliableSocketPair()
        val link = Link(next.incrementAndGet(), ours)
        links[link.id] = link
        send(JSONObject().put("t", "app_open").put("ch", link.id).put("app", app))
        val why = runCatching { link.opened.get(8, TimeUnit.SECONDS) }.getOrElse { "no answer" }
        if (why != null) {
            if (links.remove(link.id) != null) send(JSONObject().put("t", "app_close").put("ch", link.id))
            link.hangUp()
            theirs.close()
            throw FileNotFoundException(why)
        }
        link.start()
        return theirs
    }

    fun onMessage(m: JSONObject) {
        val link = links[m.optInt("ch")] ?: return
        when (m.optString("t")) {
            "app_opened" -> link.opened.complete(null)
            "app_ack" -> link.acked(m.optInt("n"))
            "app_close" -> { links.remove(link.id); link.opened.complete(m.optString("why", "closed")); link.close() }
        }
    }

    /** A frame of an app's bytes: 0x02, the stream (uint32 BE), the bytes. */
    fun onData(raw: ByteArray) {
        if (raw.size > 5) links[ByteBuffer.wrap(raw, 1, 4).int]?.receive(raw.copyOfRange(5, raw.size))
    }

    private fun end(id: Int) {
        val link = links.remove(id) ?: return
        link.close()
        send(JSONObject().put("t", "app_close").put("ch", id))
    }

    fun close() {
        for (link in links.values) { link.opened.complete("offline"); link.close() }
        links.clear()
    }

    companion object {
        /** The session's, while a Mac is connected. */
        @Volatile var current: AppLinks? = null

        fun open(app: String): ParcelFileDescriptor = (current ?: throw FileNotFoundException("offline")).open(app)

        /** The apps on this phone that may be pushed to, by the name their Mac app has. */
        private val pushed = mapOf("spiker" to "app.spiker.phone", "harv" to "dev.harv.android")
        const val PUSH = "app.cosys.action.PUSH"
        const val PUSH_PERMISSION = "app.cosys.permission.PUSH"

        /**
         * What an app on the Mac pushed (`app_push`), handed to its app here whether that is running or not, as the JSON
         * object it sent. Only an app signed as Cosys is can hear it, and only one that is named here is told.
         */
        fun push(context: Context, m: JSONObject) {
            val app = pushed[m.optString("app")] ?: return
            val data = m.optJSONObject("data") ?: return
            context.sendBroadcast(Intent(PUSH).setPackage(app).putExtra("data", data.toString()), PUSH_PERMISSION)
        }

        val mac: String? get() = Hub.link.value.peerName.takeIf { current != null }

        /** How the Mac is reached now: "Bluetooth", or another way. */
        val transport: String? get() = current?.transport
    }
}
