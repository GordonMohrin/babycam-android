package de.mohrin.babyphone.signaling

import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Plain TCP accept loop for the baby unit. Runs on its own thread; retries binding every 2 s
 * if the port is busy. Accepted sockets are handed to [onAccepted] (on the accept thread,
 * which must not block).
 */
class SignalingServer(
    private val port: Int,
    private val onListening: (Int) -> Unit,
    private val onAccepted: (Socket) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var serverSocket: ServerSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "sig-server").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        thread?.interrupt()
    }

    private fun loop() {
        while (running) {
            val ss = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            } catch (e: IOException) {
                Log.w(TAG, "bind to port $port failed (${e.message}), retrying in 2 s")
                if (!sleepQuietly(2_000)) return
                continue
            }
            serverSocket = ss
            if (!running) {
                ss.close()
                return
            }
            Log.i(TAG, "listening on port $port")
            onListening(port)
            try {
                while (running) {
                    val s = ss.accept()
                    Log.i(TAG, "accepted ${s.inetAddress?.hostAddress}")
                    onAccepted(s)
                }
            } catch (e: IOException) {
                if (running) Log.w(TAG, "accept failed: ${e.message}")
            } finally {
                try {
                    ss.close()
                } catch (_: IOException) {
                }
            }
            if (running && !sleepQuietly(1_000)) return
        }
    }

    private fun sleepQuietly(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (_: InterruptedException) {
        false
    }

    companion object {
        private const val TAG = "SignalingServer"
    }
}
