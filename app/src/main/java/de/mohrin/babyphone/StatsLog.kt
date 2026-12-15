package de.mohrin.babyphone

import android.util.Log

/**
 * Machine-parsable status line, once per second per side, tag `BabyphoneStats`.
 * Format: space-separated `key=value` pairs, values never contain spaces. -1 = unknown.
 * Read with: `adb -s emulator-5556 logcat -s BabyphoneStats:I`
 */
object StatsLog {
    const val TAG = "BabyphoneStats"

    fun line(text: String) {
        Log.i(TAG, text)
    }
}
