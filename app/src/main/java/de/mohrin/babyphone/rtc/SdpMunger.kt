package de.mohrin.babyphone.rtc

/**
 * Small SDP rewriting helpers. Pure string functions (unit-tested).
 */
object SdpMunger {

    /** Opus fmtp parameters we force: mono, in-band FEC on, DTX off. */
    val OPUS_PARAMS: Map<String, String> = linkedMapOf(
        "stereo" to "0",
        "sprop-stereo" to "0",
        "useinbandfec" to "1",
        "usedtx" to "0",
    )

    /**
     * Rewrites the `a=fmtp` line of every Opus payload type so that [OPUS_PARAMS] are set
     * (existing values are overwritten, other parameters are kept in order). If an Opus
     * payload has no fmtp line, one is inserted directly after its `a=rtpmap` line.
     * Line endings of the input (CRLF or LF) are preserved.
     */
    fun mungeOpus(sdp: String, params: Map<String, String> = OPUS_PARAMS): String {
        val eol = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val endsWithEol = sdp.endsWith(eol)
        val lines = sdp.split(eol).let { if (endsWithEol) it.dropLast(1) else it }

        val opusPts = lines.mapNotNull { line ->
            OPUS_RTPMAP.matchEntire(line)?.groupValues?.get(1)
        }.toSet()
        if (opusPts.isEmpty()) return sdp

        val hasFmtp = opusPts.associateWith { pt -> lines.any { it.startsWith("a=fmtp:$pt ") } }
        val out = ArrayList<String>(lines.size + 2)
        for (line in lines) {
            val fmtpPt = FMTP.matchEntire(line)?.groupValues?.get(1)
            if (fmtpPt != null && fmtpPt in opusPts) {
                out += "a=fmtp:$fmtpPt " + mergeParams(line.substringAfter(' '), params)
                continue
            }
            out += line
            val rtpmapPt = OPUS_RTPMAP.matchEntire(line)?.groupValues?.get(1)
            if (rtpmapPt != null && hasFmtp[rtpmapPt] == false) {
                out += "a=fmtp:$rtpmapPt " + mergeParams("", params)
            }
        }
        return out.joinToString(eol) + if (endsWithEol) eol else ""
    }

    internal fun mergeParams(existing: String, params: Map<String, String>): String {
        val map = LinkedHashMap<String, String>()
        existing.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { kv ->
            val i = kv.indexOf('=')
            if (i > 0) map[kv.substring(0, i).trim()] = kv.substring(i + 1).trim()
            else map[kv] = ""
        }
        map.putAll(params)
        return map.entries.joinToString(";") { (k, v) -> if (v.isEmpty()) k else "$k=$v" }
    }

    private val OPUS_RTPMAP = Regex("""a=rtpmap:(\d+) opus/48000(/\d+)?""", RegexOption.IGNORE_CASE)
    private val FMTP = Regex("""a=fmtp:(\d+) .*""")
}
