package de.mohrin.babyphone.protocol

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Babyphone signaling protocol, version 2 (version 1 plus pairing, authentication and standby).
 *
 * Transport: one plain TCP connection per parent unit. The BABY unit is the server
 * (default port [DEFAULT_PORT]); the PARENT unit connects. Every message is one UTF-8 JSON
 * object on a single line, terminated by `\n` (newline-delimited JSON). Lines longer than
 * [MAX_LINE_BYTES] are a protocol error.
 *
 * Message flow:
 * ```
 * parent -> baby   {"type":"hello","proto":1,"role":"parent","name":"Pixel 3"}
 * baby -> parent   {"type":"hello","proto":1,"role":"baby","name":"Nursery"}
 * baby -> parent   {"type":"offer","sdp":"v=0..."}        (baby always creates the offer)
 * parent -> baby   {"type":"answer","sdp":"v=0..."}
 * both directions  {"type":"ice","mid":"0","index":0,"candidate":"candidate:..."}   (trickle ICE)
 * both directions  {"type":"ping","seq":7,"ts":123456789}   every [PING_INTERVAL_MS]
 * both directions  {"type":"pong","seq":7,"ts":123456789}   (echoes seq + ts of the ping)
 * either side      {"type":"bye","reason":"stopped"}             (then the socket is closed)
 * ```
 *
 * Phase 2 additions (still version 1; all optional, unknown types/fields are ignored, so old
 * peers keep working). A peer announces what it understands in `hello.caps`:
 * ```
 * baby -> parent   {"type":"status","battery":57,"charging":true,"tempC":31.5,"mic":"ok",
 *                   "camera":"ok","parents":1,"video":true}            every ~5 s and on change
 * parent -> baby   {"type":"video","enabled":false}                    audio-only mode on/off
 * parent -> baby   {"type":"fallback","enabled":true}                  emergency audio on/off
 * baby -> parent   {"type":"audio","seq":12,"codec":"pcmu","rate":8000,"data":"<base64>"}
 * parent -> baby   {"type":"restart","reason":"..."}                   new PeerConnection + offer
 * parent -> baby   {"type":"camera","brightness":3}                    camera brightness level 0..6
 * ```
 * Babies with [CAP_CAMERA_CONTROL] add a `light` object to `status` (applied brightness).
 * Camera switch (0.2.4, [CAP_CAMERA_SWITCH]):
 * ```
 * parent -> baby   {"type":"camera_select","id":"1"}                    use this camera (id from status,
 *                                                                     or "next": the one after the current)
 * baby -> parent   status.cameras = {"current":"1","switching":false,"switches":2,
 *                   "list":[{"id":"0","facing":"back","wide":false,"n":0}, ...],
 *                   "failed":"2","failReason":"open_failed"}            (failed* only after a failure)
 * ```
 * A `camera_select` without a usable `id` is ignored (not a protocol error); an id the baby does
 * not know is ignored by the baby. The baby lists at most [MAX_CAMERAS] cameras, always including
 * the current one. `switching` is also true while it goes back after a failed switch (parents
 * then accept a longer picture gap). A malformed `status.cameras` is dropped (null), the rest of the
 * status stays valid.
 * A `camera` message whose `brightness` is missing or not a number is ignored (not a protocol
 * error); numbers out of range are clamped to 0..6.
 * The baby may send a new `offer` on the same connection at any time (restart request, or its
 * media stack was rebuilt); the parent then replaces its PeerConnection.
 *
 * `ts` is the pinger's own monotonic clock in ms (opaque to the receiver), so the pinger can
 * compute the round-trip time from the echoed value without synchronized clocks.
 *
 * Liveness: both sides send a ping every [PING_INTERVAL_MS] (1 s since phase 2; phase-1 peers
 * send every 2 s, receivers must not assume a fixed interval) and use a socket read timeout of
 * [READ_TIMEOUT_MS], so a dead peer is detected within ~6 s. Any failure closes the
 * connection; the parent then reconnects (backoff 0.5 s .. 5 s) and a fresh offer/answer
 * exchange happens. The parent's media supervision usually reacts earlier (no audio for 5 s).
 *
 * Compatibility: `proto` in `hello` is the protocol version. A peer that receives a hello
 * with a different major version answers `bye` with reason [BYE_UNSUPPORTED_PROTOCOL].
 * Unknown message types are ignored (forward compatibility); unknown fields are ignored.
 *
 * Version 2 (0.3.0): the hellos carry device ids and nonces; before anything else the parent
 * proves its long-term key (`auth`, baby answers `auth_ok`) or, the first time, the one-time
 * 4-letter code (`pair` / `paired`), and from then on every line in both directions carries a
 * MAC (pairing/LineMac.kt). Media stays WebRTC DTLS-SRTP; its fingerprints now travel inside
 * authenticated lines. `monitor` switches the baby unit between monitoring and standby.
 * See docs/PROTOCOL.md "Pairing and authentication" and "Standby".
 */
