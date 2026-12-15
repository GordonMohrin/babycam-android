package de.mohrin.babyphone.rtc

import org.webrtc.RTCStatsReport

/** The few getStats() values we log and show. Missing values are -1. */
data class StatsSummary(
    val timestampUs: Double = 0.0,
    // Receiver side (parent)
    val audioPacketsReceived: Long = -1,
    val audioLevelIn: Double = -1.0,
    val framesDecoded: Long = -1,
    val framesReceived: Long = -1,
    val bytesReceived: Long = -1,
    // Sender side (baby)
    val audioPacketsSent: Long = -1,
    val framesSent: Long = -1,
    val framesEncoded: Long = -1,
    val bytesSent: Long = -1,
    val audioLevelOut: Double = -1.0,
    /** Size of the last encoded video frame (outbound-rtp frameWidth/frameHeight), -1 unknown. */
    val encodedWidth: Long = -1,
    val encodedHeight: Long = -1,
    // Both
    val videoCodec: String = "-",
    val audioCodec: String = "-",
    val rttMs: Long = -1,
    val candidateType: String = "-",
    /**
     * Media bitrate (kbit/s) since the previous snapshot of the SAME PeerConnection, computed
     * from the report timestamps by [withBitrate]; -1 if unknown.
     */
    val bitrateKbps: Long = -1,
) {
    /**
     * Returns a copy with [bitrateKbps] computed against [previous] (the last snapshot of the
     * same PeerConnection, or null) using the byte counter selected by [bytes].
     */
    fun withBitrate(previous: StatsSummary?, bytes: (StatsSummary) -> Long): StatsSummary =
        copy(bitrateKbps = bitrateKbps(previous, this, bytes))

    companion object {
        fun from(report: RTCStatsReport): StatsSummary {
            val stats = report.statsMap
            var s = StatsSummary(timestampUs = report.timestampUs)
            var videoCodecId: String? = null
            var audioCodecId: String? = null
            var bytesIn = 0L
            var bytesOut = 0L
            var anyIn = false
            var anyOut = false
            var localCandidateId: String? = null
            for (st in stats.values) {
                val m = st.members
                when (st.type) {
                    "inbound-rtp" -> {
                        anyIn = true
                        bytesIn += m.long("bytesReceived").coerceAtLeast(0)
                        when (m["kind"]) {
                            "audio" -> {
                                s = s.copy(
                                    audioPacketsReceived = m.long("packetsReceived"),
                                    audioLevelIn = m.double("audioLevel"),
                                )
                                audioCodecId = m["codecId"] as? String ?: audioCodecId
                            }
                            "video" -> {
                                s = s.copy(framesDecoded = m.long("framesDecoded"), framesReceived = m.long("framesReceived"))
                                videoCodecId = m["codecId"] as? String ?: videoCodecId
                            }
                        }
                    }
                    "outbound-rtp" -> {
                        anyOut = true
                        bytesOut += m.long("bytesSent").coerceAtLeast(0)
                        when (m["kind"]) {
                            "audio" -> {
                                s = s.copy(audioPacketsSent = m.long("packetsSent"))
                                audioCodecId = m["codecId"] as? String ?: audioCodecId
                            }
                            "video" -> {
                                s = s.copy(
                                    framesSent = m.long("framesSent"), framesEncoded = m.long("framesEncoded"),
                                    encodedWidth = m.long("frameWidth"), encodedHeight = m.long("frameHeight"),
                                )
                                videoCodecId = m["codecId"] as? String ?: videoCodecId
                            }
                        }
                    }
                    "media-source" -> if (m["kind"] == "audio") s = s.copy(audioLevelOut = m.double("audioLevel"))
                    "candidate-pair" -> {
                        val nominated = m["nominated"] as? Boolean ?: false
                        if (m["state"] == "succeeded" && nominated) {
                            val rtt = m.double("currentRoundTripTime")
                            if (rtt >= 0) s = s.copy(rttMs = (rtt * 1000).toLong())
                            localCandidateId = m["localCandidateId"] as? String
                        }
                    }
                }
            }
            fun codecName(id: String?): String =
                (id?.let { stats[it]?.members?.get("mimeType") as? String })?.substringAfter('/') ?: "-"
            val candType = localCandidateId?.let { stats[it]?.members?.get("candidateType") as? String } ?: "-"
            return s.copy(
                videoCodec = codecName(videoCodecId),
                audioCodec = codecName(audioCodecId),
                bytesReceived = if (anyIn) bytesIn else -1,
                bytesSent = if (anyOut) bytesOut else -1,
                candidateType = candType,
            )
        }

        private fun Map<String, Any?>.long(key: String): Long = (this[key] as? Number)?.toLong() ?: -1L
        private fun Map<String, Any?>.double(key: String): Double = (this[key] as? Number)?.toDouble() ?: -1.0
    }
}

/** Formats a double for the stats line (2 decimals, -1 stays -1). */
fun fmt2(v: Double): String = if (v < 0) "-1" else String.format(java.util.Locale.ROOT, "%.2f", v)

/**
 * kbit/s between two snapshots, using the snapshots' own timestamps (not the time at which
 * they were read), so a late getStats() callback does not distort the rate. -1 if unknown.
 */
fun bitrateKbps(previous: StatsSummary?, current: StatsSummary, bytes: (StatsSummary) -> Long): Long {
    if (previous == null) return -1
    val before = bytes(previous)
    val now = bytes(current)
    val elapsedMs = (current.timestampUs - previous.timestampUs) / 1_000.0
    if (before < 0 || now < before || elapsedMs <= 0.0) return -1
    return ((now - before) * 8 / elapsedMs).toLong()
}

/** Formats a double for the stats line (1 decimal, negative = unknown -> -1). */
fun fmt1(v: Double): String = if (v < 0) "-1" else String.format(java.util.Locale.ROOT, "%.1f", v)
