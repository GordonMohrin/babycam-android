package de.mohrin.babyphone.baby

import android.content.Context
import android.media.MediaRecorder
import android.util.Log
import de.mohrin.babyphone.rtc.RtcExecutor
import de.mohrin.babyphone.rtc.SyntheticToneSource
import de.mohrin.babyphone.rtc.VideoCaptureController
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpCapabilities
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Everything media-related on the baby unit that is shared by all parent connections:
 * EglBase, factory, audio device module, the one audio track and the one video track.
 * Create, use and [release] only on [rtc].
 */
class BabyMedia private constructor(
    val eglBase: EglBase,
    val adm: JavaAudioDeviceModule,
    val factory: PeerConnectionFactory,
    val audioSource: AudioSource,
    val audioTrack: AudioTrack,
    val videoSource: VideoSource,
    val videoTrack: VideoTrack,
    val capture: VideoCaptureController,
    val audioSourceName: String,
) {
    /**
     * Video codec preference for the sender: H.264 first (only present if a hardware encoder
     * exists), then VP8 (software fallback, always present), then everything else.
     * Codecs must be in the receiver capability list (setCodecPreferences rule) and we keep
     * only those the sender can actually encode.
     */
    fun videoCodecPreferences(): List<RtpCapabilities.CodecCapability> {
        val send = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
        val recv = factory.getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
        val auxiliary = setOf("rtx", "red", "ulpfec", "flexfec-03")
        val usable = recv.filter { r ->
            r.name.lowercase() in auxiliary || send.any { it.mimeType.equals(r.mimeType, true) && it.parameters == r.parameters }
        }
        fun rank(c: RtpCapabilities.CodecCapability): Int = when {
            c.name.equals("H264", true) && c.parameters["packetization-mode"] == "1" &&
                c.parameters["profile-level-id"]?.startsWith("42e0") == true -> 0
            c.name.equals("H264", true) && c.parameters["packetization-mode"] == "1" -> 1
            c.name.equals("H264", true) -> 2
            c.name.equals("VP8", true) -> 3
            c.name.lowercase() in auxiliary -> 5
            else -> 4
        }
        return usable.sortedBy { rank(it) }
    }

    fun release() {
        capture.release()
        videoTrack.dispose()
        videoSource.dispose()
        audioTrack.dispose()
        audioSource.dispose()
        factory.dispose()
        adm.release()
        eglBase.release()
    }

    companion object {
        private const val TAG = "BabyMedia"

        /**
         * @param useMicSource false = MediaRecorder.AudioSource.VOICE_RECOGNITION (preferred, little
         *   platform processing); true = MIC (fallback if VOICE_RECOGNITION fails on a device).
         * @param synthetic test pattern video + 440 Hz tone instead of camera + microphone.
         */
        fun create(
            context: Context,
            rtc: RtcExecutor,
            useMicSource: Boolean,
            synthetic: Boolean,
            onAudioRecordError: (String, Boolean) -> Unit,
            onAudioRecordStarted: () -> Unit,
            onAudioRecordStopped: () -> Unit = {},
            samplesTap: JavaAudioDeviceModule.SamplesReadyCallback? = null,
            /** Debug: scene brightness of the synthetic picture (1 = normal, 0.15 = dark room). */
            syntheticDarkRoom: Double = 1.0,
            /** The camera to start with (persisted choice), null = default. */
            cameraId: String? = null,
            /** The last camera that delivered a picture (persisted), fall-back if [cameraId] fails at start. */
            goodCameraId: String? = null,
            /** Debug (synthetic only): offer a camera that never starts. */
            syntheticBrokenCamera: Boolean = false,
        ): BabyMedia {
            check(rtc.isOnThread())
            // Everything created so far, released in reverse order if a later step throws
            // (EglBase/ADM/factory creation and the camera enumerator can all fail).
            val cleanup = ArrayList<() -> Unit>()
            try {
                val eglBase = EglBase.create()
                cleanup += { eglBase.release() }
                val source = if (useMicSource) MediaRecorder.AudioSource.MIC else MediaRecorder.AudioSource.VOICE_RECOGNITION
                val sourceName = when {
                    synthetic -> "tone440"
                    useMicSource -> "MIC"
                    else -> "VOICE_RECOGNITION"
                }
                val admBuilder = JavaAudioDeviceModule.builder(context)
                    .setUseHardwareAcousticEchoCanceler(false)
                    .setUseHardwareNoiseSuppressor(false)
                    .setUseStereoInput(false)
                    .setUseStereoOutput(false)
                    .setAudioSource(source)
                    .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                        override fun onWebRtcAudioRecordInitError(msg: String?) = onAudioRecordError("init: $msg", true)
                        override fun onWebRtcAudioRecordStartError(
                            code: JavaAudioDeviceModule.AudioRecordStartErrorCode?,
                            msg: String?,
                        ) = onAudioRecordError("start $code: $msg", true)

                        // Read error: WebRTC's record thread has stopped; recording does not resume by itself.
                        override fun onWebRtcAudioRecordError(msg: String?) = onAudioRecordError("record: $msg", false)
                    })
                    .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                        override fun onWebRtcAudioRecordStart() {
                            Log.i(TAG, "audio record started ($sourceName)")
                            onAudioRecordStarted()
                        }

                        override fun onWebRtcAudioRecordStop() {
                            Log.i(TAG, "audio record stopped")
                            onAudioRecordStopped()
                        }
                    })
                if (synthetic) admBuilder.setAudioBufferCallback(SyntheticToneSource())
                // Emergency audio channel: a copy of every recorded 10 ms buffer (also the
                // synthetic tone, which is written into the same buffer before this callback).
                if (samplesTap != null) admBuilder.setSamplesReadyCallback(samplesTap)
                val adm = admBuilder.createAudioDeviceModule()
                cleanup += { adm.release() }
                // Synthetic: never open the microphone; the tone callback fills (and paces) the buffers.
                if (synthetic) adm.setAudioRecordEnabled(false)

                val factory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(adm)
                    .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, false, false))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
                    .createPeerConnectionFactory()
                cleanup += { factory.dispose() }

                // Software audio processing off: we want to hear quiet breathing, not a "clean" voice.
                val constraints = MediaConstraints().apply {
                    mandatory += MediaConstraints.KeyValuePair("googEchoCancellation", "false")
                    mandatory += MediaConstraints.KeyValuePair("googNoiseSuppression", "false")
                    mandatory += MediaConstraints.KeyValuePair("googAutoGainControl", "false")
                    mandatory += MediaConstraints.KeyValuePair("googHighpassFilter", "true")
                }
                val audioSource = factory.createAudioSource(constraints)
                cleanup += { audioSource.dispose() }
                val audioTrack = factory.createAudioTrack("baby-audio", audioSource).apply { setEnabled(true) }
                cleanup += { audioTrack.dispose() }

                val videoSource = factory.createVideoSource(false)
                cleanup += { videoSource.dispose() }
                val videoTrack = factory.createVideoTrack("baby-video", videoSource).apply { setEnabled(true) }
                cleanup += { videoTrack.dispose() }
                val capture = VideoCaptureController(
                    context, rtc, eglBase.eglBaseContext, videoSource, synthetic, syntheticDarkRoom = syntheticDarkRoom,
                    initialCameraId = cameraId, goodCameraId = goodCameraId, syntheticBrokenCamera = syntheticBrokenCamera,
                )
                return BabyMedia(eglBase, adm, factory, audioSource, audioTrack, videoSource, videoTrack, capture, sourceName)
            } catch (t: Throwable) {
                cleanup.asReversed().forEach {
                    try {
                        it()
                    } catch (e: Throwable) {
                        Log.w(TAG, "cleanup after failed create", e)
                    }
                }
                throw t
            }
        }
    }
}