object Protocol {
    /**
     * 2 (0.3.0): pairing with a one-time 4-letter code, authenticated connections (every line
     * after the handshake carries a MAC), standby controlled by the parent units. Version-1 peers
     * get `bye` [BYE_UNSUPPORTED_PROTOCOL].
     */
    const val VERSION = 2
    const val DEFAULT_PORT = 47900
    /** NSD / DNS-SD service type. */
    const val SERVICE_TYPE = "_babyphone._tcp"
    /** 1 s so a late heartbeat can be flagged after 3 s with margin (was 2 s in phase 1). */
    const val PING_INTERVAL_MS = 1_000L
    const val READ_TIMEOUT_MS = 6_000
    const val MAX_LINE_BYTES = 256 * 1024

    const val BYE_UNSUPPORTED_PROTOCOL = "unsupported_protocol"
    const val BYE_TOO_MANY_PARENTS = "too_many_parents"
    const val BYE_STOPPED = "stopped"
    /**
     * Baby: the USER pressed Stop on the baby unit (added after phase 2, still version 1). A parent that
     * receives exactly this reason on an established connection ends monitoring WITHOUT alarm
     * and does not reconnect. Every other end of the connection (including [BYE_STOPPED]) still
     * alarms. Only sent by babies with [CAP_STOP_NOTICE].
     */
    const val BYE_STOPPED_BY_USER = "stopped_by_user"
    /** The sender's media stack is not (yet) usable. */
    const val BYE_NOT_READY = "not_ready"
    /** Baby: the microphone failed and the media stack is being rebuilt; the parent reconnects. */
    const val BYE_AUDIO_FAILED = "audio_failed"
    /** Baby (v2): the parent unit is not paired with this baby unit (unknown id or wrong proof). */
    const val BYE_NOT_PAIRED = "not_paired"
    /** Baby (v2): the pairing code was wrong. */
    const val BYE_WRONG_CODE = "wrong_code"
    /** Baby (v2): too many wrong codes; pairing works again after "New code" on the baby unit. */
    const val BYE_PAIRING_BLOCKED = "pairing_blocked"
    /** Parent (v2): it has no key for this baby unit and no code yet; the user is asked for the code. */
    const val BYE_PAIRING_NEEDED = "pairing_needed"
    /** Parent (v2): the baby unit's proof was wrong (not the paired baby unit). */
    const val BYE_AUTH_FAILED = "auth_failed"
    /** Either side (v2): the handshake did not finish in time. */
    const val BYE_HANDSHAKE_TIMEOUT = "handshake_timeout"

    /** `hello.caps` values (phase 2). */
    const val CAP_STATUS = "status"
    const val CAP_AUDIO_FALLBACK = "audio_fallback"
    const val CAP_RESTART = "restart"
    const val CAP_VIDEO_CONTROL = "video_control"
    /**
     * Baby: sends `bye` [BYE_STOPPED_BY_USER] when the user stops it. Parent: understands it
     * (ends monitoring without alarm).
     */
    const val CAP_STOP_NOTICE = "stop_notice"
    /**
     * Baby: understands `camera` (brightness level, shared by all parents, last change wins) and
     * reports `light` in `status`. Parent: sends `camera` (0.2.3, still version 1).
     */
    const val CAP_CAMERA_CONTROL = "camera_control"
    /**
     * Baby: reports its cameras in `status.cameras` and understands `camera_select` (shared by all
     * parents, last change wins). Parent: sends `camera_select` (0.2.4, still version 1).
     */
    const val CAP_CAMERA_SWITCH = "camera_switch"
    /**
     * Baby: reports `monitoring` in `status` and understands `monitor` (standby / monitoring,
     * shared by all parents, last change wins). Parent: sends `monitor` (0.3.0, version 2).
     */
    const val CAP_STANDBY = "standby"
    /** What this build understands; sent in every hello. */
    val CAPS: Set<String> = setOf(
        CAP_STATUS, CAP_AUDIO_FALLBACK, CAP_RESTART, CAP_VIDEO_CONTROL, CAP_STOP_NOTICE, CAP_CAMERA_CONTROL,
        CAP_CAMERA_SWITCH, CAP_STANDBY,
    )
    /** Highest `camera.brightness` value (see light/Brightness.kt); larger values are clamped. */
    const val MAX_CAMERA_BRIGHTNESS = 6
    /** `status.cameras`: at most this many entries are read; ids are cut to [MAX_CAMERA_ID_CHARS]. */
    const val MAX_CAMERAS = 8
    const val MAX_CAMERA_ID_CHARS = 64
    /** `status.cameras.failReason`: the chosen camera could not be opened (the previous one is used again). */
    const val CAMERA_FAIL_OPEN = "open_failed"
    /** `status.cameras.failReason`: the stored camera no longer exists (the default one is used). */
    const val CAMERA_FAIL_MISSING = "missing"

