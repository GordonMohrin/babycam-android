package de.mohrin.babyphone.signaling

import android.os.SystemClock
import android.util.Log
import de.mohrin.babyphone.pairing.Handshake
import de.mohrin.babyphone.pairing.HandshakeLink
import de.mohrin.babyphone.pairing.LineMac
import de.mohrin.babyphone.protocol.LineReader
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.ProtocolException
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One signaling connection (either side). Owns the socket, a reader thread and a writer thread.
 *
 * - Pings are sent every [Protocol.PING_INTERVAL_MS]; pings from the peer are answered here.
 * - The socket read timeout ([Protocol.READ_TIMEOUT_MS]) detects a dead peer.
 * - [Listener.onClosed] is called exactly once, from whatever thread detected the end.
 *   Listeners must not block (post to their own executor).
 */
class SignalingConnection(
    private val socket: Socket,
    val label: String,
    private val listener: Listener,
    /**
     * Version-2 handshake (pairing / authentication). Until it is done, every message except
     * ping/pong/bye goes to it instead of [listener]; the listener first sees the peer's hello
     * once the peer is authenticated. Null: no handshake (only for connections that are rejected
     * right away).
     */
    private val handshake: Handshake? = null,
) {
    interface Listener {
        /** Called on the reader thread for every message except ping/pong/bye. */
        fun onMessage(connection: SignalingConnection, message: Message)
        fun onClosed(connection: SignalingConnection, reason: String)
    }

    private val closed = AtomicBoolean(false)
    private val writer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "sig-w-$label").apply { isDaemon = true }
    }
    private val out = BufferedOutputStream(socket.getOutputStream())
    private val pingSeq = AtomicLong(0)
    @Volatile private var readerThread: Thread? = null
    /** Writer thread only: signs every outgoing line once the handshake armed it. */
    private var signer: LineMac? = null
    /** Reader thread only: every incoming line must carry a valid MAC once armed. */
    private var verifier: LineMac? = null

    /** The handshake finished: the peer is authenticated and every line carries a MAC. */
    val authenticated: Boolean get() = handshake?.done == true

    private val link = object : HandshakeLink {
        override fun send(message: Message) = enqueue(message)
        override fun sendThenSign(message: Message, lineKey: ByteArray) {
            if (closed.get()) return
            try {
                writer.execute {
                    if (!closed.get()) writeNow(message)
                    signer = LineMac(lineKey)
                }
            } catch (_: RejectedExecutionException) {
            }
        }
        override fun verifyIncoming(lineKey: ByteArray) {
            verifier = LineMac(lineKey)
        }
        override fun deliver(hello: Message.Hello) = listener.onMessage(this@SignalingConnection, hello)
        override fun fail(reason: String) = close(reason, sendBye = true)
    }

    /** Monotonic time (elapsedRealtime) of the last byte line received from the peer. */
    @Volatile var lastReceivedAt: Long = SystemClock.elapsedRealtime()
        private set
    /** elapsedRealtime of the last pong received, 0 if none yet. */
    @Volatile var lastPongAt: Long = 0L
        private set
    @Volatile var rttMs: Long = -1L
        private set
    @Volatile var closeReason: String? = null
        private set
    /**
     * The `bye` the peer sent, if a correctly decoded one ended this connection (set before
     * [Listener.onClosed] is called); null for every other end (EOF, reset, timeout, our close).
     */
    @Volatile var peerBye: Message.Bye? = null
        private set
    @Volatile private var startedAt: Long = 0L

    val isClosed: Boolean get() = closed.get()
    val remoteAddress: String get() = socket.inetAddress?.hostAddress ?: "?"

    /**
     * Starts reading and pinging. Never throws: the connection may already have been closed by
     * another thread (e.g. the user switched units right after the TCP connect); then this is
     * a no-op, or the failure closes it (onClosed is still called exactly once).
     */
    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        if (closed.get()) return
        try {
            socket.soTimeout = Protocol.READ_TIMEOUT_MS
            socket.tcpNoDelay = true
            socket.keepAlive = true
            writer.scheduleWithFixedDelay(
                { send(Message.Ping(pingSeq.incrementAndGet(), SystemClock.elapsedRealtime())) },
                Protocol.PING_INTERVAL_MS, Protocol.PING_INTERVAL_MS, TimeUnit.MILLISECONDS,
            )
            handshake?.let { h ->
                h.onStart(link)
                writer.schedule({
                    if (!h.done) close(Protocol.BYE_HANDSHAKE_TIMEOUT, sendBye = true)
                }, HANDSHAKE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            readerThread = Thread({ readLoop() }, "sig-r-$label").apply {
                isDaemon = true
                start()
            }
        } catch (e: IOException) {
            close("start failed: ${e.message}")
        } catch (e: RejectedExecutionException) {
            close("start failed: closed")
        }
    }

    /**
     * Non-blocking: queues the message on the writer thread. Ignored after close, and - with a
     * handshake - until the peer is authenticated (nothing but the handshake may go out before).
     */
    fun send(message: Message) {
        if (handshake != null && !handshake.done && message !is Message.Ping && message !is Message.Pong) {
            Log.w(TAG, "[$label] not authenticated yet, dropping ${message.type}")
            return
        }
        enqueue(message)
    }

    private fun enqueue(message: Message) {
        if (closed.get()) return
        try {
            writer.execute { if (!closed.get()) writeNow(message) }
        } catch (_: RejectedExecutionException) {
            // closing
        }
    }

    private val pendingDroppable = java.util.concurrent.atomic.AtomicInteger(0)
    /** Messages dropped by [sendDroppable] because the peer did not keep up. */
    val droppedCount = AtomicLong(0)

    /**
     * Like [send], for messages that may be lost (emergency audio): if [maxPending] such messages
     * are still queued (the TCP send buffer is full, the peer is slow or gone), the message is
     * dropped instead of growing the queue without bound. Returns false if dropped.
     */
    fun sendDroppable(message: Message, maxPending: Int): Boolean {
        if (closed.get()) return false
        if (handshake != null && !handshake.done) return false
        if (pendingDroppable.get() >= maxPending) {
            droppedCount.incrementAndGet()
            return false
        }
        pendingDroppable.incrementAndGet()
        return try {
            writer.execute {
                try {
                    if (!closed.get()) writeNow(message)
                } finally {
                    pendingDroppable.decrementAndGet()
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            pendingDroppable.decrementAndGet()
            false
        }
    }

    /**
     * Heartbeat age: ms since the last pong (or since [start] while no pong has arrived yet),
     * -1 before [start].
     */
    fun pingAgeMs(): Long {
        val t = if (lastPongAt != 0L) lastPongAt else startedAt
        return if (t == 0L) -1L else SystemClock.elapsedRealtime() - t
    }

    /**
     * Closes the connection. With [sendBye] a bye message is queued first (best effort, the
     * socket is force-closed after at most 1 s by a separate watchdog thread). Idempotent.
     */
    fun close(reason: String, sendBye: Boolean = false) {
        if (!closed.compareAndSet(false, true)) return
        closeReason = reason
        Log.i(TAG, "[$label] closing: $reason")
        if (sendBye) {
            try {
                writer.execute {
                    try {
                        // The bye is flushed and then our side half-closed (FIN after the data),
                        // so the peer reads the bye before the end of the stream (a plain close
                        // with unread incoming data would send a reset instead). The reader keeps
                        // draining until the peer's EOF closes the socket; the watchdog below
                        // closes it after BYE_GRACE_MS at the latest.
                        rawWrite(Message.Bye(reason))
                        socket.shutdownOutput()
                    } catch (_: IOException) {
                        closeSocketQuietly()
                    } catch (_: UnsupportedOperationException) {
                        closeSocketQuietly()
                    }
                    if (readerThread == null) closeSocketQuietly() // nobody drains (never started)
                }
            } catch (_: RejectedExecutionException) {
                closeSocketQuietly()
            }
            // Watchdog on a SEPARATE thread: the writer itself may be blocked in write()/flush()
            // to a half-open peer with a full send buffer. Closing the socket unblocks it; the
            // shutdown then cancels the periodic pings and ends the writer thread.
            try {
                watchdog.schedule({
                    closeSocketQuietly()
                    writer.shutdown()
                }, BYE_GRACE_MS, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
                closeSocketQuietly()
                writer.shutdown()
            }
        } else {
            closeSocketQuietly()
            writer.shutdownNow()
        }
        listener.onClosed(this, reason)
    }

    private fun writeNow(message: Message) {
        try {
            rawWrite(message)
        } catch (e: IOException) {
            close("write failed: ${e.message}")
        }
    }

    private fun rawWrite(message: Message) {
        val json = Protocol.encode(message)
        val line = signer?.sign(json) ?: json
        out.write((line + "\n").toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun readLoop() {
        try {
            val reader = LineReader(socket.getInputStream())
            while (true) {
                val line = reader.readLine()
                if (line == null) {
                    // After our own bye (output already shut down) the peer's EOF ends it at once.
                    if (closed.get()) closeSocketQuietly() else close("connection closed by peer")
                    return
                }
                lastReceivedAt = SystemClock.elapsedRealtime()
                // Closing (our bye is being sent): keep draining what the peer still sends, so
                // the socket is not closed with unread data (which resets the connection and
                // can drop the bye); messages are no longer processed.
                if (closed.get()) continue
                if (line.isBlank()) continue
                val v = verifier
                val json = if (v == null) line else v.open(line)
                    ?: throw ProtocolException("line without a valid MAC")
                when (val msg = Protocol.decode(json)) {
                    is Message.Ping -> send(Message.Pong(msg.seq, msg.ts))
                    is Message.Pong -> {
                        val now = SystemClock.elapsedRealtime()
                        lastPongAt = now
                        rttMs = now - msg.ts
                    }
                    is Message.Bye -> {
                        // Only the bye that really ends the connection counts (not one read
                        // while we are already closing).
                        if (!closed.get()) peerBye = msg
                        close("peer said bye: ${msg.reason}")
                        return
                    }
                    is Message.Unknown -> Log.w(TAG, "[$label] ignoring unknown message type ${msg.unknownType}")
                    else -> {
                        val h = handshake
                        if (h != null && !h.done) h.onMessage(link, msg) else listener.onMessage(this, msg)
                    }
                }
            }
        } catch (_: SocketTimeoutException) {
            close("timeout: no data from peer for ${Protocol.READ_TIMEOUT_MS / 1000} s")
        } catch (e: ProtocolException) {
            close("protocol error: ${e.message}")
        } catch (e: IOException) {
            close("read failed: ${e.message}")
        } catch (e: RuntimeException) {
            Log.e(TAG, "[$label] unexpected error in reader", e)
            close("internal error: ${e.message}")
        } finally {
            // Whatever ended the reader, the socket must not outlive it. If a bye is still being
            // written, give it the same grace period as close() does.
            try {
                watchdog.schedule({ closeSocketQuietly() }, BYE_GRACE_MS, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
                closeSocketQuietly()
            }
        }
    }

    private fun closeSocketQuietly() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val TAG = "Signaling"
        private const val BYE_GRACE_MS = 1_000L
        /** Hello + auth (or pair) must be done by then; they take milliseconds on a LAN. */
        const val HANDSHAKE_TIMEOUT_MS = 10_000L

        /** Process-wide timer for socket force-close; never blocks on socket I/O itself. */
        private val watchdog: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "sig-watchdog").apply { isDaemon = true }
        }
    }
}
