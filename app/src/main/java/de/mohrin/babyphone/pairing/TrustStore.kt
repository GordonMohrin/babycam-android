package de.mohrin.babyphone.pairing

import android.content.Context
import android.content.SharedPreferences
import de.mohrin.babyphone.protocol.Base64Codec
import org.json.JSONObject

/** A paired phone: its device id, its name at pairing time and the shared long-term key. */
data class TrustedPeer(val id: String, val name: String, val key: ByteArray, val pairedAtWallMs: Long) {
    override fun equals(other: Any?): Boolean =
        other is TrustedPeer && other.id == id && other.name == name && other.key.contentEquals(key) && other.pairedAtWallMs == pairedAtWallMs

    override fun hashCode(): Int = id.hashCode()
    override fun toString(): String = "TrustedPeer(id=$id, name=$name)"
}

/** Paired peers of one role (thread-safe). */
interface TrustStore {
    fun get(id: String): TrustedPeer?
    fun put(peer: TrustedPeer)
    fun remove(id: String)
    fun all(): List<TrustedPeer>
    fun clear()
}

/** In-memory store (unit tests). */
class MemoryTrustStore : TrustStore {
    private val map = LinkedHashMap<String, TrustedPeer>()
    @Synchronized override fun get(id: String) = map[id]
    @Synchronized override fun put(peer: TrustedPeer) { map[peer.id] = peer }
    @Synchronized override fun remove(id: String) { map.remove(id) }
    @Synchronized override fun all() = map.values.toList()
    @Synchronized override fun clear() = map.clear()
}

/**
 * Peers in app-private SharedPreferences (excluded from cloud backup and device transfer, see
 * res/xml): the key never leaves the phone. One file per role, so a phone that is used as baby
 * AND parent unit keeps the two lists apart. Also holds this phone's own device id.
 */
class PrefsTrustStore(context: Context, fileName: String) : TrustStore {
    private val sp: SharedPreferences = context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)

    @Synchronized override fun get(id: String): TrustedPeer? = sp.getString(PEER + id, null)?.let { decode(id, it) }

    @Synchronized override fun put(peer: TrustedPeer) {
        val o = JSONObject().put("name", peer.name).put("key", Base64Codec.encode(peer.key)).put("at", peer.pairedAtWallMs)
        sp.edit().putString(PEER + peer.id, o.toString()).commit()
    }

    @Synchronized override fun remove(id: String) {
        sp.edit().remove(PEER + id).commit()
    }

    @Synchronized override fun all(): List<TrustedPeer> = sp.all.entries
        .filter { it.key.startsWith(PEER) }
        .mapNotNull { (k, v) -> (v as? String)?.let { decode(k.removePrefix(PEER), it) } }
        .sortedBy { it.pairedAtWallMs }

    @Synchronized override fun clear() {
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith(PEER) }.forEach { e.remove(it) }
        e.commit()
    }

    /** This phone's id in this role (created once, kept until the app data is cleared). */
    @Synchronized fun ownId(): String {
        sp.getString(OWN_ID, null)?.takeIf { PairingCrypto.isValidDeviceId(it) }?.let { return it }
        val id = PairingCrypto.newDeviceId()
        sp.edit().putString(OWN_ID, id).commit()
        return id
    }

    private fun decode(id: String, s: String): TrustedPeer? = try {
        val o = JSONObject(s)
        val key = Base64Codec.decode(o.getString("key"))
        if (key == null || key.size != PairingCrypto.KEY_BYTES) null
        else TrustedPeer(id, o.optString("name", "?"), key, o.optLong("at", 0L))
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val PEER = "peer."
        private const val OWN_ID = "own_id"
        const val FILE_BABY = "pairing_baby"
        const val FILE_PARENT = "pairing_parent"
    }
}