    /** Emergency audio: G.711 mu-law, 8 kHz mono, 100 ms per `audio` message. */
    const val FALLBACK_CODEC = "pcmu"
    const val FALLBACK_RATE = 8_000
    const val FALLBACK_FRAME_SAMPLES = 800
    /** A decoded `audio` payload larger than this is a protocol error (1 s of 8 kHz mu-law). */
    const val MAX_AUDIO_BYTES = 8_000

    /** Remote free-text fields are cut to these lengths and stripped of control characters. */
    const val MAX_NAME_CHARS = 64
    const val MAX_REASON_CHARS = 200
    const val MAX_CAPS = 32
    const val MAX_CAP_CHARS = 32
    const val MAX_TYPE_CHARS = 32
    /** `hello.id` is cut to this (valid ids have 32 hex characters). */
    const val MAX_ID_CHARS = 64
    /** base64 fields (`nonce`, `pub`, `mac`) are cut to this before decoding. */
    const val MAX_KEY_CHARS = 128

    /**
     * Makes a string from the peer safe for logs, UI and notifications: control characters
     * (CR, LF, tab, ...) become spaces, surrounding blanks are trimmed, and the result is cut
     * to [max] characters (without splitting a surrogate pair).
     */
    fun cleanText(s: String, max: Int): String {
        val sb = StringBuilder(minOf(s.length, max))
        for (c in s) {
            if (sb.length >= max) break
            sb.append(if (c.isISOControl() || c == '\u2028' || c == '\u2029') ' ' else c)
        }
        if (sb.isNotEmpty() && Character.isHighSurrogate(sb[sb.length - 1])) sb.setLength(sb.length - 1)
        return sb.toString().trim()
    }

