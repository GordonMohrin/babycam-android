package de.mohrin.babyphone.baby

import android.util.Log
import de.mohrin.babyphone.diag.DiagLog
import de.mohrin.babyphone.protocol.BabyStatus
import de.mohrin.babyphone.protocol.Message
import de.mohrin.babyphone.protocol.Protocol
import de.mohrin.babyphone.protocol.Role
import de.mohrin.babyphone.rtc.CreateSdpObserver
import de.mohrin.babyphone.rtc.PcObserver
import de.mohrin.babyphone.rtc.RtcCommon
import de.mohrin.babyphone.rtc.RtcExecutor
import de.mohrin.babyphone.rtc.SdpMunger
import de.mohrin.babyphone.rtc.SetSdpObserver
import de.mohrin.babyphone.rtc.StatsSummary
import de.mohrin.babyphone.signaling.SignalingConnection
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.Priority
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import java.util.concurrent.ScheduledFuture

/**
 * One connected parent unit on the baby side: its signaling connection and its PeerConnection
 * (sendonly audio + video). All methods run on [rtc].
 *
 * Phase 2:
 * - The PeerConnection can be replaced on the same TCP connection ([restartPeerConnection]):
 *   on the parent's `restart` request, and after the baby rebuilt its media stack (microphone
 *   back). A fresh offer is sent; the parent replaces its PeerConnection.
 * - `video` messages switch video for this parent off/on (audio-only mode) without
 *   renegotiation (sender encoding `active`).
 * - `fallback` messages subscribe this connection to the emergency audio ([FallbackAudioTap]).
 *   While the emergency channel is in use, a failing media path (ICE failed, no media within
 *   20 s) only drops the PeerConnection, not the TCP connection that carries the sound.
 */
