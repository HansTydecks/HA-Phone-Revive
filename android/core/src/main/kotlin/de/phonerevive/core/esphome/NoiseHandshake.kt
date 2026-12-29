package de.phonerevive.core.esphome

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.SecureRandom

/**
 * Noise_NNpsk0_25519_ChaChaPoly_SHA256 in der Rolle "Responder", wie sie die ESPHome-API nutzt.
 * Umgesetzt nach der Noise-Spezifikation (Rev. 34), Abschnitte 5 und 9.
 */
class NoiseHandshake(private val psk: ByteArray, prologue: ByteArray, private val random: SecureRandom = SecureRandom()) {
    private var ck: ByteArray
    private var h: ByteArray
    private var k: ByteArray? = null
    private var n: Long = 0

    init {
        require(psk.size == 32) { "Noise-PSK muss 32 Byte lang sein" }
        val name = PROTOCOL_NAME.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= 32) name.copyOf(32) else sha256(name)
        ck = h.copyOf()
        mixHash(prologue)
    }

    /** Liest die erste Nachricht des Initiators (psk, e) und gibt die Nutzdaten zurück. */
    fun readMessage1(msg: ByteArray): ByteArray {
        if (msg.size < 32) throw NoiseException("Handshake-Nachricht zu kurz")
        mixKeyAndHash(psk)
        val re = msg.copyOfRange(0, 32)
        remoteEphemeral = re
        mixHash(re)
        mixKey(re)
        return decryptAndHash(msg.copyOfRange(32, msg.size))
    }

    private var remoteEphemeral: ByteArray? = null

    /** Schreibt die Antwort des Responders (e, ee) und liefert die beiden Transport-Ciphers. */
    fun writeMessage2(payload: ByteArray = ByteArray(0)): Pair<ByteArray, Transport> {
        val ePriv = ByteArray(X25519.SCALAR_SIZE).also { X25519.generatePrivateKey(random, it) }
        val ePub = ByteArray(X25519.POINT_SIZE).also { X25519.generatePublicKey(ePriv, 0, it, 0) }
        mixHash(ePub)
        mixKey(ePub)
        val shared = ByteArray(X25519.POINT_SIZE)
        if (!X25519.calculateAgreement(ePriv, 0, remoteEphemeral ?: throw NoiseException("Keine erste Nachricht"), 0, shared, 0)) {
            throw NoiseException("Ungültiger öffentlicher Schlüssel")
        }
        mixKey(shared)
        val ct = encryptAndHash(payload)
        val keys = hkdf(ck, ByteArray(0), 2)
        // c1: Initiator → Responder (wir entschlüsseln), c2: Responder → Initiator (wir verschlüsseln)
        return (ePub + ct) to Transport(CipherState(keys[0]), CipherState(keys[1]))
    }

    private fun mixHash(data: ByteArray) { h = sha256(h + data) }

    private fun mixKey(ikm: ByteArray) {
        val out = hkdf(ck, ikm, 2)
        ck = out[0]; k = out[1]; n = 0
    }

    private fun mixKeyAndHash(ikm: ByteArray) {
        val out = hkdf(ck, ikm, 3)
        ck = out[0]; mixHash(out[1]); k = out[2]; n = 0
    }

    private fun encryptAndHash(pt: ByteArray): ByteArray {
        val key = k
        val ct = if (key == null) pt else aead(true, key, n++, h, pt)
        mixHash(ct)
        return ct
    }

    private fun decryptAndHash(ct: ByteArray): ByteArray {
        val key = k
        val pt = if (key == null) ct else aead(false, key, n++, h, ct)
        mixHash(ct)
        return pt
    }

    class Transport(val decrypt: CipherState, val encrypt: CipherState)

    class CipherState(private val key: ByteArray) {
        private var nonce = 0L
        @Synchronized fun encrypt(pt: ByteArray): ByteArray = aead(true, key, nonce++, ByteArray(0), pt)
        @Synchronized fun decrypt(ct: ByteArray): ByteArray = aead(false, key, nonce++, ByteArray(0), ct)
    }

    companion object {
        const val PROTOCOL_NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256"

        fun sha256(data: ByteArray): ByteArray {
            val d = SHA256Digest(); d.update(data, 0, data.size)
            return ByteArray(32).also { d.doFinal(it, 0) }
        }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
            val m = HMac(SHA256Digest()); m.init(KeyParameter(key)); m.update(data, 0, data.size)
            return ByteArray(32).also { m.doFinal(it, 0) }
        }

        fun hkdf(chainingKey: ByteArray, ikm: ByteArray, count: Int): List<ByteArray> {
            val temp = hmac(chainingKey, ikm)
            val out = ArrayList<ByteArray>()
            var prev = ByteArray(0)
            for (i in 1..count) {
                prev = hmac(temp, prev + byteArrayOf(i.toByte()))
                out.add(prev)
            }
            return out
        }

        fun aead(encrypt: Boolean, key: ByteArray, n: Long, ad: ByteArray, input: ByteArray): ByteArray {
            val nonce = ByteArray(12)
            for (i in 0 until 8) nonce[4 + i] = (n ushr (8 * i)).toByte()
            val c = ChaCha20Poly1305()
            c.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, ad))
            val out = ByteArray(c.getOutputSize(input.size))
            var len = c.processBytes(input, 0, input.size, out, 0)
            try {
                len += c.doFinal(out, len)
            } catch (e: Exception) {
                throw NoiseException("Entschlüsselung fehlgeschlagen (falscher Schlüssel?)")
            }
            return if (len == out.size) out else out.copyOf(len)
        }
    }
}

class NoiseException(msg: String) : Exception(msg)