    fun encode(message: Message): String {
        val o = JSONObject()
        o.put("type", message.type)
        when (message) {
            is Message.Hello -> {
                o.put("proto", message.proto)
                o.put("role", message.role.wire)
                o.put("name", message.name)
                if (message.caps.isNotEmpty()) o.put("caps", JSONArray(message.caps.sorted()))
                if (!message.video) o.put("video", false)
                message.id?.let { o.put("id", it) }
                message.nonce?.let { o.put("nonce", it) }
                if (message.pair) o.put("pair", true)
                message.pub?.let { o.put("pub", it) }
            }
            is Message.Auth -> o.put("mac", message.mac)
            is Message.AuthOk -> o.put("mac", message.mac)
            is Message.Pair -> o.put("mac", message.mac)
            is Message.Paired -> o.put("mac", message.mac)
            is Message.Monitor -> o.put("on", message.on)
            is Message.Status -> {
                val st = message.status
                o.put("battery", st.batteryPercent)
                o.put("charging", st.charging)
                if (st.temperatureC != null) o.put("tempC", st.temperatureC)
                o.put("mic", st.mic.wire)
                o.put("camera", st.camera.wire)
                o.put("parents", st.parents)
                o.put("video", st.video)
                st.monitoring?.let { o.put("monitoring", it) }
                st.monitoringBy?.let { o.put("monitoringBy", it) }
                st.light?.let { l ->
                    o.put(
                        "light",
                        JSONObject()
                            .put("level", l.level)
                            .put("control", l.control)
                            .put("ev", l.ev)
                            .put("evMax", l.evMax)
                            .put("lowLight", l.lowLight)
                            .put("minFps", l.minFps)
                            .put("maxFps", l.maxFps)
                            .put("night", l.night)
                            .put("applied", l.applied)
                            .put("seq", l.seq),
                    )
                }
                st.cameras?.let { c ->
                    val list = JSONArray()
                    c.list.forEach { cam ->
                        list.put(
                            JSONObject().put("id", cam.id).put("facing", cam.facing.wire).put("wide", cam.wide).put("n", cam.number),
                        )
                    }
                    val co = JSONObject()
                        .put("current", c.current)
                        .put("switching", c.switching)
                        .put("switches", c.switches)
                        .put("list", list)
                    c.failedId?.let { co.put("failed", it) }
                    c.failReason?.let { co.put("failReason", it) }
                    o.put("cameras", co)
                }
            }
            is Message.CameraControl -> o.put("brightness", message.brightness)
            is Message.CameraSelect -> o.put("id", message.id)
            is Message.Video -> o.put("enabled", message.enabled)
            is Message.Fallback -> o.put("enabled", message.enabled)
            is Message.Audio -> {
                o.put("seq", message.seq)
                o.put("codec", message.codec)
                o.put("rate", message.rate)
                o.put("data", Base64Codec.encode(message.data))
            }
            is Message.Restart -> o.put("reason", message.reason)
            is Message.Offer -> o.put("sdp", message.sdp)
            is Message.Answer -> o.put("sdp", message.sdp)
            is Message.Ice -> {
                o.put("mid", message.mid ?: JSONObject.NULL)
                o.put("index", message.mLineIndex)
                o.put("candidate", message.candidate)
            }
            is Message.Ping -> {
                o.put("seq", message.seq)
                o.put("ts", message.ts)
            }
            is Message.Pong -> {
                o.put("seq", message.seq)
                o.put("ts", message.ts)
            }
            is Message.Bye -> o.put("reason", message.reason)
            is Message.Unknown -> Unit
        }
        // JSONObject.toString() escapes control characters, so the result never contains '\n'.
        return o.toString()
    }

