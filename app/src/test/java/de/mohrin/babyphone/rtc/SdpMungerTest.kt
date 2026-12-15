package de.mohrin.babyphone.rtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SdpMungerTest {

    private val sdp = listOf(
        "v=0",
        "m=audio 9 UDP/TLS/RTP/SAVPF 111 63 9",
        "a=rtpmap:111 opus/48000/2",
        "a=rtcp-fb:111 transport-cc",
        "a=fmtp:111 minptime=10;useinbandfec=0;usedtx=1",
        "a=rtpmap:63 red/48000/2",
        "a=fmtp:63 111/111",
        "a=rtpmap:9 G722/8000",
        "m=video 9 UDP/TLS/RTP/SAVPF 96",
        "a=rtpmap:96 VP8/90000",
        "",
    ).joinToString("\r\n")

    @Test
    fun forcesMonoFecNoDtx() {
        val out = SdpMunger.mungeOpus(sdp)
        assertTrue(out.contains("a=fmtp:111 minptime=10;useinbandfec=1;usedtx=0;stereo=0;sprop-stereo=0\r\n"))
        // Other payloads untouched.
        assertTrue(out.contains("a=fmtp:63 111/111\r\n"))
        assertTrue(out.contains("a=rtpmap:96 VP8/90000\r\n"))
        assertTrue(out.endsWith("\r\n"))
        assertEquals(sdp.lines().size, out.lines().size)
    }

    @Test
    fun insertsFmtpIfMissing() {
        val noFmtp = "v=0\nm=audio 9 RTP/SAVPF 109\na=rtpmap:109 opus/48000/2\na=sendonly\n"
        val out = SdpMunger.mungeOpus(noFmtp)
        assertEquals(
            "v=0\nm=audio 9 RTP/SAVPF 109\na=rtpmap:109 opus/48000/2\n" +
                "a=fmtp:109 stereo=0;sprop-stereo=0;useinbandfec=1;usedtx=0\na=sendonly\n",
            out,
        )
    }

    @Test
    fun isIdempotent() {
        val once = SdpMunger.mungeOpus(sdp)
        assertEquals(once, SdpMunger.mungeOpus(once))
    }

    @Test
    fun withoutOpusNothingChanges() {
        val noOpus = "v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\na=rtpmap:96 VP8/90000\r\n"
        assertEquals(noOpus, SdpMunger.mungeOpus(noOpus))
    }

    @Test
    fun mergeKeepsUnknownParams() {
        assertEquals("a=1;flag;usedtx=0", SdpMunger.mergeParams("a=1; flag ;usedtx=1", mapOf("usedtx" to "0")))
    }
}
