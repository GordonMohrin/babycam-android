package de.mohrin.babyphone.net

import de.mohrin.babyphone.protocol.Protocol

/** Concrete reasons why the parent cannot reach / talk to the baby unit (shown as text). */
enum class ConnectError {
    /** TCP port refused: the IP answers, but no baby unit is running there (or wrong port). */
    REFUSED,
    /** No answer at all within the connect timeout: wrong IP, device off, or Wi-Fi isolation. */
    TIMEOUT,
    /** The IP is not in any network of this phone: most likely a different Wi-Fi. */
    OTHER_NETWORK,
    /** "No route to host": the address is in this network but nobody has it. */
    HOST_UNREACHABLE,
    /** This phone has no usable network. */
    NO_NETWORK,
    /** Not a valid address. */
    INVALID_ADDRESS,
    /** The two apps speak different protocol versions. */
    PROTOCOL_MISMATCH,
    /** The baby unit already serves the maximum number of parent units. */
    TOO_MANY_PARENTS,
    /** The baby unit is starting or rebuilding its camera/microphone. */
    BABY_NOT_READY,
    /** The baby unit was stopped. */
    BABY_STOPPED,
    /** An established connection broke (timeout, reset). */
    CONNECTION_LOST,
    OTHER,
}

/** A local IPv4 address with its network prefix length (e.g. 192.168.1.20/24). */
data class LocalAddress(val address: String, val prefixLength: Int)

/** Pure classification of connect failures and bye reasons; unit-tested. */
object ConnectErrors {
    /**
     * @param exceptionName simple class name of the IOException (ConnectException, ...)
     * @param message its message (contains ECONNREFUSED, EHOSTUNREACH, ... on Android)
     * @param host the target the parent tried
     * @param local this phone's IPv4 addresses (empty = no network)
     */
    fun classifyConnect(exceptionName: String, message: String?, host: String, local: List<LocalAddress>): ConnectError {
        val msg = message.orEmpty()
        if (exceptionName == "UnknownHostException" || exceptionName == "IllegalArgumentException") return ConnectError.INVALID_ADDRESS
        if (local.isEmpty() || msg.contains("ENETUNREACH")) return ConnectError.NO_NETWORK
        if (msg.contains("ECONNREFUSED") || msg.contains("refused", ignoreCase = true)) return ConnectError.REFUSED
        val outside = isIpv4(host) && local.none { sameSubnet(host, it) }
        val timeout = exceptionName == "SocketTimeoutException" || msg.contains("ETIMEDOUT") || msg.contains("timed out", true)
        val unreachable = msg.contains("EHOSTUNREACH") || exceptionName == "NoRouteToHostException"
        if ((timeout || unreachable) && outside) return ConnectError.OTHER_NETWORK
        if (timeout) return ConnectError.TIMEOUT
        if (unreachable) return ConnectError.HOST_UNREACHABLE
        return ConnectError.OTHER
    }

    /** Reason of a closed connection (our own close reason string or "peer said bye: X"). */
    fun classifyClose(reason: String): ConnectError? {
        // Bye reasons describe the BABY's state only when the baby sent them; the same strings
        // are also used for our own closes (e.g. our WebRTC is not ready -> "not_ready").
        val fromPeer = reason.startsWith(PEER_BYE)
        val bye = reason.removePrefix(PEER_BYE)
        return when {
            // A mismatch is a mismatch, whichever side noticed it.
            bye == Protocol.BYE_UNSUPPORTED_PROTOCOL -> ConnectError.PROTOCOL_MISMATCH
            fromPeer && bye == Protocol.BYE_TOO_MANY_PARENTS -> ConnectError.TOO_MANY_PARENTS
            fromPeer && bye == Protocol.BYE_NOT_READY -> ConnectError.BABY_NOT_READY
            fromPeer && (bye == Protocol.BYE_STOPPED || bye == Protocol.BYE_STOPPED_BY_USER) -> ConnectError.BABY_STOPPED
            reason.startsWith("timeout") || reason.startsWith("read failed") ||
                reason.startsWith("write failed") || reason == "connection closed by peer" -> ConnectError.CONNECTION_LOST
            else -> null
        }
    }

    private const val PEER_BYE = "peer said bye: "

    fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && p.toInt() <= 255 }
    }

    fun sameSubnet(host: String, local: LocalAddress): Boolean {
        if (!isIpv4(host) || !isIpv4(local.address)) return false
        val prefix = local.prefixLength.coerceIn(0, 32)
        if (prefix == 0) return true
        val mask = if (prefix == 32) -1 else ((-1L shl (32 - prefix)).toInt())
        return (toInt(host) and mask) == (toInt(local.address) and mask)
    }

    private fun toInt(ip: String): Int = ip.split('.').fold(0) { acc, p -> (acc shl 8) or p.toInt() }
}