    /**
     * Decodes one line. Throws [ProtocolException] for malformed JSON or missing/invalid fields.
     * Returns [Message.Unknown] for a well-formed message of an unknown type.
     */
    fun decode(line: String): Message {
        val o = try {
            JSONObject(line)
        } catch (e: JSONException) {
            throw ProtocolException("invalid JSON: ${e.message}")
        }
        val type = o.optString("type", "")
        if (type.isEmpty()) throw ProtocolException("missing type")
        return try {
            when (type) {
                "hello" -> {
                    val role = Role.fromWire(o.getString("role"))
                        ?: throw ProtocolException("invalid role")
                    val capsArray = o.optJSONArray("caps")
                    val caps = if (capsArray == null) emptySet() else
                        (0 until minOf(capsArray.length(), MAX_CAPS))
                            .mapNotNull { capsArray.optString(it, "").let { c -> cleanText(c, MAX_CAP_CHARS) }.ifEmpty { null } }
                            .toSet()
                    Message.Hello(
                        o.getInt("proto"), role, cleanText(o.optString("name", ""), MAX_NAME_CHARS), caps,
                        o.optBoolean("video", true),
                        id = (o.opt("id") as? String)?.take(MAX_ID_CHARS),
                        nonce = (o.opt("nonce") as? String)?.take(MAX_KEY_CHARS),
                        pair = o.optBoolean("pair", false),
                        pub = (o.opt("pub") as? String)?.take(MAX_KEY_CHARS),
                    )
                }
                "auth" -> Message.Auth(macField(o))
                "auth_ok" -> Message.AuthOk(macField(o))
                "pair" -> Message.Pair(macField(o))
                "paired" -> Message.Paired(macField(o))
                "monitor" -> Message.Monitor(o.getBoolean("on"))
                "status" -> Message.Status(
                    BabyStatus(
                        batteryPercent = o.optInt("battery", -1).coerceIn(-1, 100),
                        charging = o.optBoolean("charging", false),
                        temperatureC = if (o.has("tempC") && !o.isNull("tempC")) o.getDouble("tempC") else null,
                        mic = DeviceHealth.fromWire(o.optString("mic", "")),
                        camera = DeviceHealth.fromWire(o.optString("camera", "")),
                        parents = o.optInt("parents", -1),
                        video = o.optBoolean("video", true),
                        monitoring = if (o.opt("monitoring") is Boolean) o.getBoolean("monitoring") else null,
                        monitoringBy = (o.opt("monitoringBy") as? String)?.let { cleanText(it, MAX_NAME_CHARS) }?.ifEmpty { null },
                        light = o.optJSONObject("light")?.let { decodeLight(it) },
                        cameras = o.optJSONObject("cameras")?.let { decodeCameras(it) },
                    ),
                )
                "camera" -> {
                    // Lenient: a malformed level is ignored instead of ending the connection, and
                    // huge numbers are clamped (getInt would wrap a long before clamping).
                    val v = o.optDouble("brightness", Double.NaN)
                    if (v.isNaN()) Message.Unknown("camera") else Message.CameraControl(v.coerceIn(0.0, MAX_CAMERA_BRIGHTNESS.toDouble()).toInt())
                }
                "camera_select" -> {
                    // Lenient like `camera`: no usable id = ignored.
                    val id = cleanId(o.opt("id"))
                    if (id == null) Message.Unknown("camera_select") else Message.CameraSelect(id)
                }
                "video" -> Message.Video(o.getBoolean("enabled"))
                "fallback" -> Message.Fallback(o.getBoolean("enabled"))
                "audio" -> {
                    val data = Base64Codec.decode(o.getString("data"))
                        ?: throw ProtocolException("bad audio data")
                    if (data.size > MAX_AUDIO_BYTES) throw ProtocolException("audio frame too large")
                    Message.Audio(o.getLong("seq"), o.getString("codec"), o.getInt("rate"), data)
                }
                "restart" -> Message.Restart(cleanText(o.optString("reason", ""), MAX_REASON_CHARS))
                "offer" -> Message.Offer(requireNonEmpty(o, "sdp"))
                "answer" -> Message.Answer(requireNonEmpty(o, "sdp"))
                "ice" -> Message.Ice(
                    mid = if (o.isNull("mid")) null else o.getString("mid"),
                    mLineIndex = o.getInt("index"),
                    candidate = requireNonEmpty(o, "candidate"),
                )
                "ping" -> Message.Ping(o.getLong("seq"), o.getLong("ts"))
                "pong" -> Message.Pong(o.getLong("seq"), o.getLong("ts"))
                "bye" -> {
                    // rawReason: the reason exactly as sent, only if it is a JSON string (used for
                    // the strict "stopped by the user" check; never shown).
                    val raw = o.opt("reason") as? String
                    Message.Bye(cleanText(raw ?: o.optString("reason", ""), MAX_REASON_CHARS), raw)
                }
                else -> Message.Unknown(cleanText(type, MAX_TYPE_CHARS))
            }
        } catch (e: JSONException) {
            throw ProtocolException("bad $type message: ${e.message}")
        }
    }

    /** Optional `status.light`; wrongly typed fields fall back to "unknown" instead of failing. */
    private fun decodeLight(o: JSONObject): CameraLight = CameraLight(
        level = o.optInt("level", 0).coerceIn(0, MAX_CAMERA_BRIGHTNESS),
        control = o.optBoolean("control", false),
        ev = o.optDouble("ev", 0.0).takeIf { it.isFinite() }?.coerceIn(-20.0, 20.0) ?: 0.0,
        evMax = o.optDouble("evMax", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 20.0) ?: 0.0,
        lowLight = o.optBoolean("lowLight", false),
        minFps = o.optInt("minFps", -1).coerceIn(-1, 240),
        maxFps = o.optInt("maxFps", -1).coerceIn(-1, 240),
        night = o.optBoolean("night", false),
        applied = o.optBoolean("applied", true),
        seq = o.optInt("seq", -1).coerceAtLeast(-1),
    )

    /** A camera id from the peer: a non-empty JSON string, cleaned and cut; else null. */
    private fun cleanId(v: Any?): String? = (v as? String)?.let { cleanText(it, MAX_CAMERA_ID_CHARS) }?.ifEmpty { null }

