package de.mohrin.babyphone.pairing

import de.mohrin.babyphone.protocol.Base64Codec
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.Role
import java.security.KeyPair
import java.security.interfaces.ECPublicKey

/**
 * What a handshake may do with its connection. Implemented by SignalingConnection; in tests by
 * an in-memory pipe. All calls happen on the connection's reader thread (or in [Handshake.onStart]).
 */
interface HandshakeLink {
    fun send(message: Message)
    /** Sends [message]; every LATER outgoing line is signed with [lineKey] (order kept). */
    fun sendThenSign(message: Message, lineKey: ByteArray)
    /** Every later incoming line must carry a valid MAC with [lineKey]. */
    fun verifyIncoming(lineKey: ByteArray)
    /** Authenticated: [hello] (the peer's) goes to the normal message processing. */
    fun deliver(hello: Message.Hello)
    /** Ends the connection with `bye` [reason]. */
    fun fail(reason: String)
}

/**
 * The version-2 handshake of one connection. Until [done], every message except ping/pong/bye
 * goes to [onMessage] instead of the connection's listener.
 */
interface Handshake {
    val done: Boolean
    fun onStart(link: HandshakeLink)
    fun onMessage(link: HandshakeLink, msg: Message)
}

private fun b64(bytes: ByteArray) = Base64Codec.encode(bytes)
private fun unb64(s: String?, size: Int): ByteArray? = s?.let { Base64Codec.decode(it) }?.takeIf { it.size == size }

/**
 * Parent side. With [pairCode] it pairs (the user typed the code), else it authenticates with the
 * key stored for the baby unit, or - without one - ends the connection with
 * [Protocol.BYE_PAIRING_NEEDED] and reports [Failure.PAIRING_NEEDED] (the user is asked for the code).
 */
