package de.mohrin.babyphone.pairing

import de.mohrin.babyphone.protocol.Base64Codec

/**
 * Integrity of every line after the authentication (protocol version 2). The sender takes the
 * JSON object exactly as it would send it (`{...}`, no `mac` field), computes
 * `HMAC-SHA256(lineKey, seq || utf8(json))` with `seq` = number of authenticated lines it sent
 * before in this direction (0, 1, 2, ...; 8 bytes big-endian) and appends the MAC as the LAST
 * field: the closing `}` is replaced by `,"mac":"<44 base64 characters>"}`.
 *
 * The receiver checks the fixed-length suffix, removes it (restoring the `}`), verifies the MAC
 * over those exact bytes with its own counter and only then parses the JSON. No canonical JSON
 * is needed, and a dropped, reordered, replayed or modified line fails.
 *
 * One instance per direction and connection; not thread-safe (the writer thread signs, the
 * reader thread verifies).
 */
class LineMac(private val key: ByteArray) {
    private var seq = 0L

    /** Lines signed / verified so far in this direction. */
    val count: Long get() = seq

    fun sign(json: String): String {
        require(json.length >= 2 && json.first() == '{' && json.last() == '}') { "not a JSON object" }
        val mac = PairingCrypto.hmac(key, seqBytes(seq++), json.toByteArray(Charsets.UTF_8))
        return json.substring(0, json.length - 1) + PREFIX + Base64Codec.encode(mac) + SUFFIX
    }

    /** The JSON without the MAC, or null if the line carries no valid MAC for the next counter. */
    fun open(line: String): String? {
        if (line.length <= TAIL_CHARS + 2) return null
        val start = line.length - TAIL_CHARS
        if (!line.startsWith(PREFIX, start) || !line.endsWith(SUFFIX)) return null
        val macB64 = line.substring(start + PREFIX.length, line.length - SUFFIX.length)
        val mac = Base64Codec.decode(macB64) ?: return null
        if (mac.size != 32) return null
        val json = line.substring(0, start) + "}"
        val expected = PairingCrypto.hmac(key, seqBytes(seq), json.toByteArray(Charsets.UTF_8))
        if (!PairingCrypto.equal(mac, expected)) return null
        seq++
        return json
    }

    companion object {
        const val PREFIX = ",\"mac\":\""
        const val SUFFIX = "\"}"
        /** `,"mac":"` + 44 base64 characters + `"}`. */
        const val TAIL_CHARS = 8 + 44 + 2

        fun seqBytes(seq: Long): ByteArray = ByteArray(8) { i -> (seq ushr (56 - 8 * i)).toByte() }
    }
}
