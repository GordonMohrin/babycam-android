package de.mohrin.babyphone.pairing

import java.security.SecureRandom

/**
 * The one-time pairing code: 4 letters, shown on the baby unit, typed on the parent unit once.
 * Letters only, upper case; I and O are left out (they look like 1 and 0), so a code has
 * 24^4 = 331,776 possible values. The baby limits wrong attempts ([BabyPairing]), so guessing
 * over the network does not work.
 */
object PairingCode {
    const val LENGTH = 4
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ"

    private val random = SecureRandom()

    fun generate(): String = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })

    /**
     * What the user typed, as a code: spaces and dashes removed, upper case. Null unless that
     * leaves exactly 4 letters of [ALPHABET]. "i"/"o" typed by mistake are not mapped to
     * anything: the code shown never contains them.
     */
    fun normalize(input: String): String? {
        val s = input.filterNot { it.isWhitespace() || it == '-' }.uppercase()
        return s.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** Input filter for the text field: letters only, upper case, at most 4. */
    fun filterInput(input: String): String =
        input.filter { it.isLetter() }.uppercase().filter { it in 'A'..'Z' }.take(LENGTH)
}