    /** Optional `status.cameras`; null if `current` or every list entry is unusable. */
    private fun decodeCameras(o: JSONObject): BabyCameras? {
        val current = cleanId(o.opt("current")) ?: return null
        val arr = o.optJSONArray("list") ?: return null
        val list = (0 until minOf(arr.length(), MAX_CAMERAS)).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = cleanId(e.opt("id")) ?: return@mapNotNull null
            CameraInfo(
                id = id,
                facing = CameraFacing.fromWire(e.opt("facing") as? String),
                wide = e.optBoolean("wide", false),
                number = e.optInt("n", 0).coerceIn(0, 99),
            )
        }.distinctBy { it.id }
        if (list.isEmpty()) return null
        return BabyCameras(
            current = current,
            list = list,
            switching = o.optBoolean("switching", false),
            switches = o.optInt("switches", 0).coerceAtLeast(0),
            failedId = cleanId(o.opt("failed")),
            failReason = (o.opt("failReason") as? String)?.let { cleanText(it, MAX_REASON_CHARS) }?.ifEmpty { null },
        )
    }

    /** `mac` of the handshake messages: base64 of 32 bytes (checked by the handshake). */
    private fun macField(o: JSONObject): String = (o.opt("mac") as? String)?.take(MAX_KEY_CHARS)
        ?: throw ProtocolException("missing mac")

    private fun requireNonEmpty(o: JSONObject, key: String): String {
        val v = o.getString(key)
        if (v.isEmpty()) throw ProtocolException("empty $key")
        return v
    }
}

enum class Role(val wire: String) {
    BABY("baby"),
    PARENT("parent");

    companion object {
        fun fromWire(s: String): Role? = entries.firstOrNull { it.wire == s }
    }
}

sealed class Message(val type: String) {
    /**
     * [caps]: optional features the sender understands ([Protocol.CAPS]); empty for phase-1 peers.
     * [video]: parent only, false = audio-only mode from the start (default true).
     */
    data class Hello(
        val proto: Int,
        val role: Role,
        val name: String,
        val caps: Set<String> = emptySet(),
        val video: Boolean = true,
        /** v2: the sender's device id (32 hex characters). */
        val id: String? = null,
        /** v2: 16 random bytes, base64, fresh for every connection. */
        val nonce: String? = null,
        /** v2, parent only: it knows the pairing code and wants to pair on this connection. */
        val pair: Boolean = false,
        /** v2, only when pairing: the sender's ephemeral P-256 public key, 65 bytes, base64. */
        val pub: String? = null,
    ) : Message("hello")
    /** v2, parent -> baby: proof of the long-term key (`mac` = base64 of 32 bytes). */
    data class Auth(val mac: String) : Message("auth")
    /** v2, baby -> parent: the baby's proof of the long-term key; the connection is authenticated. */
    data class AuthOk(val mac: String) : Message("auth_ok")
    /** v2, parent -> baby: proof of the pairing code. */
    data class Pair(val mac: String) : Message("pair")
    /** v2, baby -> parent: pairing accepted, the baby's proof of the code; the connection is authenticated. */
    data class Paired(val mac: String) : Message("paired")
    /** v2, parent -> baby: monitoring on (true) or standby (false); shared by all parents, last change wins. */
    data class Monitor(val on: Boolean) : Message("monitor")
    /** Baby -> parent, every ~5 s and on change. */
    data class Status(val status: BabyStatus) : Message("status")
    /** Parent -> baby: send video to this parent (false = audio-only mode). */
    data class Video(val enabled: Boolean) : Message("video")
    /** Parent -> baby: start/stop the emergency audio stream over this connection. */
    data class Fallback(val enabled: Boolean) : Message("fallback")
    /** Baby -> parent: one emergency audio frame ([Protocol.FALLBACK_CODEC], [rate] Hz mono). */
    class Audio(val seq: Long, val codec: String, val rate: Int, val data: ByteArray) : Message("audio") {
        override fun equals(other: Any?): Boolean =
            other is Audio && other.seq == seq && other.codec == codec && other.rate == rate && other.data.contentEquals(data)

