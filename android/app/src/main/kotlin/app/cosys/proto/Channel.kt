package app.cosys.proto

import android.util.Base64
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.PublicKey

/** A byte stream from any transport (TCP socket or BLE L2CAP socket). */
class Pipe(val input: InputStream, val output: OutputStream, val transport: String, private val onClose: () -> Unit) : Closeable {
    override fun close() = runCatching { onClose() }.let { }
}

class Hello(val raw: ByteArray, val json: JSONObject) {
    val mode get() = json.optString("mode", "conn")
    val name get() = json.optString("name", "Mac")
    val version get() = json.optInt("v")
    val static: ByteArray get() = b64d(json.getString("s"))
    val ephemeral: ByteArray get() = b64d(json.getString("e"))
    /** In pair mode the Mac sends this hash of its ephemeral key first, and the key only after our hello. */
    val commitment: ByteArray get() = b64d(json.getString("c"))
}

/**
 * The responder side of the handshake, then an encrypted JSON message channel.
 * Reads and writes are blocking; callers run them on IO threads. Writes are synchronized.
 */
class SecureChannel private constructor(
    private val pipe: Pipe,
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
    val peerStatic: ByteArray,
    val peerName: String,
    val mode: String,
    val sas: String,
) : Closeable {
    private val din = DataInputStream(pipe.input.buffered())
    private val dout = DataOutputStream(pipe.output.buffered())
    private var sendCounter = 0L
    private var recvCounter = 0L
    val transport get() = pipe.transport

    fun send(msg: JSONObject) = sendRaw(msg.toString().toByteArray())

    /** Any plaintext: JSON messages start with '{', binary file chunks with 0x01. */
    fun sendRaw(plain: ByteArray) = synchronized(this) {
        writeFrame(dout, Crypto.seal(sendKey, sendCounter++, plain))
    }

    fun receive(): JSONObject = JSONObject(String(receiveRaw()))

    fun receiveRaw(): ByteArray = Crypto.open(recvKey, recvCounter++, readFrame(din))

    override fun close() = pipe.close()

    companion object {
        const val MAX_FRAME = 16 * 1024 * 1024

        /** Hello version per mode, 0 (never valid) for an unknown mode. */
        private fun versionFor(mode: String) = when (mode) { "conn" -> 1; "pair" -> 2; else -> 0 }

        fun writeFrame(out: DataOutputStream, bytes: ByteArray) {
            out.writeInt(bytes.size); out.write(bytes); out.flush()
        }

        fun readFrame(input: DataInputStream): ByteArray {
            val n = input.readInt()
            require(n in 0..MAX_FRAME) { "frame too large: $n" }
            return ByteArray(n).also { input.readFully(it) }
        }

        /**
         * Runs the responder handshake. [accept] decides, from the initiator's hello, whether to continue
         * (for "conn": is the key paired; for "pair": is pairing allowed right now).
         */
        fun respond(pipe: Pipe, identity: Identity, myName: String, accept: (Hello) -> Boolean): SecureChannel {
            val din = DataInputStream(pipe.input)
            val dout = DataOutputStream(pipe.output)
            val helloI = readFrame(din).let { Hello(it, JSONObject(String(it))) }
            require(helloI.json.optString("t") == "hello") { "not a cosys hello" }
            // Pairing without a commitment (v1) let a man in the middle search for matching codes: never accept it.
            val known = helloI.version == versionFor(helloI.mode)
            if (!known || !accept(helloI)) {
                // Say why before closing, so the Mac can tell "this phone forgot me" from "the link dropped".
                runCatching { writeFrame(dout, JSONObject().put("t", "refused").put("v", 1).put("mode", helloI.mode).toString().toByteArray()) }
                throw SecurityException("refused ${helloI.mode} from ${helloI.name}")
            }

            val eph = Crypto.newKeyPair()
            val myHello = JSONObject()
                .put("t", "hello").put("v", helloI.version).put("mode", helloI.mode).put("name", myName).put("device", "android")
                .put("s", b64(identity.publicRaw)).put("e", b64(Crypto.rawPublic(eph.public)))
                .toString().toByteArray()
            writeFrame(dout, myHello)

            val ephI = if (helloI.mode == "pair") {
                val reveal = JSONObject(String(readFrame(din)))
                require(reveal.optString("t") == "reveal") { "expected reveal" }
                b64d(reveal.getString("e")).also {
                    require(MessageDigest.isEqual(Crypto.commit(it), helloI.commitment)) { "the key doesn't match its commitment" }
                }
            } else helloI.ephemeral
            val eI: PublicKey = Crypto.publicFromRaw(ephI)
            val sI: PublicKey = Crypto.publicFromRaw(helloI.static)
            val th = Crypto.sha256(helloI.raw, myHello)
            // Responder view of DH(eI,eR) || DH(sI,eR) || DH(eI,sR)
            val ikm = Crypto.dh(eph.private, eI) + Crypto.dh(eph.private, sI) + Crypto.dh(identity.private, eI)
            val okm = Crypto.hkdf(th, ikm, "cosys/v1/keys", 64)
            val sas = Crypto.sasCode(Crypto.hkdf(th, ikm, "cosys/v1/sas", 4))
            return SecureChannel(
                pipe, sendKey = okm.copyOfRange(32, 64), recvKey = okm.copyOfRange(0, 32),
                peerStatic = helloI.static, peerName = helloI.name, mode = helloI.mode, sas = sas,
            )
        }
    }
}

class Identity(val private: java.security.PrivateKey, val publicRaw: ByteArray) {
    val fingerprint get() = Crypto.fingerprint(publicRaw)
}

fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
fun b64d(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