class ParentHandshake(
    private val parentId: String,
    private val parentName: String,
    private val caps: Set<String>,
    private val video: Boolean,
    private val store: TrustStore,
    private val pairCode: String?,
    private val log: (String) -> Unit = {},
    private val wallClock: () -> Long = System::currentTimeMillis,
) : Handshake {
    enum class Failure { PAIRING_NEEDED, AUTH_FAILED, PROTOCOL }

    private enum class Step { START, HELLO_SENT, AWAIT_PAIRED, AWAIT_AUTH_OK, DONE, FAILED }

    @Volatile private var step = Step.START
    @Volatile var failure: Failure? = null
        private set
    /** The baby unit's id and name from its hello, null before. */
    @Volatile var babyId: String? = null
        private set
    @Volatile var babyName: String? = null
        private set
    /** Pairing succeeded on this connection (the key is stored). */
    @Volatile var pairedNow = false
        private set

    override val done: Boolean get() = step == Step.DONE

    private val nonceP = PairingCrypto.randomBytes(PairingCrypto.NONCE_BYTES)
    private val keyPair: KeyPair? = if (pairCode != null) PairingCrypto.newKeyPair() else null
    private var babyHello: Message.Hello? = null
    private var expectedProof: ByteArray? = null
    private var pendingKey: ByteArray? = null
    private var lineKeyB2P: ByteArray? = null

    override fun onStart(link: HandshakeLink) {
        if (step != Step.START) return
        step = Step.HELLO_SENT
        link.send(
            Message.Hello(
                Protocol.VERSION, Role.PARENT, parentName, caps, video = video,
                id = parentId, nonce = b64(nonceP), pair = keyPair != null,
                pub = keyPair?.let { b64(PairingCrypto.encodePublicKey(it.public as ECPublicKey)) },
            ),
        )
    }

    override fun onMessage(link: HandshakeLink, msg: Message) {
        when (step) {
            Step.HELLO_SENT -> if (msg is Message.Hello) onBabyHello(link, msg) else log("ignored ${msg.type} before the baby's hello")
            Step.AWAIT_PAIRED -> if (msg is Message.Paired) onProof(link, msg.mac) else log("ignored ${msg.type} while pairing")
            Step.AWAIT_AUTH_OK -> if (msg is Message.AuthOk) onProof(link, msg.mac) else log("ignored ${msg.type} while authenticating")
            else -> Unit
        }
    }

    private fun onBabyHello(link: HandshakeLink, hello: Message.Hello) {
        if (hello.proto != Protocol.VERSION || hello.role != Role.BABY) {
            fail(link, Failure.PROTOCOL, Protocol.BYE_UNSUPPORTED_PROTOCOL, "baby hello proto=${hello.proto} role=${hello.role.wire}")
            return
        }
        val bid = hello.id
        val nonceB = unb64(hello.nonce, PairingCrypto.NONCE_BYTES)
        if (bid == null || !PairingCrypto.isValidDeviceId(bid) || nonceB == null) {
            fail(link, Failure.PROTOCOL, Protocol.BYE_UNSUPPORTED_PROTOCOL, "baby hello without a valid id/nonce")
            return
        }
        babyId = bid
        babyName = hello.name
        babyHello = hello
        val a = PairingCrypto.authTranscript(parentId, bid, nonceP, nonceB)
        val kp = keyPair
        if (kp != null) {
            val pubB = unb64(hello.pub, PairingCrypto.PUBLIC_KEY_BYTES)?.let { PairingCrypto.decodePublicKey(it) }
            if (pubB == null) {
                fail(link, Failure.PROTOCOL, Protocol.BYE_UNSUPPORTED_PROTOCOL, "baby hello without a valid public key")
                return
            }
            val pubP = PairingCrypto.encodePublicKey(kp.public as ECPublicKey)
            val z = PairingCrypto.sharedSecret(kp, pubB)
            val t = PairingCrypto.pairTranscript(parentId, bid, nonceP, nonceB, pubP, PairingCrypto.encodePublicKey(pubB), z)
            val codeKey = PairingCrypto.codeKey(pairCode!!)
            val k = PairingCrypto.longTermKey(z, t)
            pendingKey = k
            expectedProof = PairingCrypto.pairProofBaby(codeKey, t)
            val ks = PairingCrypto.sessionKey(k, a)
            lineKeyB2P = PairingCrypto.lineKeyBabyToParent(ks)
            step = Step.AWAIT_PAIRED
            link.sendThenSign(Message.Pair(b64(PairingCrypto.pairProofParent(codeKey, t))), PairingCrypto.lineKeyParentToBaby(ks))
        } else {
            val k = store.get(bid)?.key
            if (k == null) {
                fail(link, Failure.PAIRING_NEEDED, Protocol.BYE_PAIRING_NEEDED, "not paired with baby unit \"${hello.name}\" yet")
                return
            }
            expectedProof = PairingCrypto.authProofBaby(k, a)
            val ks = PairingCrypto.sessionKey(k, a)
            lineKeyB2P = PairingCrypto.lineKeyBabyToParent(ks)
            step = Step.AWAIT_AUTH_OK
            link.sendThenSign(Message.Auth(b64(PairingCrypto.authProofParent(k, a))), PairingCrypto.lineKeyParentToBaby(ks))
        }
    }

    private fun onProof(link: HandshakeLink, macB64: String) {
        val proof = unb64(macB64, 32)
        val expected = expectedProof
        if (proof == null || expected == null || !PairingCrypto.equal(proof, expected)) {
            fail(link, Failure.AUTH_FAILED, Protocol.BYE_AUTH_FAILED, "the baby unit's proof is wrong")
            return
        }
        pendingKey?.let { k ->
            store.put(TrustedPeer(babyId!!, babyName ?: "?", k, wallClock()))
            pairedNow = true
            log("paired with baby unit \"$babyName\"")
        }
        link.verifyIncoming(lineKeyB2P!!)
        step = Step.DONE
        link.deliver(babyHello!!)
    }

    private fun fail(link: HandshakeLink, f: Failure, bye: String, why: String) {
        failure = f
        step = Step.FAILED
        log("handshake failed: $why")
        link.fail(bye)
    }
}

/**
 * Baby side. Answers the parent's hello with its own (id, nonce, and its public key when the
 * parent pairs), then accepts only `auth` with the stored key of that parent, or `pair` with the
 * current code of [pairing]. Wrong attempts are counted there.
 */
