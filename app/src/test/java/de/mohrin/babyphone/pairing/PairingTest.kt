package de.mohrin.babyphone.pairing

import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {

    // --- LineMac ---

    @Test
    fun lineMacRoundTripAndOrder() {
        val key = ByteArray(32) { it.toByte() }
        val tx = LineMac(key)
        val rx = LineMac(key)
        val a = tx.sign("""{"type":"ping","seq":1,"ts":2}""")
        val b = tx.sign("""{"type":"ping","seq":2,"ts":3}""")
        assertTrue(a.endsWith("\"}"))
        assertTrue(a.contains(",\"mac\":\""))
        assertEquals("""{"type":"ping","seq":1,"ts":2}""", rx.open(a))
        assertEquals("""{"type":"ping","seq":2,"ts":3}""", rx.open(b))
    }

    @Test
    fun lineMacRejectsReplayReorderTamperAndMissingMac() {
        val key = ByteArray(32) { 7 }
        val tx = LineMac(key)
        val a = tx.sign("""{"type":"monitor","on":true}""")
        val b = tx.sign("""{"type":"monitor","on":false}""")
        assertNull("reordered", LineMac(key).open(b))
        val rx = LineMac(key)
        assertNotNull(rx.open(a))
        assertNull("replayed", rx.open(a))
        assertNull("tampered", LineMac(key).open(a.replace("true", "fals")))
        assertNull("no mac", LineMac(key).open("""{"type":"monitor","on":true}"""))
        assertNull("other key", LineMac(ByteArray(32)).open(a))
    }

    // --- PairingCode ---

    @Test
    fun codeAlphabetAndNormalize() {
        repeat(200) {
            val c = PairingCode.generate()
            assertEquals(4, c.length)
            assertTrue(c.all { it in PairingCode.ALPHABET })
        }
        assertEquals("KXMB", PairingCode.normalize(" kx-mb "))
        assertNull(PairingCode.normalize("KXM"))
        assertNull(PairingCode.normalize("KXMO")) // O never appears in a code
        assertNull(PairingCode.normalize("KX1B"))
        assertEquals("ABCD", PairingCode.filterInput("ab1c-de"))
    }

    // --- handshakes over an in-memory link (same framing and MACs as the socket) ---

    private class Side(val name: String) {
        var handshake: Handshake? = null
        var peer: Side? = null
        var signer: LineMac? = null
        var verifier: LineMac? = null
        val inbox = ArrayDeque<String>()
        val delivered = ArrayList<Message>()
        var closedWith: String? = null
        var peerBye: String? = null
        var macError = false

        val link = object : HandshakeLink {
            override fun send(message: Message) = transmit(message)
            override fun sendThenSign(message: Message, lineKey: ByteArray) {
                transmit(message)
                signer = LineMac(lineKey)
            }
            override fun verifyIncoming(lineKey: ByteArray) {
                verifier = LineMac(lineKey)
            }
            override fun deliver(hello: Message.Hello) {
                delivered += hello
            }
            override fun fail(reason: String) {
                transmit(Message.Bye(reason))
                closedWith = reason
            }
        }

        fun transmit(message: Message) {
            if (closedWith != null) return
            val json = Protocol.encode(message)
            peer!!.inbox.addLast(signer?.sign(json) ?: json)
        }

        /** Processes one line; false if nothing was queued. */
        fun step(): Boolean {
            val line = inbox.removeFirstOrNull() ?: return false
            if (closedWith != null) return true
            val v = verifier
            val json = if (v == null) line else v.open(line)
            if (json == null) {
                macError = true
                closedWith = "mac"
                return true
            }
            when (val msg = Protocol.decode(json)) {
                is Message.Bye -> {
                    peerBye = msg.reason
                    closedWith = "peer bye"
                }
                else -> {
                    val h = handshake!!
                    if (!h.done) h.onMessage(link, msg) else delivered += msg
                }
            }
            return true
        }
    }

    private fun run(parent: Side, baby: Side) {
        parent.handshake!!.onStart(parent.link)
        baby.handshake!!.onStart(baby.link)
        var guard = 0
        while ((parent.step() or baby.step()) && guard++ < 100) Unit
    }

    private val parentId = "00112233445566778899aabbccddeeff"
    private val babyId = "ffeeddccbbaa99887766554433221100"

    private fun connect(
        parentStore: TrustStore, pairing: BabyPairing, code: String?, pid: String = parentId,
    ): Triple<Side, Side, ParentHandshake> {
        val p = Side("parent")
        val b = Side("baby")
        p.peer = b
        b.peer = p
        val ph = ParentHandshake(pid, "Pixel 7a", Protocol.CAPS, true, parentStore, code)
        p.handshake = ph
        b.handshake = BabyHandshake(babyId, "Pixel 3", Protocol.CAPS, pairing)
        run(p, b)
        return Triple(p, b, ph)
    }

    @Test
    fun pairingThenAuthentication() {
        val parentStore = MemoryTrustStore()
        val babyStore = MemoryTrustStore()
        val pairing = BabyPairing(babyStore)
        val code = pairing.currentCode()!!

        val (p, b, ph) = connect(parentStore, pairing, code.lowercase())
        assertTrue(ph.done)
        assertTrue(ph.pairedNow)
        assertTrue(b.handshake!!.done)
        assertEquals(babyId, ph.babyId)
        // Both stored the same key; the code is used up.
        assertArrayEquals(parentStore.get(babyId)!!.key, babyStore.get(parentId)!!.key)
        assertEquals("Pixel 7a", babyStore.get(parentId)!!.name)
        assertNotEquals(code, pairing.currentCode())
        assertEquals("Pixel 7a", pairing.state.value.justPaired)
        // Each side got the other's hello, and later lines carry valid MACs both ways.
        assertTrue(p.delivered.single() is Message.Hello)
        assertTrue(b.delivered.single() is Message.Hello)
        b.transmit(Message.Status(BabyStatus(monitoring = false)))
        p.transmit(Message.Monitor(true))
        run(p, b)
        assertEquals(false, (p.delivered.last() as Message.Status).status.monitoring)
        assertEquals(Message.Monitor(true), b.delivered.last())
        assertFalse(p.macError || b.macError)

        // Next connection: no code, the stored key is enough.
        val (p2, b2, ph2) = connect(parentStore, pairing, null)
        assertTrue(ph2.done)
        assertFalse(ph2.pairedNow)
        assertTrue(b2.handshake!!.done)
        assertNull(p2.closedWith)
    }

    @Test
    fun wrongCodeIsCountedAndNothingIsStored() {
        val parentStore = MemoryTrustStore()
        val pairing = BabyPairing(MemoryTrustStore())
        val wrong = if (pairing.currentCode() == "AAAA") "BBBB" else "AAAA"
        val (p, b, ph) = connect(parentStore, pairing, wrong)
        assertFalse(ph.done)
        assertEquals(Protocol.BYE_WRONG_CODE, p.peerBye)
        assertEquals(Protocol.BYE_WRONG_CODE, b.closedWith)
        assertTrue(p.delivered.isEmpty())
        assertTrue(b.delivered.isEmpty())
        assertNull(parentStore.get(babyId))
        assertEquals(1, pairing.state.value.wrongAttempts)
    }

    @Test
    fun codeChangesAfterThreeWrongAndBlocksAfterTen() {
        val pairing = BabyPairing(MemoryTrustStore())
        val first = pairing.currentCode()
        repeat(3) { pairing.onWrongCode() }
        assertNotEquals(first, pairing.currentCode()) // (1 in 331,776 to collide)
        repeat(6) { assertFalse(pairing.onWrongCode()) }
        assertTrue(pairing.onWrongCode()) // the 10th
        assertNull(pairing.currentCode())
        assertTrue(pairing.state.value.blocked)
        // Blocked: even the right code (there is none to know) is refused.
        val (p, _, _) = connect(MemoryTrustStore(), pairing, "ABCD")
        assertEquals(Protocol.BYE_PAIRING_BLOCKED, p.peerBye)
        pairing.newCode()
        val (_, _, ph) = connect(MemoryTrustStore(), pairing, pairing.currentCode())
        assertTrue(ph.done)
    }

    @Test
    fun parentWithoutKeyAsksForTheCode() {
        val (p, b, ph) = connect(MemoryTrustStore(), BabyPairing(MemoryTrustStore()), null)
        assertFalse(ph.done)
        assertEquals(ParentHandshake.Failure.PAIRING_NEEDED, ph.failure)
        assertEquals(Protocol.BYE_PAIRING_NEEDED, p.closedWith)
        assertEquals(babyId, ph.babyId)
        assertEquals("Pixel 3", ph.babyName)
        assertTrue(b.delivered.isEmpty())
    }

    @Test
    fun babyThatForgotTheParentSaysNotPaired() {
        val parentStore = MemoryTrustStore()
        val pairing = BabyPairing(MemoryTrustStore())
        assertTrue(connect(parentStore, pairing, pairing.currentCode()).third.done)
        pairing.removeAll()
        val (p, _, ph) = connect(parentStore, pairing, null)
        assertFalse(ph.done)
        assertEquals(Protocol.BYE_NOT_PAIRED, p.peerBye)
    }

    @Test
    fun wrongKeyOnEitherSideFails() {
        val parentStore = MemoryTrustStore()
        val babyStore = MemoryTrustStore()
        val pairing = BabyPairing(babyStore)
        assertTrue(connect(parentStore, pairing, pairing.currentCode()).third.done)
        // The parent's key is wrong: the baby refuses it (it proves first).
        val good = parentStore.get(babyId)!!
        parentStore.put(good.copy(key = ByteArray(32)))
        val (p, b, ph) = connect(parentStore, pairing, null)
        assertEquals(Protocol.BYE_NOT_PAIRED, p.peerBye)
        assertFalse(ph.done || b.handshake!!.done)
        // The baby's key is wrong (an impostor that knows the parent's id): the parent refuses it.
        parentStore.put(good)
        babyStore.put(babyStore.get(parentId)!!.copy(key = ByteArray(32) { 1 }))
        val (p2, _, ph2) = connect(parentStore, pairing, null)
        assertEquals(Protocol.BYE_NOT_PAIRED, p2.peerBye) // the baby already refuses the parent's proof
        assertFalse(ph2.done)
    }

    @Test
    fun impostorBabyWithoutTheKeyIsNotAccepted() {
        // A fake baby unit answers with auth_ok but cannot compute the proof.
        val parentStore = MemoryTrustStore()
        parentStore.put(TrustedPeer(babyId, "Pixel 3", ByteArray(32) { 3 }, 0))
        val p = Side("parent")
        val fake = Side("fake")
        p.peer = fake
        fake.peer = p
        val ph = ParentHandshake(parentId, "Pixel 7a", Protocol.CAPS, true, parentStore, null)
        p.handshake = ph
        fake.handshake = object : Handshake {
            override val done = false
            override fun onStart(link: HandshakeLink) = Unit
            override fun onMessage(link: HandshakeLink, msg: Message) {
                if (msg is Message.Hello) {
                    link.send(Message.Hello(Protocol.VERSION, de.mohrin.babyphone.protocol.Role.BABY, "Pixel 3", id = babyId, nonce = de.mohrin.babyphone.protocol.Base64Codec.encode(ByteArray(16))))
                } else if (msg is Message.Auth) {
                    link.send(Message.AuthOk(de.mohrin.babyphone.protocol.Base64Codec.encode(ByteArray(32))))
                }
            }
        }
        run(p, fake)
        assertFalse(ph.done)
        assertEquals(ParentHandshake.Failure.AUTH_FAILED, ph.failure)
        assertEquals(Protocol.BYE_AUTH_FAILED, p.closedWith)
        assertTrue(p.delivered.isEmpty())
    }

    @Test
    fun versionOneParentIsRefused() {
        val b = Side("baby")
        val p = Side("old parent")
        b.peer = p
        p.peer = b
        b.handshake = BabyHandshake(babyId, "Pixel 3", Protocol.CAPS, BabyPairing(MemoryTrustStore()))
        p.handshake = object : Handshake {
            override val done = false
            override fun onStart(link: HandshakeLink) = link.send(Message.Hello(1, de.mohrin.babyphone.protocol.Role.PARENT, "old"))
            override fun onMessage(link: HandshakeLink, msg: Message) = Unit
        }
        run(p, b)
        assertEquals(Protocol.BYE_UNSUPPORTED_PROTOCOL, p.peerBye)
    }

    @Test
    fun publicKeyValidation() {
        val kp = PairingCrypto.newKeyPair()
        val enc = PairingCrypto.encodePublicKey(kp.public as java.security.interfaces.ECPublicKey)
        assertEquals(65, enc.size)
        assertNotNull(PairingCrypto.decodePublicKey(enc))
        val bad = enc.copyOf().also { it[64] = (it[64] + 1).toByte() } // not on the curve
        assertNull(PairingCrypto.decodePublicKey(bad))
        assertNull(PairingCrypto.decodePublicKey(enc.copyOf(64)))
        assertNull(PairingCrypto.decodePublicKey(ByteArray(65)))
    }
}
