package app.cosys.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import app.cosys.proto.Pipe
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

/** Listens on TCP [PORT] and advertises it over NSD (Bonjour) as _cosys._tcp. */
class TcpServer(private val ctx: Context, private val name: String, private val fingerprint: String, private val onPipe: (Pipe) -> Unit) {
    private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private val reg = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) { Log.i(TAG, "NSD registered ${info.serviceName}") }
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { Log.w(TAG, "NSD failed $code") }
        override fun onServiceUnregistered(info: NsdServiceInfo) {}
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
    }

    fun start() {
        val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) }
        server = s
        thread(name = "cosys-tcp-accept", isDaemon = true) {
            while (!s.isClosed) {
                val sock = try { s.accept() } catch (_: SocketException) { break }
                sock.tcpNoDelay = true
                sock.keepAlive = true
                // The Mac pings every 20 s; a peer silent for longer (or packets dropped on the way) ends the session.
                sock.soTimeout = 90_000
                onPipe(Pipe(sock.getInputStream(), sock.getOutputStream(), "Wi-Fi") { sock.close() })
            }
        }
        runCatching {
            nsd = ctx.getSystemService(NsdManager::class.java)
            nsd?.registerService(NsdServiceInfo().apply {
                serviceName = name
                serviceType = SERVICE_TYPE
                port = PORT
                setAttribute("fp", fingerprint)
            }, NsdManager.PROTOCOL_DNS_SD, reg)
        }
    }

    fun stop() {
        runCatching { nsd?.unregisterService(reg) }
        runCatching { server?.close() }
    }

    companion object {
        const val PORT = 47800
        const val SERVICE_TYPE = "_cosys._tcp."
        private const val TAG = "CosysTcp"
    }
}
