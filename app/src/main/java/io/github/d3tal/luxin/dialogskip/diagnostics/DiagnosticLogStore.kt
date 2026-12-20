package io.github.d3tal.luxin.dialogskip.diagnostics

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ClickStats(
    val dispatched: Long = 0L,
    val completed: Long = 0L,
    val cancelled: Long = 0L,
    val failed: Long = 0L,
    val skipped: Long = 0L,
    val lastClickAtMs: Long = 0L,
    val lastClickX: Float = 0f,
    val lastClickY: Float = 0f,
    val lastError: String? = null,
)

/**
 * Thread-safe in-memory ring buffer and click counter store for live UI & file log export.
 */
object DiagnosticLogStore {

    private const val MAX_LINES = 1000
    private const val LOGCAT_TAG = "LuxinDialogSkip"

    private val lock = Any()
    private val buffer = ArrayDeque<String>(MAX_LINES)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    private val _stats = MutableStateFlow(ClickStats())
    val stats: StateFlow<ClickStats> = _stats.asStateFlow()

    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun log(tag: String, message: String, level: Int = Log.INFO) {
        val ts = timeFormat.get()?.format(Date()).orEmpty()
        val levelMark = when (level) {
            Log.ERROR -> "E"
            Log.WARN -> "W"
            Log.DEBUG -> "D"
            else -> "I"
        }
        val formatted = "$ts $levelMark/$tag: $message"
        when (level) {
            Log.ERROR -> Log.e(LOGCAT_TAG, "[$tag] $message")
            Log.WARN -> Log.w(LOGCAT_TAG, "[$tag] $message")
            Log.DEBUG -> Log.d(LOGCAT_TAG, "[$tag] $message")
            else -> Log.i(LOGCAT_TAG, "[$tag] $message")
        }
        synchronized(lock) {
            if (buffer.size >= MAX_LINES) {
                buffer.removeFirst()
            }
            buffer.addLast(formatted)
            _lines.value = buffer.toList()
        }
    }

    fun warn(tag: String, message: String) = log(tag, message, Log.WARN)

    fun error(tag: String, message: String) {
        log(tag, message, Log.ERROR)
        updateStats { it.copy(lastError = message) }
    }

    fun recordDispatched() {
        updateStats { it.copy(dispatched = it.dispatched + 1) }
    }

    fun recordCompleted(x: Float, y: Float, atMs: Long) {
        updateStats {
            it.copy(
                completed = it.completed + 1,
                lastClickAtMs = atMs,
                lastClickX = x,
                lastClickY = y,
            )
        }
    }

    fun recordCancelled(reason: String? = null) {
        updateStats {
            it.copy(
                cancelled = it.cancelled + 1,
                lastError = reason ?: it.lastError,
            )
        }
    }

    fun recordFailed(reason: String) {
        updateStats {
            it.copy(
                failed = it.failed + 1,
                lastError = reason,
            )
        }
    }

    fun recordSkipped() {
        updateStats { it.copy(skipped = it.skipped + 1) }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _lines.value = emptyList()
            _stats.value = ClickStats()
        }
        log("LOG", "Logs and counters cleared")
    }

    fun fullEventsText(): String = synchronized(lock) {
        buffer.joinToString("\n")
    }

    private inline fun updateStats(transform: (ClickStats) -> ClickStats) {
        synchronized(lock) {
            _stats.value = transform(_stats.value)
        }
    }
}
