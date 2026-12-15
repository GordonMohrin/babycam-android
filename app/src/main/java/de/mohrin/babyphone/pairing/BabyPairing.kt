package de.mohrin.babyphone.pairing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the baby screen shows about pairing. */
data class BabyPairingState(
    /** The code a new parent unit must type; null while pairing is blocked. */
    val code: String? = null,
    /** Too many wrong codes: no pairing until the user asks for a new code on this phone. */
    val blocked: Boolean = false,
    /** Wrong codes since the user last asked for a new code (or since the last pairing). */
    val wrongAttempts: Int = 0,
    /** Paired parent units, oldest first. */
    val parents: List<TrustedPeer> = emptyList(),
    /** Name of the parent unit paired last in this run (confirmation on the screen), null if none. */
    val justPaired: String? = null,
)

/**
 * The baby unit's pairing side: the current one-time code, the limit on wrong codes and the
 * paired parent units. Thread-safe (handshakes run on the connections' reader threads).
 *
 * - The code is new for every app start, after every successful pairing (one-time) and after
 *   [WRONG_PER_CODE] wrong attempts.
 * - After [WRONG_UNTIL_BLOCKED] wrong attempts pairing is blocked until the user taps "New code"
 *   on the baby unit. An attacker on the Wi-Fi thus gets 10 guesses out of 331,776 per user
 *   action. Paired parent units are not affected by the block.
 */
class BabyPairing(private val store: TrustStore, private val wallClock: () -> Long = System::currentTimeMillis) {
    private var code = PairingCode.generate()
    private var wrongForCode = 0
    private var wrongTotal = 0
    private var blocked = false
    private var justPaired: String? = null
    private val _state = MutableStateFlow(BabyPairingState())
    val state: StateFlow<BabyPairingState> = _state

    init {
        publish()
    }

    /** The valid code right now, null while blocked. */
    @Synchronized fun currentCode(): String? = if (blocked) null else code

    @Synchronized fun parentKey(id: String): ByteArray? = store.get(id)?.key

    /** A parent unit proved a wrong code. Returns true if pairing is now blocked. */
    @Synchronized fun onWrongCode(): Boolean {
        wrongForCode++
        wrongTotal++
        if (wrongTotal >= WRONG_UNTIL_BLOCKED) {
            blocked = true
        } else if (wrongForCode >= WRONG_PER_CODE) {
            code = PairingCode.generate()
            wrongForCode = 0
        }
        publish()
        return blocked
    }

    /** Pairing succeeded: keep the parent unit, the code is used up. */
    @Synchronized fun onPaired(id: String, name: String, key: ByteArray) {
        store.put(TrustedPeer(id, name, key, wallClock()))
        code = PairingCode.generate()
        wrongForCode = 0
        wrongTotal = 0
        justPaired = name
        publish()
    }

    /** "New code" on the baby unit: also lifts a block. */
    @Synchronized fun newCode() {
        code = PairingCode.generate()
        wrongForCode = 0
        wrongTotal = 0
        blocked = false
        justPaired = null
        publish()
    }

    @Synchronized fun remove(id: String) {
        store.remove(id)
        publish()
        notifyRemoved()
    }

    @Synchronized fun removeAll() {
        store.clear()
        justPaired = null
        publish()
        notifyRemoved()
    }

    private val removalListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    /** Called after a paired parent unit was removed (the running baby unit then drops its connection). */
    fun addRemovalListener(l: () -> Unit) { removalListeners += l }
    fun removeRemovalListener(l: () -> Unit) { removalListeners -= l }
    private fun notifyRemoved() = removalListeners.forEach { it() }

    /** The parent unit [id] is (still) paired. */
    fun isPaired(id: String): Boolean = parentKey(id) != null

    private fun publish() {
        _state.value = BabyPairingState(
            code = if (blocked) null else code, blocked = blocked, wrongAttempts = wrongTotal,
            parents = store.all(), justPaired = justPaired,
        )
    }

    companion object {
        const val WRONG_PER_CODE = 3
        const val WRONG_UNTIL_BLOCKED = 10

        @Volatile private var instance: BabyPairing? = null
        @Volatile private var ownId: String? = null

        fun get(context: Context): BabyPairing = instance ?: synchronized(this) {
            instance ?: BabyPairing(PrefsTrustStore(context, PrefsTrustStore.FILE_BABY)).also { instance = it }
        }

        /** This phone's id as a baby unit. */
        fun ownId(context: Context): String = ownId ?: synchronized(this) {
            ownId ?: PrefsTrustStore(context, PrefsTrustStore.FILE_BABY).ownId().also { ownId = it }
        }
    }
}
