package io.github.d3tal.luxin.dialogskip.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.d3tal.luxin.dialogskip.MainActivity
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Timer-driven autoclicker AccessibilityService for Genshin Impact dialogue skip.
 *
 * Unlike event-only accessibility services (which receive zero events from Unity's SurfaceView),
 * this service runs a dedicated coroutine ticker at the configured interval (default 100 ms)
 * whenever enabled, using real physical screen dimensions in the current display orientation.
 */
class DialogSkipAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "A11Y"
        private const val PENDING_WATCHDOG_MS = 600L

        @Volatile
        var instance: DialogSkipAccessibilityService? = null
            private set

        @Volatile
        var lastForegroundPackage: String? = null
            private set

        val lastClickAtMs = AtomicLong(0L)
        val enabled = AtomicBoolean(false)

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        private val _loopRunning = MutableStateFlow(false)
        val loopRunning: StateFlow<Boolean> = _loopRunning.asStateFlow()

        private val _pauseReason = MutableStateFlow<String?>(null)
        val pauseReason: StateFlow<String?> = _pauseReason.asStateFlow()

        val GENSHIN_PACKAGES = setOf(
            "com.miHoYo.GenshinImpact",
            "com.miHoYo.Yuanshen",
            "com.miHoYo.GenshinImpact.bilibili",
            "com.HoYoverse.GenshinImpact",
            "com.miHoYo.cloudgames.ys",
            "com.hoyoverse.cloudgames.GenshinImpact",
        )

        fun isConnected(): Boolean = instance != null

        /** Texts that look like player choice / leave options (RU + EN). */
        private val CHOICE_HINTS = listOf(
            "мне нужно идти", "у меня сейчас нет времени", "нет времени",
            "до свидания", "пока", "оставить", "отказаться",
            "i need to go", "i must go", "no time", "goodbye", "leave",
            "насчёт", "что ты", "я тоже", "ого,",
        )

        /** Explicit continue / confirm labels. */
        private val CONTINUE_LABELS = listOf(
            "продолжить", "пропустить", "далее", "continue", "skip", "next",
        )

        /**
         * Computes effective Y percent for a probe step.
         * At default (72%, 64%), alternating +2% (66%) and -2% (62%) hits the bottom choice pill
         * for both 1-line (~63..69%) and 4-line (~57..63%) Genshin dialogues without hitting choice #2.
         */
        internal fun resolveProbeY(baseY: Float, useMultiPointProbe: Boolean, probeIndex: Int): Float {
            val clampedBase = baseY.coerceIn(ModulePrefs.MIN_COORD_PERCENT, ModulePrefs.MAX_COORD_PERCENT)
            if (!useMultiPointProbe) return clampedBase
            val offsets = floatArrayOf(0.02f, -0.02f)
            val delta = offsets[Math.floorMod(probeIndex, offsets.size)]
            return (clampedBase + delta).coerceIn(ModulePrefs.MIN_COORD_PERCENT, ModulePrefs.MAX_COORD_PERCENT)
        }

        /**
         * Computes safe gesture stroke duration that always finishes well before the next tick.
         */
        internal fun resolveStrokeDurationMs(requestedStrokeMs: Int, intervalMs: Int): Long {
            val safeInterval = intervalMs.coerceIn(ModulePrefs.MIN_CLICK_DELAY_MS, ModulePrefs.MAX_CLICK_DELAY_MS)
            val maxStroke = (safeInterval - 15).coerceAtLeast(ModulePrefs.MIN_GESTURE_DURATION_MS)
            return requestedStrokeMs
                .coerceIn(ModulePrefs.MIN_GESTURE_DURATION_MS, ModulePrefs.MAX_GESTURE_DURATION_MS)
                .coerceAtMost(maxStroke)
                .toLong()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: ModulePrefs

    @Volatile
    private var settings: ModulePrefs.Settings = ModulePrefs.defaultSettings()

    private var clickLoopJob: Job? = null
    private val pendingClick = AtomicBoolean(false)
    private var pendingSinceMs = 0L
    private var probeIndex = 0
    private var sessionCompletedCount = 0L
    private var lastLoggedRotation = -1

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        prefs = ModulePrefs(applicationContext)

        val caps = serviceInfo?.capabilities ?: 0
        val canGestures = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        lastLoggedRotation = screen.rotation
        DiagnosticLogStore.log(
            TAG,
            "onServiceConnected SDK=${Build.VERSION.SDK_INT} canPerformGestures=$canGestures " +
                "(caps=0x${caps.toString(16)}) screen=${screen.summary()}",
        )
        if (!canGestures) {
            DiagnosticLogStore.error(
                TAG,
                "CAPABILITY_CAN_PERFORM_GESTURES is FALSE — clicks will fail! Re-enable AccessibilityService.",
            )
        }

        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                val prev = settings
                settings = s
                enabled.set(s.enabled)
                if (prev != s) {
                    DiagnosticLogStore.log(
                        "PREFS",
                        "enabled=${s.enabled} interval=${s.clickDelayMs}ms stroke=${s.gestureDurationMs}ms " +
                            "pos=(${(s.coordXPercent * 100).toInt()}%,${(s.coordYPercent * 100).toInt()}%) " +
                            "probe=${s.useMultiPointProbe} text=${s.useTextDetect} genshinOnly=${s.onlyInGenshin}",
                    )
                }
                if (s.enabled) {
                    startClickLoopIfNeeded()
                } else {
                    stopClickLoop("settings.enabled=false")
                }
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticLogStore.warn(TAG, "onUnbind called — service disconnecting")
        stopClickLoop("onUnbind")
        _connected.value = false
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        DiagnosticLogStore.warn(TAG, "onDestroy called")
        stopClickLoop("onDestroy")
        _connected.value = false
        _pauseReason.value = null
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onInterrupt() {
        DiagnosticLogStore.warn(TAG, "onInterrupt")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
            if (pkg != packageName && pkg != "com.android.systemui" && pkg != lastForegroundPackage) {
                val screen = ScreenMetricsHelper.getScreenMetrics(this)
                lastForegroundPackage = pkg
                DiagnosticLogStore.log(
                    TAG,
                    "Foreground app: $pkg (${event.className ?: "?"}) screen=${screen.summary()}",
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Timer-driven autoclick loop
    // ------------------------------------------------------------------

    private fun startClickLoopIfNeeded() {
        if (!enabled.get()) return
        if (clickLoopJob?.isActive == true) return

        sessionCompletedCount = 0L
        probeIndex = 0
        _loopRunning.value = true
        val initial = settings
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val (tapX, tapY) = screen.toTapPoint(initial.coordXPercent, initial.coordYPercent)
        DiagnosticLogStore.log(
            "LOOP",
            "Started: interval=${initial.clickDelayMs}ms stroke=${initial.gestureDurationMs}ms " +
                "target=(${tapX.toInt()},${tapY.toInt()}) screen=${screen.summary()}",
        )

        clickLoopJob = scope.launch {
            var lastPause: String? = null
            try {
                while (isActive && enabled.get()) {
                    val current = settings
                    val intervalMs = current.clickDelayMs
                        .coerceIn(ModulePrefs.MIN_CLICK_DELAY_MS, ModulePrefs.MAX_CLICK_DELAY_MS)
                        .toLong()

                    val reason = computePauseReason(current)
                    if (reason != null) {
                        if (reason != lastPause) {
                            DiagnosticLogStore.log("LOOP", "Paused: $reason")
                            lastPause = reason
                            _pauseReason.value = reason
                        }
                        delay(120L)
                        continue
                    }
                    if (lastPause != null) {
                        DiagnosticLogStore.log("LOOP", "Resumed (was paused: $lastPause)")
                        lastPause = null
                        _pauseReason.value = null
                    }

                    val tickStart = SystemClock.elapsedRealtime()
                    performAutoTick(current)
                    val elapsed = SystemClock.elapsedRealtime() - tickStart
                    val waitMs = (intervalMs - elapsed).coerceAtLeast(10L)
                    delay(waitMs)
                }
            } finally {
                _loopRunning.value = false
                _pauseReason.value = null
                DiagnosticLogStore.log("LOOP", "Stopped (session completed=$sessionCompletedCount)")
            }
        }
    }

    private fun stopClickLoop(reason: String) {
        val job = clickLoopJob
        clickLoopJob = null
        if (job != null) {
            DiagnosticLogStore.log("LOOP", "Stopping loop: $reason")
            job.cancel()
        }
        _loopRunning.value = false
        _pauseReason.value = null
    }

    private fun computePauseReason(current: ModulePrefs.Settings): String? {
        if (OverlayService.isSettingsPanelOpen.get()) return "overlay_settings_open"
        if (OverlayService.isTargetEditMode.get()) return "target_edit_mode"
        if (MainActivity.isForeground.get()) return "main_activity_foreground"
        if (!current.useCoordFallback && !current.useTextDetect) return "no_click_mode_enabled"
        if (current.onlyInGenshin && !isGenshinForeground()) {
            return "waiting_for_genshin(fg=${resolveForegroundPackage() ?: "unknown"})"
        }
        return null
    }

    private fun resolveForegroundPackage(): String? {
        val rootPkg = runCatching {
            val root = rootInActiveWindow ?: return@runCatching null
            try {
                root.packageName?.toString()
            } finally {
                root.recycle()
            }
        }.getOrNull()
        if (!rootPkg.isNullOrBlank() && rootPkg != packageName && rootPkg != "com.android.systemui") {
            lastForegroundPackage = rootPkg
        }
        return lastForegroundPackage
    }

    private fun isGenshinForeground(): Boolean {
        val pkg = resolveForegroundPackage() ?: return false
        return pkg in GENSHIN_PACKAGES || pkg.contains("genshin", ignoreCase = true) || pkg.contains("yuanshen", ignoreCase = true)
    }

    private fun performAutoTick(current: ModulePrefs.Settings) {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (pendingClick.get()) {
            val stuckMs = nowElapsed - pendingSinceMs
            if (stuckMs > PENDING_WATCHDOG_MS) {
                DiagnosticLogStore.warn("CLICK", "Watchdog reset stuck pendingClick after ${stuckMs}ms")
                pendingClick.set(false)
            } else {
                DiagnosticLogStore.recordSkipped()
                return
            }
        }

        // Optional accessibility text detection (off by default because Genshin is Unity SurfaceView)
        if (current.useTextDetect) {
            if (tryClickAccessibilityTextNode(current)) {
                return
            }
        }

        if (!current.useCoordFallback) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        if (screen.rotation != lastLoggedRotation) {
            lastLoggedRotation = screen.rotation
            DiagnosticLogStore.log("SCREEN", "Orientation changed -> ${screen.summary()}")
        }

        val effectiveY = resolveProbeY(current.coordYPercent, current.useMultiPointProbe, probeIndex++)
        val (x, y) = screen.toTapPoint(current.coordXPercent, effectiveY)
        val strokeMs = resolveStrokeDurationMs(current.gestureDurationMs, current.clickDelayMs)
        dispatchTapGesture(
            x = x,
            y = y,
            strokeMs = strokeMs,
            screenSummary = screen.summary(),
            reason = "auto",
            onResult = null,
        )
    }

    /**
     * Fires a single immediate gesture tap for diagnostics/testing.
     * If [explicitX] and [explicitY] are provided, taps there; otherwise taps configured coordinates.
     */
    fun forceTestClick(
        explicitX: Float? = null,
        explicitY: Float? = null,
        onResult: ((ok: Boolean, message: String) -> Unit)? = null,
    ) {
        scope.launch {
            val screen = ScreenMetricsHelper.getScreenMetrics(this@DialogSkipAccessibilityService)
            val current = settings
            val (x, y) = if (explicitX != null && explicitY != null) {
                explicitX.coerceIn(1f, (screen.width - 1).coerceAtLeast(1).toFloat()) to
                    explicitY.coerceIn(1f, (screen.height - 1).coerceAtLeast(1).toFloat())
            } else {
                screen.toTapPoint(current.coordXPercent, current.coordYPercent)
            }
            val strokeMs = resolveStrokeDurationMs(current.gestureDurationMs, current.clickDelayMs)
            DiagnosticLogStore.log(
                "TEST",
                "Test tap requested at (${x.toInt()},${y.toInt()}) stroke=${strokeMs}ms screen=${screen.summary()}",
            )
            // Clear stale pending flag before manual test click
            pendingClick.set(false)
            dispatchTapGesture(
                x = x,
                y = y,
                strokeMs = strokeMs,
                screenSummary = screen.summary(),
                reason = "test",
                onResult = onResult,
            )
        }
    }

    // ------------------------------------------------------------------
    // Gesture dispatch
    // ------------------------------------------------------------------

    private fun dispatchTapGesture(
        x: Float,
        y: Float,
        strokeMs: Long,
        screenSummary: String,
        reason: String,
        onResult: ((ok: Boolean, message: String) -> Unit)?,
    ) {
        if (!x.isFinite() || !y.isFinite()) {
            val msg = "Invalid tap coordinates ($x, $y)"
            DiagnosticLogStore.recordFailed(msg)
            DiagnosticLogStore.error("CLICK", msg)
            onResult?.invoke(false, msg)
            return
        }

        val caps = serviceInfo?.capabilities ?: 0
        if ((caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) == 0) {
            val msg = "Missing CAPABILITY_CAN_PERFORM_GESTURES (caps=0x${caps.toString(16)})"
            DiagnosticLogStore.recordFailed(msg)
            DiagnosticLogStore.error("CLICK", msg)
            onResult?.invoke(false, msg)
            return
        }

        pendingClick.set(true)
        pendingSinceMs = SystemClock.elapsedRealtime()
        val dispatchStart = pendingSinceMs

        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, strokeMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val accepted = try {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        pendingClick.set(false)
                        val dur = SystemClock.elapsedRealtime() - dispatchStart
                        val now = System.currentTimeMillis()
                        lastClickAtMs.set(now)
                        sessionCompletedCount++
                        DiagnosticLogStore.recordCompleted(x, y, now)

                        val shouldLog = reason != "auto" || sessionCompletedCount <= 15L || sessionCompletedCount % 25L == 0L
                        if (shouldLog) {
                            DiagnosticLogStore.log(
                                "CLICK",
                                "[$reason] #$sessionCompletedCount OK (${x.toInt()},${y.toInt()}) ${dur}ms screen=$screenSummary",
                            )
                        }
                        onResult?.invoke(true, "Клик выполнен (${x.toInt()}, ${y.toInt()}) за ${dur}мс")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        pendingClick.set(false)
                        val dur = SystemClock.elapsedRealtime() - dispatchStart
                        val msg = "[$reason] CANCELLED (${x.toInt()},${y.toInt()}) after ${dur}ms stroke=${strokeMs}ms"
                        DiagnosticLogStore.recordCancelled(msg)
                        DiagnosticLogStore.warn("CLICK", msg)
                        onResult?.invoke(false, "Жест отменён системой (${dur}мс)")
                    }
                },
                null,
            )
        } catch (t: Throwable) {
            pendingClick.set(false)
            val msg = "[$reason] dispatchGesture threw ${t.javaClass.simpleName}: ${t.message}"
            DiagnosticLogStore.recordFailed(msg)
            DiagnosticLogStore.error("CLICK", msg)
            onResult?.invoke(false, msg)
            return
        }

        if (accepted) {
            DiagnosticLogStore.recordDispatched()
        } else {
            pendingClick.set(false)
            val msg = "[$reason] dispatchGesture returned FALSE at (${x.toInt()},${y.toInt()}) screen=$screenSummary fg=${lastForegroundPackage ?: "?"}"
            DiagnosticLogStore.recordFailed(msg)
            DiagnosticLogStore.error("CLICK", msg)
            onResult?.invoke(false, "dispatchGesture вернул false")
        }
    }

    // ------------------------------------------------------------------
    // Optional Accessibility tree search (properly recycles all nodes)
    // ------------------------------------------------------------------

    private fun tryClickAccessibilityTextNode(current: ModulePrefs.Settings): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        val rootPkg = root.packageName?.toString()
        if (rootPkg == packageName || rootPkg == "com.android.systemui") {
            root.recycle()
            return false
        }

        val allNodes = ArrayList<AccessibilityNodeInfo>(32)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        allNodes.add(root)

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val minChoiceX = screen.width * 0.55f
        val choices = mutableListOf<Pair<Rect, String>>()
        var labeledContinueRect: Pair<Rect, String>? = null

        try {
            while (queue.isNotEmpty() && allNodes.size < 120) {
                val node = queue.removeFirst()
                val text = (node.text?.toString() ?: "").trim()
                val desc = (node.contentDescription?.toString() ?: "").trim()
                if (text.isNotEmpty() || desc.isNotEmpty()) {
                    val combined = "$text $desc".lowercase()
                    val rect = Rect()
                    node.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        val onRight = rect.centerX() >= minChoiceX
                        val looksChoice = CHOICE_HINTS.any { combined.contains(it) } ||
                            (onRight && text.length in 3..80 && node.isClickable)
                        if (looksChoice && onRight) {
                            choices.add(rect to (text.ifEmpty { desc }))
                        } else if (labeledContinueRect == null && combined.length < 40 && CONTINUE_LABELS.any { combined.contains(it) }) {
                            labeledContinueRect = rect to (text.ifEmpty { desc })
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    allNodes.add(child)
                    queue.add(child)
                }
            }
        } finally {
            for (n in allNodes) {
                runCatching { n.recycle() }
            }
        }

        val strokeMs = resolveStrokeDurationMs(current.gestureDurationMs, current.clickDelayMs)
        if (choices.isNotEmpty()) {
            choices.sortBy { it.first.top }
            val picked = when (current.choiceMode) {
                ModulePrefs.ChoiceMode.IGNORE -> return true
                ModulePrefs.ChoiceMode.PICK_LAST -> choices.last()
                ModulePrefs.ChoiceMode.PICK_FIRST -> choices.first()
            }
            dispatchTapGesture(
                x = picked.first.centerX().toFloat(),
                y = picked.first.centerY().toFloat(),
                strokeMs = strokeMs,
                screenSummary = screen.summary(),
                reason = "a11y-choice(${picked.second.take(20)})",
                onResult = null,
            )
            return true
        }

        labeledContinueRect?.let { (rect, label) ->
            dispatchTapGesture(
                x = rect.centerX().toFloat(),
                y = rect.centerY().toFloat(),
                strokeMs = strokeMs,
                screenSummary = screen.summary(),
                reason = "a11y-label(${label.take(20)})",
                onResult = null,
            )
            return true
        }

        return false
    }
}
