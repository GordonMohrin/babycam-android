package de.mohrin.babyphone.pairing

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptography of pairing and authentication (protocol version 2, docs/PROTOCOL.md
 * "Pairing and authentication"). Pure JVM (java.security / javax.crypto), no Android classes,
 * so it is unit-tested on the build machine. Every byte layout here is part of the protocol:
 * the iOS parent unit computes exactly the same values (see the test vectors in the doc).
 *
 * - Ephemeral key agreement: ECDH on P-256 (secp256r1); public keys travel as the 65-byte
 *   uncompressed X9.63 point `04 || X || Y`; the shared secret Z is the 32-byte X coordinate.
 * - The 4-letter code never travels: both sides prove knowledge of it with HMAC-SHA256 over a
 *   transcript that binds both ids, both nonces, both public keys and Z.
 * - The long-term key K (32 bytes, stored on both phones) is derived from Z; later connections
 *   only prove knowledge of K (challenge-response over fresh nonces) and derive a session key
 *   that authenticates every following line ([LineMac]).
 */
object PairingCrypto {
    const val NONCE_BYTES = 16
    const val ID_BYTES = 16
    const val KEY_BYTES = 32
    const val PUBLIC_KEY_BYTES = 65

    private val random = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    /** A new device id: 16 random bytes as 32 lower-case hex characters. */
    fun newDeviceId(): String = randomBytes(ID_BYTES).toHex()

    /** A device id as sent on the wire: exactly 32 lower-case hex characters. */
    fun isValidDeviceId(id: String): Boolean = id.length == ID_BYTES * 2 && id.all { it in '0'..'9' || it in 'a'..'f' }

    // --- P-256 ---

    private val p256: ECParameterSpec by lazy {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"))
        (g.generateKeyPair().public as ECPublicKey).params
    }

    fun newKeyPair(): KeyPair {
        val g = KeyPairGenerator.getInstance("EC")
        g.initialize(ECGenParameterSpec("secp256r1"), random)
        return g.generateKeyPair()
    }

    /** `04 || X || Y`, 65 bytes. */
    fun encodePublicKey(key: ECPublicKey): ByteArray {
        val out = ByteArray(PUBLIC_KEY_BYTES)
        out[0] = 4
        fixed32(key.w.affineX).copyInto(out, 1)
        fixed32(key.w.affineY).copyInto(out, 33)
        return out
    }

    /**
     * Decodes and validates a peer's public key (uncompressed point on P-256, not the point at
     * infinity, coordinates below p). Returns null for anything else: a protocol error.
     */
    fun decodePublicKey(bytes: ByteArray): ECPublicKey? {
        if (bytes.size != PUBLIC_KEY_BYTES || bytes[0].toInt() != 4) return null
        val x = BigInteger(1, bytes.copyOfRange(1, 33))
        val y = BigInteger(1, bytes.copyOfRange(33, 65))
        if (!isOnCurve(x, y)) return null
        return try {
            KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), p256)) as ECPublicKey
        } catch (e: Exception) {
            null
        }
    }

    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    internal fun isOnCurve(x: BigInteger, y: BigInteger): Boolean {
        if (x.signum() < 0 || y.signum() < 0 || x >= P || y >= P) return false
        // y^2 = x^3 - 3x + b (mod p)
        val left = y.multiply(y).mod(P)
        val right = x.pow(3).subtract(x.multiply(BigInteger.valueOf(3))).add(B).mod(P)
        return left == right
    }

    /** ECDH shared secret Z: the X coordinate of the shared point, 32 bytes. */
    fun sharedSecret(own: KeyPair, peer: ECPublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(own.private)
        ka.doPhase(peer, true)
        val z = ka.generateSecret()
        return if (z.size == 32) z else fixed32(BigInteger(1, z))
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size) // leading sign byte
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    // --- primitives ---

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        parts.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** Constant-time comparison. */
    fun equal(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private fun utf8(s: String) = s.toByteArray(Charsets.UTF_8)
    private val ZERO = byteArrayOf(0)

    // --- pairing (first connection, the parent knows the code) ---

    /** codeKey = SHA-256("babyphone-pair-code-v1|" + CODE), CODE = the 4 letters in upper case. */
    fun codeKey(code: String): ByteArray = sha256(utf8("babyphone-pair-code-v1|" + code.uppercase()))

    /**
     * T = SHA-256("babyphone-pair-v1" || parentId || 0x00 || babyId || 0x00 || nonceP || nonceB ||
     * pubP || pubB || Z). Ids are their 32 hex characters as UTF-8.
     */
    fun pairTranscript(
        parentId: String, babyId: String, nonceP: ByteArray, nonceB: ByteArray,
        pubP: ByteArray, pubB: ByteArray, z: ByteArray,
    ): ByteArray = sha256(
        utf8("babyphone-pair-v1"), utf8(parentId), ZERO, utf8(babyId), ZERO, nonceP, nonceB, pubP, pubB, z,
    )

    /** The parent's proof in `pair.mac`: HMAC(codeKey, "parent" || T). */
    fun pairProofParent(codeKey: ByteArray, t: ByteArray) = hmac(codeKey, utf8("parent"), t)

    /** The baby's proof in `paired.mac`: HMAC(codeKey, "baby" || T). */
    fun pairProofBaby(codeKey: ByteArray, t: ByteArray) = hmac(codeKey, utf8("baby"), t)

    /** Long-term key K = HMAC(Z, "babyphone-pair-key-v1" || T), stored on both phones. */
    fun longTermKey(z: ByteArray, t: ByteArray) = hmac(z, utf8("babyphone-pair-key-v1"), t)

    // --- authentication (every connection, also right after pairing) ---

    /** A = SHA-256("babyphone-auth-v1" || parentId || 0x00 || babyId || 0x00 || nonceP || nonceB). */
    fun authTranscript(parentId: String, babyId: String, nonceP: ByteArray, nonceB: ByteArray): ByteArray =
        sha256(utf8("babyphone-auth-v1"), utf8(parentId), ZERO, utf8(babyId), ZERO, nonceP, nonceB)

    /** `auth.mac` = HMAC(K, "parent" || A). */
    fun authProofParent(k: ByteArray, a: ByteArray) = hmac(k, utf8("parent"), a)

    /** `auth_ok.mac` = HMAC(K, "baby" || A). */
    fun authProofBaby(k: ByteArray, a: ByteArray) = hmac(k, utf8("baby"), a)

    /** Session key Ks = HMAC(K, "session" || A). */
    fun sessionKey(k: ByteArray, a: ByteArray) = hmac(k, utf8("session"), a)

    /** Line key of the parent -> baby direction: HMAC(Ks, "p2b"). */
    fun lineKeyParentToBaby(ks: ByteArray) = hmac(ks, utf8("p2b"))

    /** Line key of the baby -> parent direction: HMAC(Ks, "b2p"). */
    fun lineKeyBabyToParent(ks: ByteArray) = hmac(ks, utf8("b2p"))
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0) { "odd hex length" }
    return ByteArray(length / 2) { i -> substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
