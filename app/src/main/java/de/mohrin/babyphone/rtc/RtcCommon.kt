package de.mohrin.babyphone.rtc

import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong

object RtcCommon {
    /** LAN only: no ICE servers at all, host candidates only. */
    fun lanRtcConfiguration(): PeerConnection.RTCConfiguration =
        PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            candidateNetworkPolicy = PeerConnection.CandidateNetworkPolicy.ALL
            // IPv4 is always present on a home LAN; IPv6 privacy addresses only add churn.
            disableIPv6OnWifi = true
            keyType = PeerConnection.KeyType.ECDSA
            enableDscp = true
        }

    fun emptyConstraints() = MediaConstraints()
}

/** Observer with no-op defaults; subclasses override what they need. */
open class PcObserver : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
    override fun onIceCandidate(candidate: IceCandidate) {}
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
    override fun onAddStream(stream: MediaStream) {}
    override fun onRemoveStream(stream: MediaStream) {}
    override fun onDataChannel(channel: DataChannel) {}
    override fun onRenegotiationNeeded() {}
    override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
    override fun onTrack(transceiver: RtpTransceiver) {}
}

/** SdpObserver for createOffer/createAnswer. Callbacks arrive on a WebRTC thread. */
class CreateSdpObserver(
    private val onSuccess: (SessionDescription) -> Unit,
    private val onFailure: (String) -> Unit,
) : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription) = onSuccess(sdp)
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) = onFailure(error ?: "unknown")
    override fun onSetFailure(error: String?) {}
}

/** SdpObserver for setLocalDescription/setRemoteDescription. Callbacks arrive on a WebRTC thread. */
class SetSdpObserver(
    private val onSuccess: () -> Unit,
    private val onFailure: (String) -> Unit,
) : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) {}
    override fun onSetSuccess() = onSuccess()
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) = onFailure(error ?: "unknown")
}

/**
 * Thread-safe sink that stays attached to the remote video track for the whole session and
 * forwards frames to an optional UI renderer. It also tracks the time of the last frame,
 * so frame age is known even while no renderer is attached (screen off).
 */
class ProxyVideoSink : VideoSink {
    /**
     * The UI renderer. A renderer attached while no frame has arrived since [reset] is cleared,
     * so it never shows a picture from an earlier connection as if it were live.
     */
    @Volatile var target: VideoSink? = null
        set(v) {
            field = v
            if (v != null && lastFrameAt == 0L) clear(v)
        }
    @Volatile var lastFrameAt: Long = 0L
        private set
    private val frames = AtomicLong(0)
    @Volatile var frameWidth = 0
        private set
    @Volatile var frameHeight = 0
        private set

    val frameCount: Long get() = frames.get()

    override fun onFrame(frame: VideoFrame) {
        lastFrameAt = SystemClock.elapsedRealtime()
        frames.incrementAndGet()
        frameWidth = frame.rotatedWidth
        frameHeight = frame.rotatedHeight
        target?.onFrame(frame)
    }

    /** ms since the last frame, or -1 if none since [reset]. */
    fun frameAgeMs(): Long {
        val t = lastFrameAt
        return if (t == 0L) -1L else SystemClock.elapsedRealtime() - t
    }

    /**
     * New PeerConnection / no picture any more: forget the frame time and blank the renderer
     * (SurfaceViewRenderer keeps showing the last decoded frame otherwise, which looks live).
     * Any thread: clearImage() only posts to the renderer's own thread.
     */
    fun reset() {
        lastFrameAt = 0L
        target?.let { clear(it) }
    }

    private fun clear(sink: VideoSink) {
        try {
            (sink as? SurfaceViewRenderer)?.clearImage()
        } catch (_: RuntimeException) {
            // renderer already released
        }
    }
}