        override fun hashCode(): Int = (seq.hashCode() * 31 + codec.hashCode()) * 31 + data.contentHashCode()
        override fun toString(): String = "Audio(seq=$seq, codec=$codec, rate=$rate, bytes=${data.size})"
    }
    /**
     * Parent -> baby: camera brightness level 0..[Protocol.MAX_CAMERA_BRIGHTNESS] (0 = normal auto
     * exposure). Shared by all parents of the baby unit; the last change wins.
     */
    data class CameraControl(val brightness: Int) : Message("camera")
    /**
     * Parent -> baby: film with the camera [id] (an id from `status.cameras.list`). Shared by all
     * parents of the baby unit; the last change wins.
     */
    data class CameraSelect(val id: String) : Message("camera_select")
    /** Parent -> baby: replace the PeerConnection and send a new offer on this connection. */
    data class Restart(val reason: String) : Message("restart")
    data class Offer(val sdp: String) : Message("offer")
    data class Answer(val sdp: String) : Message("answer")
    data class Ice(val mid: String?, val mLineIndex: Int, val candidate: String) : Message("ice")
    data class Ping(val seq: Long, val ts: Long) : Message("ping")
    data class Pong(val seq: Long, val ts: Long) : Message("pong")
    /**
     * [reason]: cleaned for logs/UI. [rawReason]: the reason exactly as received (null if it was
     * missing or not a string); for locally created messages the same as [reason].
     */
    data class Bye(val reason: String, val rawReason: String? = reason) : Message("bye")
    /** A well-formed message with a type this version does not know. Ignored by receivers. */
    data class Unknown(val unknownType: String) : Message(unknownType)
}

class ProtocolException(message: String) : IOException(message)

/** Health of the baby's microphone / camera as reported in `status`. */
enum class DeviceHealth(val wire: String) {
    OK("ok"),
    FAILED("failed"),
    /** Deliberately off (camera: no parent wants video). */
    OFF("off"),
    UNKNOWN("unknown");

    companion object {
        fun fromWire(s: String): DeviceHealth = entries.firstOrNull { it.wire == s } ?: UNKNOWN
    }
}

/**
 * Baby unit status as sent to one parent. [batteryPercent] -1 = unknown, [temperatureC] null =
 * unknown, [parents] = parent units connected to the baby (hello done), [video] = the baby is
 * sending video to THIS parent.
 */
data class BabyStatus(
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val temperatureC: Double? = null,
    val mic: DeviceHealth = DeviceHealth.UNKNOWN,
    val camera: DeviceHealth = DeviceHealth.UNKNOWN,
    val parents: Int = -1,
    val video: Boolean = true,
    /** Brightness in effect on the baby's camera; null = not reported (older baby unit). */
    val light: CameraLight? = null,
    /** The baby's cameras and the one in use (0.2.4); null = not reported (older baby unit). */
    val cameras: BabyCameras? = null,
    /** v2: true = monitoring (sound and picture), false = standby; null = not reported. */
    val monitoring: Boolean? = null,
    /** v2: name of the parent unit that switched monitoring/standby last; null = the baby unit itself or nobody. */
    val monitoringBy: String? = null,
)

/** Which way a camera looks. Unknown wire values read as [EXTERNAL]. */
enum class CameraFacing(val wire: String) {
    BACK("back"),
    FRONT("front"),
    EXTERNAL("external");

    companion object {
        fun fromWire(s: String?): CameraFacing = entries.firstOrNull { it.wire == s } ?: EXTERNAL
    }
}

/**
 * One usable camera of the baby unit. The label is built by each side in its own language from
 * [facing], [wide] and [number] (see rtc/CameraCatalog.kt), so both show the same name.
 *
 * @param wide its field of view is clearly larger than that of the narrower main (back / front) camera
 * @param number 1, 2, ... when several cameras would otherwise get the same label, else 0
 */
data class CameraInfo(
    val id: String,
    val facing: CameraFacing,
    val wide: Boolean = false,
    val number: Int = 0,
)

/**
 * `status.cameras`: the cameras of the baby unit and the one in use.
 *
 * @param current the selected camera (it may still be opening while [switching])
 * @param switching a switch to [current] is in progress (not confirmed by a picture yet)
 * @param switches successful camera switches since the baby unit started
 * @param failedId the camera of the last failure, if any; [failReason] says what happened
 *   ([Protocol.CAMERA_FAIL_OPEN], [Protocol.CAMERA_FAIL_MISSING]). Cleared by the next switch.
 */
data class BabyCameras(
    val current: String,
    val list: List<CameraInfo>,
    val switching: Boolean = false,
    val switches: Int = 0,
    val failedId: String? = null,
    val failReason: String? = null,
)

/**
 * `status.light`: the shared camera brightness level and what the camera really applies.
 *
 * @param level shared camera level 0..[Protocol.MAX_CAMERA_BRIGHTNESS] (last parent change wins)
 * @param control the camera can apply it (false: fallback capturer / Camera1 - the parents then
 *   brighten digitally only)
 * @param ev exposure compensation in effect, EV
 * @param evMax the largest positive compensation offered by the camera, EV (capped)
 * @param lowLight long exposures allowed: fewer pictures per second in the dark
 * @param minFps / [maxFps] AE target frame-rate range in effect, -1 unknown
 * @param night night scene mode in effect
 * @param applied the camera runs and the values above are those of [level] (false while the
 *   camera is off or the new settings are still on their way to it); missing = true
 * @param seq camera requests the baby received since it started (0 = nobody set a level since
 *   it started, so a rejoining parent re-sends its own; -1 = not reported)
 */
