package de.mohrin.babyphone.diag

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import de.mohrin.babyphone.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** One diagnostic event. [category] is a short upper-case word (CONN, LEVEL, ALARM, MIC, ...). */
data class DiagEntry(val wallMs: Long, val category: String, val text: String) {
    /** Entries read back from the file (previous run) have wallMs 0 and are already formatted. */
    fun format(): String = if (wallMs == 0L) text else "${formatTime(wallMs)} ${category.padEnd(6)} $text"

    companion object {
        fun formatTime(ms: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date(ms))
    }
}

/** Fixed-size ring buffer, oldest entries dropped first. Thread-safe. Pure (no Android). */
class DiagBuffer(private val capacity: Int) {
    private val items = ArrayDeque<DiagEntry>(capacity)

    @Synchronized
    fun add(e: DiagEntry) {
        if (items.size == capacity) items.removeFirst()
        items.addLast(e)
    }

    @Synchronized
    fun snapshot(): List<DiagEntry> = items.toList()

    @Synchronized
    fun size(): Int = items.size
}

/**
 * The app's diagnostic log (phase 2): connection events, supervision level changes, alarms,
 * reconnects, camera/microphone restarts and periodic status snapshots, with timestamps.
 * Never audio or video content, and nothing is sent anywhere: the log stays in the app's
 * private files until the user shares it (Diagnostics screen, ACTION_SEND).
 *
 * In memory: the last [MEMORY_ENTRIES] entries (shown on the Diagnostics screen). On disk:
 * `files/diag/diag.log`, rotated to `diag.1.log` at [MAX_FILE_BYTES] (so at most ~2x that).
 * Every entry is also written to logcat with tag `BabyphoneDiag`.
 */
object DiagLog {
    const val TAG = "BabyphoneDiag"
    private const val MEMORY_ENTRIES = 500
    private const val MAX_FILE_BYTES = 512 * 1024L
    const val MAX_ENTRY_CHARS = 1_000

    private val buffer = DiagBuffer(MEMORY_ENTRIES)
    private val _entries = MutableStateFlow<List<DiagEntry>>(emptyList())
    val entries: StateFlow<List<DiagEntry>> = _entries
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-writer").apply { isDaemon = true } }
    @Volatile private var dir: File? = null

    fun init(context: Context) {
        val d = File(context.applicationContext.filesDir, "diag")
        dir = d
        writer.execute {
            d.mkdirs()
            // Show the tail of the previous run as well (after a crash or kill this is the evidence).
            try {
                val f = File(d, "diag.log")
                if (f.exists()) {
                    val tail = f.readLines().takeLast(100)
                    if (tail.isNotEmpty()) {
                        tail.forEach { buffer.add(DiagEntry(0, "", it)) }
                        buffer.add(DiagEntry(System.currentTimeMillis(), "APP", "--- app process started ---"))
                        _entries.value = buffer.snapshot()
                    }
                }
            } catch (e: IOException) {
                Log.w(TAG, "reading previous log failed", e)
            }
        }
    }

    fun log(category: String, text: String) {
        // One entry = one line of bounded size, whatever a peer managed to put into the text.
        val clean = sanitize(text)
        val e = DiagEntry(System.currentTimeMillis(), category, clean)
        Log.i(TAG, "$category $clean")
        buffer.add(e)
        _entries.value = buffer.snapshot()
        val d = dir ?: return
        try {
            writer.execute { append(d, e) }
        } catch (_: Exception) {
        }
    }

    /** Control characters (CR, LF, ...) become spaces; at most [MAX_ENTRY_CHARS] characters. Pure. */
    fun sanitize(text: String): String {
        val cut = if (text.length > MAX_ENTRY_CHARS) text.substring(0, MAX_ENTRY_CHARS) + "..." else text
        return buildString(cut.length) {
            for (c in cut) append(if (c.isISOControl() || c == '\u2028' || c == '\u2029') ' ' else c)
        }
    }

    private fun append(d: File, e: DiagEntry) {
        try {
            val f = File(d, "diag.log")
            if (f.length() > MAX_FILE_BYTES) {
                val old = File(d, "diag.1.log")
                old.delete()
                f.renameTo(old)
            }
            FileWriter(File(d, "diag.log"), true).use { it.write(e.format() + "\n") }
        } catch (ex: IOException) {
            Log.w(TAG, "writing diagnostic log failed", ex)
        }
    }

    /**
     * Builds one text file (header + both log files) in the cache and returns a share intent
     * (ACTION_SEND, text/plain, via FileProvider). Blocking file I/O: call off the main thread.
     */
    fun buildShareIntent(context: Context, role: String): Intent? {
        val d = dir ?: return null
        return try {
            val out = File(File(context.cacheDir, "share").apply { mkdirs() }, "babyphone-diagnostics.txt")
            out.bufferedWriter().use { w ->
                w.write("Babyphone diagnostics\n")
                w.write("app ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), role $role\n")
                w.write("device ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
                w.write("created ${DiagEntry.formatTime(System.currentTimeMillis())}\n\n")
                for (name in listOf("diag.1.log", "diag.log")) {
                    val f = File(d, name)
                    if (f.exists()) f.bufferedReader().use { it.copyTo(w) }
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagfiles", out)
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Babyphone diagnostics")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            Log.w(TAG, "building share file failed", e)
            null
        }
    }
}
