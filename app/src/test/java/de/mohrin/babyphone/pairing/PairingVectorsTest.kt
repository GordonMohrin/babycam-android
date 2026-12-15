package de.mohrin.babyphone.pairing

import de.mohrin.babyphone.protocol.Base64Codec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec

/**
 * Fixed inputs -> fixed outputs (docs/PROTOCOL.md "Test vectors"): the iOS parent unit must get
 * exactly the same bytes. The private keys are fixed here only for the vectors; real phones use
 * fresh random keys for every pairing.
 */
class PairingVectorsTest {
    private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val gx = BigInteger("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16)
    private val gy = BigInteger("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16)

    private fun add(a: Pair<BigInteger, BigInteger>?, b: Pair<BigInteger, BigInteger>?): Pair<BigInteger, BigInteger>? {
        if (a == null) return b
        if (b == null) return a
        val (x1, y1) = a
        val (x2, y2) = b
        if (x1 == x2 && (y1 + y2).mod(p) == BigInteger.ZERO) return null
        val l = if (x1 == x2 && y1 == y2) {
            (x1 * x1 * BigInteger.valueOf(3) - BigInteger.valueOf(3)).mod(p) * (y1 * BigInteger.TWO).modInverse(p)
        } else {
            (y2 - y1).mod(p) * (x2 - x1).mod(p).modInverse(p)
        }.mod(p)
        val x3 = (l * l - x1 - x2).mod(p)
        val y3 = (l * (x1 - x3) - y1).mod(p)
        return x3 to y3
    }

    private fun mul(d: BigInteger): Pair<BigInteger, BigInteger> {
        var r: Pair<BigInteger, BigInteger>? = null
        var q: Pair<BigInteger, BigInteger>? = gx to gy
        for (i in 0 until d.bitLength()) {
            if (d.testBit(i)) r = add(r, q)
            q = add(q, q)
        }
        return r!!
    }

    private fun keyPair(d: BigInteger): KeyPair {
        val params = (PairingCrypto.newKeyPair().public as ECPublicKey).params
        val (x, y) = mul(d)
        val kf = KeyFactory.getInstance("EC")
        return KeyPair(kf.generatePublic(ECPublicKeySpec(ECPoint(x, y), params)), kf.generatePrivate(ECPrivateKeySpec(d, params)))
    }

    @Test
    fun vectors() {
        val parentId = "00112233445566778899aabbccddeeff"
        val babyId = "ffeeddccbbaa99887766554433221100"
        val nonceP = ByteArray(16) { it.toByte() }
        val nonceB = ByteArray(16) { (16 + it).toByte() }
        val kpP = keyPair(BigInteger("11".repeat(32), 16))
        val kpB = keyPair(BigInteger("22".repeat(32), 16))
        val pubP = PairingCrypto.encodePublicKey(kpP.public as ECPublicKey)
        val pubB = PairingCrypto.encodePublicKey(kpB.public as ECPublicKey)
        val z = PairingCrypto.sharedSecret(kpP, kpB.public as ECPublicKey)
        assertArrayEquals(z, PairingCrypto.sharedSecret(kpB, kpP.public as ECPublicKey))
        val codeKey = PairingCrypto.codeKey("KXMB")
        val t = PairingCrypto.pairTranscript(parentId, babyId, nonceP, nonceB, pubP, pubB, z)
        val pairMac = PairingCrypto.pairProofParent(codeKey, t)
        val pairedMac = PairingCrypto.pairProofBaby(codeKey, t)
        val k = PairingCrypto.longTermKey(z, t)
        val a = PairingCrypto.authTranscript(parentId, babyId, nonceP, nonceB)
        val authMac = PairingCrypto.authProofParent(k, a)
        val authOkMac = PairingCrypto.authProofBaby(k, a)
        val ks = PairingCrypto.sessionKey(k, a)
        val p2b = PairingCrypto.lineKeyParentToBaby(ks)
        val b2p = PairingCrypto.lineKeyBabyToParent(ks)
        val line0 = LineMac(p2b).sign("""{"type":"monitor","on":true}""")
        val signer = LineMac(b2p)
        signer.sign("""{"type":"ping","seq":1,"ts":1000}""")
        val line1 = signer.sign("""{"type":"status","monitoring":false}""")

        val out = linkedMapOf(
            "nonceP (base64)" to Base64Codec.encode(nonceP),
            "nonceB (base64)" to Base64Codec.encode(nonceB),
            "pubP" to pubP.toHex(), "pubP (base64)" to Base64Codec.encode(pubP),
            "pubB" to pubB.toHex(), "Z" to z.toHex(), "codeKey" to codeKey.toHex(), "T" to t.toHex(),
            "pair.mac" to Base64Codec.encode(pairMac), "paired.mac" to Base64Codec.encode(pairedMac),
            "K" to k.toHex(), "A" to a.toHex(),
            "auth.mac" to Base64Codec.encode(authMac), "auth_ok.mac" to Base64Codec.encode(authOkMac),
            "Ks" to ks.toHex(), "lineKey p2b" to p2b.toHex(), "lineKey b2p" to b2p.toHex(),
            "p2b line #0" to line0, "b2p line #1" to line1,
        )
        out.forEach { (name, v) -> println("VECTOR $name = $v") }
        EXPECTED.forEach { (name, v) -> assertEquals(name, v, out[name]) }
    }

    companion object {
        /** Filled from the first run; any change of these values breaks the iOS interop. */
        val EXPECTED: Map<String, String> = mapOf(
            "nonceP (base64)" to "AAECAwQFBgcICQoLDA0ODw==",
            "nonceB (base64)" to "EBESExQVFhcYGRobHB0eHw==",
            "pubP" to "040217e617f0b6443928278f96999e69a23a4f2c152bdf6d6cdf66e5b80282d4ed194a7debcb97712d2dda3ca85aa8765a56f45fc758599652f2897c65306e5794",
            "pubP (base64)" to "BAIX5hfwtkQ5KCePlpmeaaI6TywVK99tbN9m5bgCgtTtGUp968uXcS0t2jyoWqh2Wlb0X8dYWZZS8ol8ZTBuV5Q=",
            "pubB" to "04d65a93977caa3d1b081852ff57a79e465f1660577304baead505dd3a48589cf350185e895372df6221ea3a137557e473fddb6755f05bd507c3c533fce9c91285",
            "Z" to "ccfc261f58193c98ca4ad4a53bbac6f0ee29bc4d48438090446908622ca79af6",
            "codeKey" to "09dedd52c036c753d020231f5b4ef8c3ee5ee8113b22949823205cac089e7219",
            "T" to "e672a7f43c77a4d6831f650095c48dafd1889426cb9d1f84d1a493c72e43b90c",
            "pair.mac" to "WKRi1NuAqqIR7qKP5kMd/jQrk4KV7OwaAj/dPQ/+fe8=",
            "paired.mac" to "cWwAPb17chsEJqhn5PmCxYvJdNK4u76ljJ7RXal69lM=",
            "K" to "e18448d5da9cff0181641d9e51a1e54eb2a562843694dc2d1b86ada4388b6b7a",
            "A" to "146ed288bc301e65f3e4240fc34475945579247252b3bb7bddc0f24a7d980d99",
            "auth.mac" to "+z8NAFc/Ddu79TshUtVixMj6IThSws9i2dXqxchxGlI=",
            "auth_ok.mac" to "7Wq+nYuWzf4vavaw6TNpPtPeFRXtoxz7lIVhPvF3OJA=",
            "Ks" to "289fc9046cb97a03c7014464e91a29e3b6f5b2ddd8742e060daa0ca1e704b5f0",
            "lineKey p2b" to "486660094d4acc8390450d355e838f3dc841ecdaa7b3f34d45f1bf9f09dc7287",
            "lineKey b2p" to "b8f494811ebc92ce68b84bf98a17b9b02fbbfb584ff1a04945d316af5b1e3657",
            "p2b line #0" to """{"type":"monitor","on":true,"mac":"Uz8fYUhHACQQCIUp3NGXyBZMoB+8NydBMtJSlZGst00="}""",
            "b2p line #1" to """{"type":"status","monitoring":false,"mac":"viOpzY3XdNQ7qjPsOh90Jtkv5oCf2GZtW3CZ4r/WdIE="}""",
        )
    }
}