data class CameraLight(
    val level: Int = 0,
    val control: Boolean = false,
    val ev: Double = 0.0,
    val evMax: Double = 0.0,
    val lowLight: Boolean = false,
    val minFps: Int = -1,
    val maxFps: Int = -1,
    val night: Boolean = false,
    val applied: Boolean = true,
    val seq: Int = -1,
)

/**
 * RFC 4648 base64 (standard alphabet, with padding, no line breaks). Own implementation because
 * java.util.Base64 needs API 26 and android.util.Base64 is not available in JVM unit tests.
 */
object Base64Codec {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val REVERSE = IntArray(128) { -1 }.also { r -> ALPHABET.forEachIndexed { i, c -> r[c.code] = i } }

    fun encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < data.size) {
            val n = (data[i].toInt() and 0xff shl 16) or (data[i + 1].toInt() and 0xff shl 8) or (data[i + 2].toInt() and 0xff)
            sb.append(ALPHABET[n shr 18 and 63]).append(ALPHABET[n shr 12 and 63])
                .append(ALPHABET[n shr 6 and 63]).append(ALPHABET[n and 63])
            i += 3
        }
        val rest = data.size - i
        if (rest == 1) {
            val n = data[i].toInt() and 0xff shl 16
            sb.append(ALPHABET[n shr 18 and 63]).append(ALPHABET[n shr 12 and 63]).append("==")
        } else if (rest == 2) {
            val n = (data[i].toInt() and 0xff shl 16) or (data[i + 1].toInt() and 0xff shl 8)
            sb.append(ALPHABET[n shr 18 and 63]).append(ALPHABET[n shr 12 and 63]).append(ALPHABET[n shr 6 and 63]).append('=')
        }
        return sb.toString()
    }

    /** Returns null for malformed input (wrong length, characters outside the alphabet). */
    fun decode(s: String): ByteArray? {
        if (s.length % 4 != 0) return null
        if (s.isEmpty()) return ByteArray(0)
        val pad = if (s.endsWith("==")) 2 else if (s.endsWith("=")) 1 else 0
        val out = ByteArray(s.length / 4 * 3 - pad)
        var o = 0
        var i = 0
        while (i < s.length) {
            var n = 0
            for (k in 0 until 4) {
                val c = s[i + k]
                val v = if (c == '=' && i + k >= s.length - pad) 0 else {
                    if (c.code >= 128) return null
                    REVERSE[c.code].takeIf { it >= 0 } ?: return null
                }
                n = n shl 6 or v
            }
            if (o < out.size) out[o++] = (n shr 16).toByte()
            if (o < out.size) out[o++] = (n shr 8).toByte()
            if (o < out.size) out[o++] = n.toByte()
            i += 4
        }
        return out
    }
}

/**
 * Reads `\n`-terminated UTF-8 lines with a hard length limit. A trailing `\r` is stripped.
 * Not thread-safe; use from the single reader thread of a connection.
 */
class LineReader(private val input: InputStream, private val maxLineBytes: Int = Protocol.MAX_LINE_BYTES) {
    private val buf = ByteArray(8192)
    private var pos = 0
    private var len = 0
    private val line = ByteArrayOutputStream(1024)

    /** Returns the next line, or null at end of stream. Partial data before EOF is discarded. */
    fun readLine(): String? {
        line.reset()
        while (true) {
            if (pos == len) {
                len = input.read(buf)
                pos = 0
                if (len <= 0) {
                    len = 0
                    return null
                }
            }
            val start = pos
            while (pos < len && buf[pos] != '\n'.code.toByte()) pos++
            val chunk = pos - start
            if (line.size() + chunk > maxLineBytes) throw ProtocolException("line too long")
            line.write(buf, start, chunk)
            if (pos < len) {
                pos++ // consume '\n'
                var bytes = line.toByteArray()
                if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes = bytes.copyOf(bytes.size - 1)
                return String(bytes, Charsets.UTF_8)
            }
        }
    }
}
