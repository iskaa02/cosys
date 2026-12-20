package app.cosys.proto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** X25519, HKDF-SHA256 and AES-256-GCM, matching CryptoKit on the Mac. See docs/PROTOCOL.md. */
object Crypto {
    // DER prefix of an X25519 SubjectPublicKeyInfo; the raw 32-byte key follows it.
    private val X509_PREFIX = hex("302a300506032b656e032100")

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("XDH").generateKeyPair() // Conscrypt: XDH is X25519

    fun rawPublic(k: PublicKey): ByteArray = k.encoded.takeLast(32).toByteArray()

    fun publicFromRaw(raw: ByteArray): PublicKey {
        require(raw.size == 32) { "bad key" }
        return KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(X509_PREFIX + raw))
    }

    fun privateFromPkcs8(der: ByteArray): PrivateKey = KeyFactory.getInstance("XDH").generatePrivate(PKCS8EncodedKeySpec(der))

    /** Refuses an all-zero result: a small-order public key would make the secret, and so the pairing code, known to anyone. */
    fun dh(priv: PrivateKey, pub: PublicKey): ByteArray =
        KeyAgreement.getInstance("XDH").run { init(priv); doPhase(pub, true); generateSecret() }
            .also { s -> require(s.any { it != 0.toByte() }) { "bad key" } }

    /** What the Mac sends in its pairing hello in place of its ephemeral key. */
    fun commit(ephemeralRaw: ByteArray): ByteArray = sha256("cosys/v2/commit".toByteArray(), ephemeralRaw)

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }

    fun hkdf(salt: ByteArray, ikm: ByteArray, info: String, len: Int): ByteArray {
        val prk = hmac(salt, ikm)
        val out = ByteArray(len)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < len) {
            t = hmac(prk, t + info.toByteArray() + byteArrayOf(i.toByte()))
            val n = minOf(t.size, len - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n; i++
        }
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    fun nonce(counter: Long): ByteArray = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()

    fun seal(key: ByteArray, counter: Long, plain: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(counter)))
            doFinal(plain)
        }

    fun open(key: ByteArray, counter: Long, sealed: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(counter)))
            doFinal(sealed)
        }

    /** First 8 bytes of SHA-256 of a raw public key, hex. Used to recognise a paired phone before connecting. */
    fun fingerprint(rawPub: ByteArray): String = sha256(rawPub).take(8).joinToString("") { "%02x".format(it) }

    fun sasCode(bytes: ByteArray): String = "%06d".format(BigInteger(1, bytes).mod(BigInteger.valueOf(1_000_000)).toInt())

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
