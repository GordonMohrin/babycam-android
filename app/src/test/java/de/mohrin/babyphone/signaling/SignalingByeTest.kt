package de.mohrin.babyphone.signaling

import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Loopback test of the real SignalingConnection: the bye must arrive, and be recognisable. */
class SignalingByeTest {
    private class Pair(val baby: SignalingConnection, val parent: SignalingConnection, val parentClosed: CountDownLatch, val parentReason: AtomicReference<String>)

    private fun connect(): Pair {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
        val accepted = server.accept()
        server.close()
        val parentClosed = CountDownLatch(1)
        val reason = AtomicReference<String>()
        val noop = object : SignalingConnection.Listener {
            override fun onMessage(connection: SignalingConnection, message: Message) {}
            override fun onClosed(connection: SignalingConnection, reason: String) {}
        }
        val baby = SignalingConnection(accepted, "baby", noop)
        val parent = SignalingConnection(client, "parent", object : SignalingConnection.Listener {
            override fun onMessage(connection: SignalingConnection, message: Message) {}
            override fun onClosed(connection: SignalingConnection, why: String) {
                // peerBye must already be set when onClosed runs (the parent decides here).
                lastPeerBye.set(connection.peerBye)
                reason.set(why)
                parentClosed.countDown()
            }
        })
        baby.start()
        parent.start()
        return Pair(baby, parent, parentClosed, reason)
    }

    private val lastPeerBye = AtomicReference<Message.Bye?>()

    @Test
    fun byeStoppedByUserArrivesEvenWhileThePeerKeepsSending() {
        val p = connect()
        // The parent keeps talking (unread data on the baby's side when it closes).
        repeat(200) { p.parent.send(Message.Status(de.mohrin.babyphone.protocol.BabyStatus())) }
        Thread.sleep(300)
        p.baby.close(Protocol.BYE_STOPPED_BY_USER, sendBye = true)
        assertTrue("parent noticed the close", p.parentClosed.await(5, TimeUnit.SECONDS))
        assertEquals("peer said bye: stopped_by_user", p.parentReason.get())
        assertEquals(Protocol.BYE_STOPPED_BY_USER, lastPeerBye.get()?.rawReason)
    }

    @Test
    fun aPlainCloseHasNoBye() {
        val p = connect()
        Thread.sleep(100)
        p.baby.close("gone", sendBye = false)
        assertTrue(p.parentClosed.await(5, TimeUnit.SECONDS))
        assertNull(lastPeerBye.get())
        assertTrue(p.parentReason.get(), !p.parentReason.get().startsWith("peer said bye"))
    }
}
