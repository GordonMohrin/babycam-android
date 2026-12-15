package de.mohrin.babyphone.pairing

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Why the parent unit asks the user for the pairing code (or why it cannot pair). */
enum class PairingPrompt {
    NONE,
    /** Not paired with this baby unit yet (or the baby unit removed the pairing): type the code. */
    CODE_NEEDED,
    /** The code was wrong; a new try. */
    WRONG_CODE,
    /** Too many wrong codes: tap "New code" on the baby unit first. */
    BLOCKED,
    /** The baby unit could not prove it is the paired one. */
    NOT_VERIFIED,
}

/** The parent unit's paired baby units (process-wide) and this phone's id as a parent unit. */
object ParentPairing {
    @Volatile private var store: PrefsTrustStore? = null
    @Volatile private var id: String? = null
    private val _paired = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of the paired baby units (for the "paired" mark in the list of discovered units). */
    val paired: StateFlow<Set<String>> = _paired

    fun store(context: Context): TrustStore = store ?: synchronized(this) {
        store ?: PrefsTrustStore(context, PrefsTrustStore.FILE_PARENT).also {
            store = it
            _paired.value = it.all().map { p -> p.id }.toSet()
        }
    }

    fun ownId(context: Context): String = id ?: synchronized(this) {
        id ?: (store(context) as PrefsTrustStore).ownId().also { id = it }
    }

    /** Call after the store changed (pairing done, removed). */
    fun refresh(context: Context) {
        _paired.value = store(context).all().map { it.id }.toSet()
    }

    fun forgetAll(context: Context) {
        store(context).clear()
        refresh(context)
    }
}