class ParentSession(
    val id: Int,
    private val rtc: RtcExecutor,
    media: BabyMedia,
    private val babyName: String,
    val connection: SignalingConnection,
    private val tap: FallbackAudioTap,
    private val listener: Listener,
    /** Monitoring (sound + picture) or standby (no PeerConnection) when the session starts. */
    monitoring: Boolean = true,
) {
    /**
     * False = standby: no PeerConnection, so neither microphone nor camera works for this
     * parent; the TCP connection (heartbeat, status) stays. Set for all sessions by the service.
     */
    var monitoring: Boolean = monitoring
        private set
    interface Listener {
        fun onEnded(session: ParentSession)
        /** Hello done, or the video wish / emergency-audio state changed. */
        fun onSessionChanged(session: ParentSession)
        /** The parent asked for camera brightness level [level] (shared by all parents). */
        fun onCameraRequest(session: ParentSession, level: Int)
        /** The parent asked to film with camera [id] (shared by all parents, last change wins). */
        fun onCameraSelect(session: ParentSession, id: String)
        /** The parent asked for monitoring ([on]) or standby (shared by all parents, last change wins). */
        fun onMonitorRequest(session: ParentSession, on: Boolean)
    }

    private var media: BabyMedia = media
    /** True between [suspendMedia] and [replaceMedia]: [media] is released, do not touch it. */
    private var mediaSuspended = false
    var parentName: String = "?"
        private set
    var helloReceived = false
        private set
    /** Features the parent announced in its hello. */
    var parentCaps: Set<String> = emptySet()
        private set
    /** The parent wants video (false = audio-only mode). */
    var videoWanted = true
        private set
    var fallbackRequested = false
        private set
    var iceState: PeerConnection.IceConnectionState = PeerConnection.IceConnectionState.NEW
        private set
    @Volatile var lastStats: StatsSummary? = null
        private set
    /** Last status sent to this parent and when (elapsedRealtime), for [StatusSendPolicy]. */
    var lastStatusSent: BabyStatus? = null
    var lastStatusSentAt = 0L
    var pcRestarts = 0
        private set

    private var pc: PeerConnection? = null
    private var videoTransceiver: RtpTransceiver? = null
    private val pendingCandidates = ArrayList<IceCandidate>()
    /** Our own candidates gathered before the offer went out; sent right after it. */
    private val localCandidatesBeforeOffer = ArrayList<Message.Ice>()
    private var remoteDescriptionSet = false
    /** Set (rtc thread) once the local offer is applied and sent. */
    private var offerSent = false
    /** Set synchronously when the first answer is accepted; later answers are ignored. */
    private var answerReceived = false
    @Volatile private var ended = false
    private var helloTimeout: ScheduledFuture<*>? = null
    private var mediaTimeout: ScheduledFuture<*>? = null
    private var iceDisconnectedTimeout: ScheduledFuture<*>? = null
    private var selfRestart: ScheduledFuture<*>? = null
    /** Incremented per PeerConnection; callbacks of older ones are ignored. */
    private var pcGeneration = 0

    val isMediaConnected: Boolean
        get() = iceState == PeerConnection.IceConnectionState.CONNECTED ||
            iceState == PeerConnection.IceConnectionState.COMPLETED

    /** The parent can keep a TCP connection without media (it understands restart/fallback). */
    private val keepTcpWithoutMedia: Boolean
        get() = fallbackRequested && Protocol.CAP_RESTART in parentCaps

    fun start() {
        helloTimeout = rtc.schedule(HELLO_TIMEOUT_MS) {
            if (!helloReceived) end("no hello within ${HELLO_TIMEOUT_MS / 1000} s", sendBye = true)
        }
    }

    fun onMessage(msg: Message) {
        if (ended) return
        when (msg) {
            is Message.Hello -> onHello(msg)
            is Message.Answer -> onAnswer(msg)
            is Message.Ice -> onRemoteIce(msg)
            is Message.Offer -> Log.w(TAG, "[$id] unexpected offer from parent, ignored")
            is Message.Video -> setVideoWanted(msg.enabled)
            is Message.Fallback -> setFallback(msg.enabled)
            is Message.Restart -> if (helloReceived) restartPeerConnection("parent asked: ${msg.reason}")
            is Message.CameraControl -> if (helloReceived) listener.onCameraRequest(this, msg.brightness)
            is Message.CameraSelect -> if (helloReceived) listener.onCameraSelect(this, msg.id)
            is Message.Monitor -> if (helloReceived) listener.onMonitorRequest(this, msg.on)
            else -> Unit
        }
    }

    /**
     * The parent's hello, delivered by the connection only after the handshake authenticated the
     * parent (which also checked version and role, and already sent our own hello).
     */
    private fun onHello(msg: Message.Hello) {
        if (helloReceived) return
        if (msg.proto != Protocol.VERSION || msg.role != Role.PARENT || !connection.authenticated) {
            Log.w(TAG, "[$id] rejecting hello $msg")
            end(Protocol.BYE_UNSUPPORTED_PROTOCOL, sendBye = true)
            return
        }
        helloReceived = true
        helloTimeout?.cancel(false)
        parentName = msg.name.ifBlank { connection.remoteAddress }
        parentCaps = msg.caps
        videoWanted = msg.video
        Log.i(TAG, "[$id] hello from $parentName caps=${msg.caps} video=${msg.video}")
        DiagLog.log(
            "CONN",
            "[p$id] parent \"$parentName\" connected and authenticated from ${connection.remoteAddress}" +
                " (video=${msg.video}, ${if (monitoring) "monitoring" else "standby"})",
        )
        listener.onSessionChanged(this)
        if (!mediaSuspended && monitoring) createPeerConnectionAndOffer()
    }

    /**
     * Monitoring on: a new PeerConnection and offer (the parent answers as on any new offer).
     * Standby: the PeerConnection and the emergency audio stop; WebRTC then records nothing
     * and the camera turns off (the service asks for video only while monitoring).
     */
    fun setMonitoring(on: Boolean) {
        if (monitoring == on) return
        monitoring = on
        if (ended) return
        if (!on) {
            if (fallbackRequested) {
                fallbackRequested = false
                tap.remove(connection)
            }
            pcGeneration++
            disposePeerConnection()
        } else if (helloReceived && !mediaSuspended && pc == null) {
            createPeerConnectionAndOffer()
        }
    }

    private fun setVideoWanted(enabled: Boolean) {
        if (!helloReceived || enabled == videoWanted) return
        videoWanted = enabled
        DiagLog.log("VIDEO", "[p$id] parent switched video ${if (enabled) "on" else "off (audio only)"}")
        applyVideoActive()
        listener.onSessionChanged(this)
    }

    private fun setFallback(enabled: Boolean) {
        if (!helloReceived || enabled == fallbackRequested) return
        if (enabled && !monitoring) return // nothing is recorded on standby
        fallbackRequested = enabled
        if (enabled) tap.add(connection) else tap.remove(connection)
        DiagLog.log("FALLBK", "[p$id] emergency audio ${if (enabled) "requested" else "stopped"} by the parent")
        listener.onSessionChanged(this)
        // The TCP connection now carries the sound: a dead media path must not end the session.
        if (enabled && pc == null) Log.i(TAG, "[$id] emergency audio without PeerConnection")
    }

    /**
     * The media stack is about to be released: drop the PeerConnection (it belongs to the old
     * factory) but keep the TCP connection. [replaceMedia] follows once the new stack exists.
     */
    fun suspendMedia() {
        if (ended) return
        mediaSuspended = true
        pcGeneration++
        disposePeerConnection()
    }

    /** New media stack (microphone recovered): new PeerConnection with the new tracks. */
    fun replaceMedia(newMedia: BabyMedia, reason: String) {
        media = newMedia
        mediaSuspended = false
        if (helloReceived && !ended && monitoring) restartPeerConnection(reason)
    }

    /** Replaces the PeerConnection and sends a new offer on the same TCP connection. */
    fun restartPeerConnection(reason: String) {
        if (ended || !helloReceived || mediaSuspended || !monitoring) return
        pcRestarts++
        Log.i(TAG, "[$id] new PeerConnection: $reason")
        DiagLog.log("RTC", "[p$id] new PeerConnection: $reason")
        disposePeerConnection()
        createPeerConnectionAndOffer()
    }

    private fun disposePeerConnection() {
        selfRestart?.cancel(false)
        selfRestart = null
        mediaTimeout?.cancel(false)
        mediaTimeout = null
        iceDisconnectedTimeout?.cancel(false)
        iceDisconnectedTimeout = null
        pc?.let {
            it.close()
            it.dispose()
        }
        pc = null
        videoTransceiver = null
        pendingCandidates.clear()
        localCandidatesBeforeOffer.clear()
        remoteDescriptionSet = false
        offerSent = false
        answerReceived = false
        iceState = PeerConnection.IceConnectionState.NEW
        lastStats = null
    }

    /**
     * The media path failed. Without the emergency channel the session ends (parent reconnects).
     * With it, the TCP connection stays (the emergency audio then comes from the own recorder of
     * [FallbackAudioTap], since WebRTC stops recording without a sending PeerConnection), and
     * we offer a new PeerConnection ourselves after [SELF_RESTART_MS] instead of waiting for the
     * parent's next restart request, which may be up to 30 s away.
     */
    private fun mediaFailed(reason: String) {
        if (keepTcpWithoutMedia) {
            Log.w(TAG, "[$id] $reason; keeping the connection (emergency audio)")
            DiagLog.log("RTC", "[p$id] $reason; keeping TCP for the emergency audio, new offer in ${SELF_RESTART_MS / 1000} s")
            disposePeerConnection()
            val gen = pcGeneration
            selfRestart?.cancel(false)
            selfRestart = rtc.schedule(SELF_RESTART_MS) {
                // Nothing happened meanwhile (no restart request, no media rebuild): offer again.
                if (!ended && pc == null && gen == pcGeneration) restartPeerConnection("media path failed earlier")
            }
        } else {
            end(reason, sendBye = true)
        }
    }

    private fun createPeerConnectionAndOffer() {
        val gen = ++pcGeneration
        // A parent that says hello but never gets its media path up (no answer, stuck
        // setRemoteDescription, ICE never connecting) must not hold a parent slot forever.
        mediaTimeout?.cancel(false)
        mediaTimeout = rtc.schedule(MEDIA_TIMEOUT_MS) {
            if (gen == pcGeneration && !isMediaConnected) {
                mediaFailed("no media connection within ${MEDIA_TIMEOUT_MS / 1000} s (answer=$answerReceived ice=$iceState)")
            }
        }
        val observer = object : PcObserver() {
            override fun onIceCandidate(candidate: IceCandidate) {
                rtc.post {
                    if (gen != pcGeneration) return@post
                    val m = Message.Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
                    // The offer must reach the parent before any candidate of this PeerConnection.
                    if (offerSent) connection.send(m) else localCandidatesBeforeOffer += m
                }
            }

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                rtc.post { if (gen == pcGeneration) onIceState(state) }
            }
        }
        val p = media.factory.createPeerConnection(RtcCommon.lanRtcConfiguration(), observer)
        if (p == null) {
            end("createPeerConnection failed", sendBye = true)
            return
        }
        pc = p
        val streamIds = listOf("baby")
        val audio = p.addTransceiver(
            media.audioTrack,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streamIds),
        )
        val video = p.addTransceiver(
            media.videoTrack,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streamIds),
        )
        videoTransceiver = video
        val prefs = media.videoCodecPreferences()
        if (prefs.isNotEmpty()) {
            val err = video.setCodecPreferences(prefs)
            val result = if (err.isSuccess) "ok" else "FAILED: ${err.error()?.message}"
            Log.i(TAG, "[$id] video codec preference ${prefs.joinToString { it.name }} -> $result")
        }
        applySenderPriorities(audio, video)

        p.createOffer(CreateSdpObserver(
            onSuccess = { sdp -> rtc.post { if (gen == pcGeneration) onOfferCreated(sdp) } },
            onFailure = { err -> rtc.post { if (gen == pcGeneration) mediaFailed("createOffer failed: $err") } },
        ), RtcCommon.emptyConstraints())
    }

    /**
     * Audio before video: the audio sender gets a high bitrate and network (DSCP) priority, the
     * video sender a low one and a bitrate cap of [VIDEO_MAX_BITRATE_BPS]. Video degradation
     * BALANCED: under pressure WebRTC lowers frame rate AND resolution in steps, so the picture
     * stays usable while the bandwidth estimate drops (audio is never reduced for video).
     */
    private fun applySenderPriorities(audio: RtpTransceiver, video: RtpTransceiver) {
        try {
            val ap = audio.sender.parameters
            ap.encodings.forEach {
                it.bitratePriority = AUDIO_BITRATE_PRIORITY
                it.networkPriority = Priority.HIGH
            }
            audio.sender.setParameters(ap)
        } catch (e: RuntimeException) {
            Log.w(TAG, "[$id] setting audio sender parameters failed", e)
        }
        try {
            val vp = video.sender.parameters
            vp.degradationPreference = RtpParameters.DegradationPreference.BALANCED
            vp.encodings.forEach {
                it.maxBitrateBps = VIDEO_MAX_BITRATE_BPS
                it.maxFramerate = 15
                it.bitratePriority = VIDEO_BITRATE_PRIORITY
                it.networkPriority = Priority.LOW
                it.active = videoWanted
            }
            video.sender.setParameters(vp)
        } catch (e: RuntimeException) {
            Log.w(TAG, "[$id] setting video sender parameters failed", e)
        }
    }

    /** Video on/off for this parent without renegotiation. */
    private fun applyVideoActive() {
        val v = videoTransceiver ?: return
        try {
            val vp = v.sender.parameters
            vp.encodings.forEach { it.active = videoWanted }
            v.sender.setParameters(vp)
        } catch (e: RuntimeException) {
            Log.w(TAG, "[$id] switching video failed", e)
        }
    }

    private fun onOfferCreated(sdp: SessionDescription) {
        val p = pc ?: return
        val gen = pcGeneration
        val munged = SessionDescription(sdp.type, SdpMunger.mungeOpus(sdp.description))
        p.setLocalDescription(SetSdpObserver(
            // Candidates are queued on the rtc thread until the offer is out (see onIceCandidate).
            onSuccess = {
                rtc.post {
                    if (!ended && gen == pcGeneration) {
                        offerSent = true
                        connection.send(Message.Offer(munged.description))
                        localCandidatesBeforeOffer.forEach { connection.send(it) }
                        localCandidatesBeforeOffer.clear()
                    }
                }
            },
            onFailure = { err -> rtc.post { if (gen == pcGeneration) mediaFailed("setLocalDescription failed: $err") } },
        ), munged)
    }

    private fun onAnswer(msg: Message.Answer) {
        val p = pc ?: return
        if (!offerSent) {
            Log.w(TAG, "[$id] answer before our offer was sent, ignored")
            return
        }
        if (answerReceived) {
            Log.w(TAG, "[$id] duplicate answer ignored")
            return
        }
        answerReceived = true
        val gen = pcGeneration
        val answer = SessionDescription(SessionDescription.Type.ANSWER, SdpMunger.mungeOpus(msg.sdp))
        p.setRemoteDescription(SetSdpObserver(
            onSuccess = {
                rtc.post {
                    if (ended || gen != pcGeneration) return@post
                    remoteDescriptionSet = true
                    pendingCandidates.forEach { pc?.addIceCandidate(it) }
                    pendingCandidates.clear()
                }
            },
            onFailure = { err -> rtc.post { if (gen == pcGeneration) mediaFailed("setRemoteDescription failed: $err") } },
        ), answer)
    }

    private fun onRemoteIce(msg: Message.Ice) {
        if (pc == null) return
        val c = IceCandidate(msg.mid, msg.mLineIndex, msg.candidate)
        if (remoteDescriptionSet) pc?.addIceCandidate(c) else pendingCandidates += c
    }

    private fun onIceState(state: PeerConnection.IceConnectionState) {
        if (ended) return
        Log.i(TAG, "[$id] ICE $state")
        if (state != iceState) DiagLog.log("RTC", "[p$id] ICE $state")
        iceState = state
        if (isMediaConnected) {
            mediaTimeout?.cancel(false)
            mediaTimeout = null
        }
        when (state) {
            PeerConnection.IceConnectionState.FAILED -> mediaFailed("ICE failed")
            PeerConnection.IceConnectionState.DISCONNECTED -> {
                iceDisconnectedTimeout?.cancel(false)
                val gen = pcGeneration
                iceDisconnectedTimeout = rtc.schedule(ICE_DISCONNECTED_TIMEOUT_MS) {
                    if (gen == pcGeneration && iceState == PeerConnection.IceConnectionState.DISCONNECTED) {
                        mediaFailed("ICE disconnected for ${ICE_DISCONNECTED_TIMEOUT_MS / 1000} s")
                    }
                }
            }
            else -> {
                iceDisconnectedTimeout?.cancel(false)
                iceDisconnectedTimeout = null
            }
        }
    }

    fun requestStats() {
        val p = pc ?: return
        if (ended) return
        p.getStats { report ->
            val s = StatsSummary.from(report)
            rtc.post {
                // Bitrate from the report timestamps of two consecutive snapshots of this PC.
                if (!ended && pc === p) lastStats = s.withBitrate(lastStats) { it.bytesSent }
            }
        }
    }

    /** Signaling connection is gone (or we are stopping): free the PeerConnection. Idempotent. */
    fun end(reason: String, sendBye: Boolean = false) {
        if (ended) return
        ended = true
        Log.i(TAG, "[$id] session ended: $reason")
        if (helloReceived) DiagLog.log("CONN", "[p$id] parent \"$parentName\" disconnected: $reason")
        tap.remove(connection)
        helloTimeout?.cancel(false)
        connection.close(reason, sendBye)
        pcGeneration++
        disposePeerConnection()
        listener.onEnded(this)
    }

    companion object {
        private const val TAG = "ParentSession"
        private const val HELLO_TIMEOUT_MS = 5_000L
        /** hello -> ICE CONNECTED must not take longer than this (LAN only, host candidates). */
        private const val MEDIA_TIMEOUT_MS = 20_000L
        private const val ICE_DISCONNECTED_TIMEOUT_MS = 10_000L
        /** After a failed media path (emergency channel in use): offer a new PeerConnection. */
        const val SELF_RESTART_MS = 2_000L
        /** Video bitrate cap (640x480 @ 15 fps looks fine at this rate; leaves room for audio). */
        const val VIDEO_MAX_BITRATE_BPS = 1_000_000
        const val AUDIO_BITRATE_PRIORITY = 4.0
        const val VIDEO_BITRATE_PRIORITY = 0.5
    }
}
