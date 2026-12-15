package de.mohrin.babyphone.signaling

import de.mohrin.babyphone.pairing.BabyHandshake
import de.mohrin.babyphone.pairing.BabyPairing
import de.mohrin.babyphone.pairing.MemoryTrustStore
import de.mohrin.babyphone.pairing.ParentHandshake
import de.mohrin.babyphone.pairing.TrustStore
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The version-2 handshake and the line MACs over a real loopback socket. */
class SignalingAuthTest {
    private class End(val conn: SignalingConnection, val messages: LinkedBlockingQueue<Message>, val closed: CountDownLatch, val reason: AtomicReference<String>)

    private fun end(socket: Socket, label: String, hs: de.mohrin.babyphone.pairing.Handshake): End {
        val q = LinkedBlockingQueue<Message>()
        val closed = CountDownLatch(1)
        val reason = AtomicReference<String>()
        val c = SignalingConnection(socket, label, object : SignalingConnection.Listener {
            override fun onMessage(connection: SignalingConnection, message: Message) { q.put(message) }
            override fun onClosed(connection: SignalingConnection, why: String) {
                reason.set(why)
                closed.countDown()
            }
        }, hs)
        return End(c, q, closed, reason)
    }

    private fun connect(parentStore: TrustStore, pairing: BabyPairing, code: String?): kotlin.Pair<End, End> {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        val accepted = server.accept()
        server.close()
        val baby = end(accepted, "baby", BabyHandshake("ffeeddccbbaa99887766554433221100", "Pixel 3", Protocol.CAPS, pairing))
        val parent = end(
            client, "parent",
            ParentHandshake("00112233445566778899aabbccddeeff", "Pixel 7a", Protocol.CAPS, true, parentStore, code),
        )
        baby.conn.start()
        parent.conn.start()
        return parent to baby
    }

    @Test
    fun pairAuthenticateAndExchangeSignedLines() {
        val store = MemoryTrustStore()
        val pairing = BabyPairing(MemoryTrustStore())
        val (parent, baby) = connect(store, pairing, pairing.currentCode())
        val babyHello = parent.messages.poll(5, TimeUnit.SECONDS) as Message.Hello
        val parentHello = baby.messages.poll(5, TimeUnit.SECONDS) as Message.Hello
        assertEquals("Pixel 3", babyHello.name)
        assertEquals("Pixel 7a", parentHello.name)
        assertTrue(parent.conn.authenticated && baby.conn.authenticated)
        // Many lines both ways, with pings in between (all signed and checked in order).
        repeat(50) {
            baby.conn.send(Message.Status(BabyStatus(monitoring = it % 2 == 0)))
            parent.conn.send(Message.Monitor(it % 2 == 1))
        }
        repeat(50) {
            assertEquals(it % 2 == 0, (parent.messages.poll(5, TimeUnit.SECONDS) as Message.Status).status.monitoring)
            assertEquals(Message.Monitor(it % 2 == 1), baby.messages.poll(5, TimeUnit.SECONDS))
        }
        Thread.sleep(2_500) // a few signed pings
        assertEquals(1L, parent.closed.count)
        // An authenticated bye ends the connection with its reason.
        baby.conn.close(Protocol.BYE_STOPPED_BY_USER, sendBye = true)
        assertTrue(parent.closed.await(5, TimeUnit.SECONDS))
        assertEquals("peer said bye: stopped_by_user", parent.reason.get())

        // Second connection: authenticated with the stored key, no code.
        val (p2, b2) = connect(store, pairing, null)
        assertTrue(p2.messages.poll(5, TimeUnit.SECONDS) is Message.Hello)
        assertTrue(b2.messages.poll(5, TimeUnit.SECONDS) is Message.Hello)
        p2.conn.close("done", sendBye = true)
    }

    @Test
    fun nothingButTheHandshakeGoesOutBeforeAuthentication() {
        val pairing = BabyPairing(MemoryTrustStore())
        val (parent, baby) = connect(MemoryTrustStore(), pairing, "ZZZZ".takeIf { it != pairing.currentCode() } ?: "YYYY")
        // The app may try to send early; it is dropped, never reaches the peer.
        parent.conn.send(Message.Monitor(true))
        assertTrue(parent.closed.await(5, TimeUnit.SECONDS))
        assertEquals("peer said bye: ${Protocol.BYE_WRONG_CODE}", parent.reason.get())
        assertTrue(baby.messages.isEmpty())
        assertTrue(parent.messages.isEmpty())
        assertFalse(parent.conn.authenticated)
    }
}