class BabyHandshake(
    private val babyId: String,
    private val babyName: String,
    private val caps: Set<String>,
    private val pairing: BabyPairing,
    private val log: (String) -> Unit = {},
) : Handshake {
    private enum class Step { AWAIT_HELLO, AWAIT_AUTH, AWAIT_PAIR, DONE, FAILED }

    @Volatile private var step = Step.AWAIT_HELLO
    override val done: Boolean get() = step == Step.DONE
    /** The parent's device id once its hello was read ("" before). */
    val peerId: String get() = parentId
    /** The parent unit was paired on this connection. */
    @Volatile var pairedNow = false
        private set
    /** Why the handshake failed (a bye reason), null if it did not. */
    @Volatile var failureReason: String? = null
        private set

    private val nonceB = PairingCrypto.randomBytes(PairingCrypto.NONCE_BYTES)
    private var keyPair: KeyPair? = null
    private var parentHello: Message.Hello? = null
    @Volatile private var parentId = ""
    private var nonceP = ByteArray(0)
    private var pubP: ECPublicKey? = null

    override fun onStart(link: HandshakeLink) = Unit

    override fun onMessage(link: HandshakeLink, msg: Message) {
        when (step) {
            Step.AWAIT_HELLO -> if (msg is Message.Hello) onParentHello(link, msg) else log("ignored ${msg.type} before the parent's hello")
            Step.AWAIT_AUTH -> if (msg is Message.Auth) onAuth(link, msg) else fail(link, Protocol.BYE_NOT_PAIRED, "expected auth, got ${msg.type}")
            Step.AWAIT_PAIR -> if (msg is Message.Pair) onPair(link, msg) else fail(link, Protocol.BYE_WRONG_CODE, "expected pair, got ${msg.type}")
            else -> Unit
        }
    }

    private fun onParentHello(link: HandshakeLink, hello: Message.Hello) {
        if (hello.proto != Protocol.VERSION || hello.role != Role.PARENT) {
            fail(link, Protocol.BYE_UNSUPPORTED_PROTOCOL, "parent hello proto=${hello.proto} role=${hello.role.wire}")
            return
        }
        val pid = hello.id
        val np = unb64(hello.nonce, PairingCrypto.NONCE_BYTES)
        if (pid == null || !PairingCrypto.isValidDeviceId(pid) || np == null) {
            fail(link, Protocol.BYE_UNSUPPORTED_PROTOCOL, "parent hello without a valid id/nonce")
            return
        }
        parentId = pid
        nonceP = np
        parentHello = hello
        var pubB: String? = null
        if (hello.pair) {
            val p = unb64(hello.pub, PairingCrypto.PUBLIC_KEY_BYTES)?.let { PairingCrypto.decodePublicKey(it) }
            if (p == null) {
                fail(link, Protocol.BYE_UNSUPPORTED_PROTOCOL, "pairing hello without a valid public key")
                return
            }
            pubP = p
            val kp = PairingCrypto.newKeyPair()
            keyPair = kp
            pubB = b64(PairingCrypto.encodePublicKey(kp.public as ECPublicKey))
            step = Step.AWAIT_PAIR
        } else {
            step = Step.AWAIT_AUTH
        }
        link.send(Message.Hello(Protocol.VERSION, Role.BABY, babyName, caps, id = babyId, nonce = b64(nonceB), pub = pubB))
    }

    private fun onAuth(link: HandshakeLink, msg: Message.Auth) {
        val k = pairing.parentKey(parentId)
        if (k == null) {
            fail(link, Protocol.BYE_NOT_PAIRED, "parent unit \"${parentHello?.name}\" is not paired")
            return
        }
        val a = PairingCrypto.authTranscript(parentId, babyId, nonceP, nonceB)
        val proof = unb64(msg.mac, 32)
        if (proof == null || !PairingCrypto.equal(proof, PairingCrypto.authProofParent(k, a))) {
            fail(link, Protocol.BYE_NOT_PAIRED, "parent unit \"${parentHello?.name}\" sent a wrong key proof")
            return
        }
        accept(link, k, a, Message.AuthOk(b64(PairingCrypto.authProofBaby(k, a))))
    }

    private fun onPair(link: HandshakeLink, msg: Message.Pair) {
        val code = pairing.currentCode()
        if (code == null) {
            fail(link, Protocol.BYE_PAIRING_BLOCKED, "pairing is blocked (too many wrong codes)")
            return
        }
        val kp = keyPair!!
        val pp = pubP!!
        val z = PairingCrypto.sharedSecret(kp, pp)
        val t = PairingCrypto.pairTranscript(
            parentId, babyId, nonceP, nonceB, PairingCrypto.encodePublicKey(pp), PairingCrypto.encodePublicKey(kp.public as ECPublicKey), z,
        )
        val codeKey = PairingCrypto.codeKey(code)
        val proof = unb64(msg.mac, 32)
        if (proof == null || !PairingCrypto.equal(proof, PairingCrypto.pairProofParent(codeKey, t))) {
            val blocked = pairing.onWrongCode()
            fail(link, if (blocked) Protocol.BYE_PAIRING_BLOCKED else Protocol.BYE_WRONG_CODE, "wrong pairing code from \"${parentHello?.name}\"")
            return
        }
        val k = PairingCrypto.longTermKey(z, t)
        pairing.onPaired(parentId, parentHello?.name ?: "?", k)
        pairedNow = true
        log("paired with parent unit \"${parentHello?.name}\"")
        val a = PairingCrypto.authTranscript(parentId, babyId, nonceP, nonceB)
        accept(link, k, a, Message.Paired(b64(PairingCrypto.pairProofBaby(codeKey, t))))
    }

    private fun accept(link: HandshakeLink, k: ByteArray, a: ByteArray, answer: Message) {
        val ks = PairingCrypto.sessionKey(k, a)
        // The parent signs everything after its auth/pair: check that from the next line on.
        link.verifyIncoming(PairingCrypto.lineKeyParentToBaby(ks))
        step = Step.DONE
        link.sendThenSign(answer, PairingCrypto.lineKeyBabyToParent(ks))
        link.deliver(parentHello!!)
    }

    private fun fail(link: HandshakeLink, reason: String, why: String) {
        failureReason = reason
        step = Step.FAILED
        log("handshake failed: $why")
        link.fail(reason)
    }
}
