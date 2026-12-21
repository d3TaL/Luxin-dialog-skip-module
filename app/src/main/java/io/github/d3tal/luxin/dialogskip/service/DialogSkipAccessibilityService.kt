package io.github.d3tal.luxin.dialogskip.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import io.github.d3tal.luxin.dialogskip.MainActivity
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.macro.MacroGesturePlanner
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroProgress
import io.github.d3tal.luxin.dialogskip.macro.MacroStep
import io.github.d3tal.luxin.dialogskip.macro.MacroStore
import io.github.d3tal.luxin.dialogskip.macro.ScreenSector
import io.github.d3tal.luxin.dialogskip.macro.SectorStore
import io.github.d3tal.luxin.dialogskip.macro.SectorVisualStyle
import io.github.d3tal.luxin.dialogskip.macro.StepType
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.vision.DialogueHudDetector
import io.github.d3tal.luxin.dialogskip.vision.ScreenSectorDetector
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Timer-driven autoclicker AccessibilityService with automatic Genshin dialogue HUD detection.
 *
 * Modes:
 * - Auto-detect (`autoDetectDialogue = true`): watches top-left dialogue HUD via API 30+
 *   `takeScreenshot()`. Automatically starts 100ms clicking when Play (▶) / dialogue HUD appears
 *   and automatically stops clicking when the dialogue ends.
 * - Manual (`autoDetectDialogue = false`): clicks continuously at the configured interval while ON.
 */
class DialogSkipAccessibilityService : AccessibilityService() {

    enum class EngineState {
        OFF,
        WATCHING,
        AUTO_CLICKING,
        MANUAL_CLICKING,
        MACRO_RUNNING,
    }

    companion object {
        private const val TAG = "A11Y"
        private const val PENDING_WATCHDOG_MS = 600L
        private const val AUTO_STOP_CONSECUTIVE_MISSES = 2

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

        private val _canTakeScreenshot = MutableStateFlow(false)
        val canTakeScreenshot: StateFlow<Boolean> = _canTakeScreenshot.asStateFlow()

        private val _loopRunning = MutableStateFlow(false)
        val loopRunning: StateFlow<Boolean> = _loopRunning.asStateFlow()

        private val _dialogueDetected = MutableStateFlow(false)
        val dialogueDetected: StateFlow<Boolean> = _dialogueDetected.asStateFlow()

        private val _matchSource = MutableStateFlow(DialogueHudDetector.MatchSource.NONE)
        val matchSource: StateFlow<DialogueHudDetector.MatchSource> = _matchSource.asStateFlow()

        private val _autoTapTarget = MutableStateFlow<DialogueHudDetector.AutoTapTarget?>(null)
        val autoTapTarget: StateFlow<DialogueHudDetector.AutoTapTarget?> = _autoTapTarget.asStateFlow()

        private val _engineState = MutableStateFlow(EngineState.OFF)
        val engineState: StateFlow<EngineState> = _engineState.asStateFlow()

        private val _macroProgress = MutableStateFlow<MacroProgress?>(null)
        val macroProgress: StateFlow<MacroProgress?> = _macroProgress.asStateFlow()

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

        private val CHOICE_HINTS = listOf(
            "мне нужно идти", "у меня сейчас нет времени", "нет времени",
            "до свидания", "пока", "оставить", "отказаться",
            "i need to go", "i must go", "no time", "goodbye", "leave",
            "насчёт", "что ты", "я тоже", "ого,",
        )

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
    private val visionExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DialogSkipVision").apply { isDaemon = true }
    }
    private lateinit var prefs: ModulePrefs

    @Volatile
    private var settings: ModulePrefs.Settings = ModulePrefs.defaultSettings()

    private var clickLoopJob: Job? = null
    private var watcherJob: Job? = null
    private var macroJob: Job? = null
    private val pendingClick = AtomicBoolean(false)
    private var pendingSinceMs = 0L
    private var probeIndex = 0
    private var sessionCompletedCount = 0L
    private var lastLoggedRotation = -1
    private var screenshotPollIntervalMs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) 450L else 1050L
    private var loggedFirstScreenshotSize = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        prefs = ModulePrefs(applicationContext)
        SectorStore.ensureLoaded(applicationContext)
        MacroStore.ensureLoaded(applicationContext)

        val caps = serviceInfo?.capabilities ?: 0
        val canGestures = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        val canShot = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
        _canTakeScreenshot.value = canShot

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        lastLoggedRotation = screen.rotation
        DiagnosticLogStore.log(
            TAG,
            "onServiceConnected SDK=${Build.VERSION.SDK_INT} canGestures=$canGestures " +
                "canScreenshot=$canShot (caps=0x${caps.toString(16)}) screen=${screen.summary()}",
        )
        if (!canGestures) {
            DiagnosticLogStore.error(
                TAG,
                "CAPABILITY_CAN_PERFORM_GESTURES is FALSE — clicks will fail! Re-enable AccessibilityService.",
            )
        }
        if (!canShot) {
            DiagnosticLogStore.warn(
                TAG,
                "CAPABILITY_CAN_TAKE_SCREENSHOT is FALSE — toggle AccessibilityService off/on once to enable auto-detect.",
            )
        }

        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                val prev = settings
                settings = s
                enabled.set(s.enabled)
                refreshScreenshotCapability()
                if (prev != s) {
                    DiagnosticLogStore.log(
                        "PREFS",
                        "enabled=${s.enabled} autoDetect=${s.autoDetectDialogue} autoAdapt=${s.autoAdaptTapPoint} " +
                            "interval=${s.clickDelayMs}ms stroke=${s.gestureDurationMs}ms " +
                            "pos=(${(s.coordXPercent * 100).toInt()}%,${(s.coordYPercent * 100).toInt()}%) " +
                            "probe=${s.useMultiPointProbe} choice=${s.choiceMode} genshinOnly=${s.onlyInGenshin}",
                    )
                }
                reconcileEngineState(s)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DiagnosticLogStore.warn(TAG, "onUnbind called — service disconnecting")
        stopAllLoops("onUnbind")
        _connected.value = false
        _canTakeScreenshot.value = false
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        DiagnosticLogStore.warn(TAG, "onDestroy called")
        stopAllLoops("onDestroy")
        _connected.value = false
        _canTakeScreenshot.value = false
        _pauseReason.value = null
        instance = null
        scope.cancel()
        visionExecutor.shutdownNow()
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
    // Engine state reconciliation (Manual vs Auto-detect)
    // ------------------------------------------------------------------

    private fun refreshScreenshotCapability(): Boolean {
        val caps = serviceInfo?.capabilities ?: 0
        val canShot = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
        _canTakeScreenshot.value = canShot
        return canShot
    }

    private fun reconcileEngineState(s: ModulePrefs.Settings) {
        if (!s.enabled) {
            stopDialogueWatcher("settings.enabled=false")
            stopClickLoop("settings.enabled=false")
            _dialogueDetected.value = false
            _matchSource.value = DialogueHudDetector.MatchSource.NONE
            _autoTapTarget.value = null
            if (macroJob?.isActive != true) {
                _engineState.value = EngineState.OFF
            }
            return
        }
        // Enabling Auto or Manual mode stops any running preset
        stopMacro("switched_to_autoclick")
        if (s.autoDetectDialogue) {
            startDialogueWatcherIfNeeded()
        } else {
            stopDialogueWatcher("manual_mode")
            _dialogueDetected.value = false
            _matchSource.value = DialogueHudDetector.MatchSource.NONE
            _autoTapTarget.value = null
            _engineState.value = EngineState.MANUAL_CLICKING
            startClickLoopIfNeeded()
        }
    }

    private fun stopAllLoops(reason: String) {
        stopMacro(reason)
        stopDialogueWatcher(reason)
        stopClickLoop(reason)
        _dialogueDetected.value = false
        _matchSource.value = DialogueHudDetector.MatchSource.NONE
        _autoTapTarget.value = null
        _engineState.value = EngineState.OFF
    }

    // ------------------------------------------------------------------
    // Preset / Macro sequence runner (TAP, HOLD, SWIPE, SWIPE+HOLD, WAIT)
    // ------------------------------------------------------------------

    fun startMacro(preset: MacroPreset, startStepIndex: Int = 0) {
        if (preset.steps.isEmpty()) {
            DiagnosticLogStore.warn("MACRO", "Cannot start empty preset '${preset.name}'")
            return
        }
        val safeStart = startStepIndex.coerceIn(0, preset.steps.lastIndex)
        val caps = serviceInfo?.capabilities ?: 0
        if ((caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) == 0) {
            DiagnosticLogStore.error("MACRO", "Missing CAPABILITY_CAN_PERFORM_GESTURES for preset '${preset.name}'")
            return
        }

        // Stop auto/manual modes cleanly before starting preset
        stopMacro("restart")
        stopDialogueWatcher("macro_started")
        stopClickLoop("macro_started")
        _dialogueDetected.value = false
        _matchSource.value = DialogueHudDetector.MatchSource.NONE
        _autoTapTarget.value = null
        if (enabled.getAndSet(false)) {
            scope.launch { prefs.setEnabled(false) }
        }

        _engineState.value = EngineState.MACRO_RUNNING
        DiagnosticLogStore.log(
            "MACRO",
            "Start preset '${preset.name}' from step ${safeStart + 1}/${preset.steps.size} (runs=${if (preset.repeatRuns == 0) "inf" else preset.repeatRuns})",
        )

        macroJob = scope.launch {
            try {
                // Short grace pause so overlay dialog finishes closing before first tap
                delay(280L)
                var runIdx = 0
                while (isActive && (preset.repeatRuns == 0 || runIdx < preset.repeatRuns)) {
                    runIdx++
                    val firstIdx = if (runIdx == 1) safeStart else 0
                    for (index in firstIdx until preset.steps.size) {
                        val step = preset.steps[index]
                        if (!isActive) break
                        // Pause safely if user opens our settings UI mid-macro
                        var pausedForUi = false
                        while (isActive && (OverlayService.isSettingsPanelOpen.get() || OverlayService.isTargetEditMode.get() || MainActivity.isForeground.get())) {
                            pausedForUi = true
                            delay(150L)
                        }
                        if (!isActive) break
                        if (pausedForUi) {
                            // Let target app regain window focus after settings/app hides
                            delay(350L)
                            if (!isActive) break
                        }

                        _macroProgress.value = MacroProgress(
                            presetId = preset.id,
                            presetName = preset.name,
                            stepIndex = index + 1,
                            totalSteps = preset.steps.size,
                            stepLabel = step.label.ifBlank { step.type.name },
                            runIndex = runIdx,
                            totalRuns = preset.repeatRuns,
                        )
                        executeMacroStep(step, index + 1, preset.steps.size, applyTrailingDelay = true)
                    }
                }
                DiagnosticLogStore.log("MACRO", "Preset '${preset.name}' completed cleanly")
            } finally {
                _macroProgress.value = null
                if (_engineState.value == EngineState.MACRO_RUNNING) {
                    _engineState.value = EngineState.OFF
                }
                DiagnosticLogStore.log("MACRO", "Preset '${preset.name}' stopped")
            }
        }
    }

    /**
     * Executes ONLY a single step right now in the live game (without waiting for its trailing
     * delayAfterMs) so the user can test and calibrate individual taps, zooms, or joystick walks.
     */
    fun testSingleStep(preset: MacroPreset, stepIndex: Int, onFinished: () -> Unit = {}) {
        val step = preset.steps.getOrNull(stepIndex) ?: return
        val caps = serviceInfo?.capabilities ?: 0
        if ((caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) == 0) {
            DiagnosticLogStore.error("MACRO", "Missing CAPABILITY_CAN_PERFORM_GESTURES for step test")
            onFinished()
            return
        }

        stopMacro("single_step_test")
        stopDialogueWatcher("single_step_test")
        stopClickLoop("single_step_test")
        _dialogueDetected.value = false
        _matchSource.value = DialogueHudDetector.MatchSource.NONE
        _autoTapTarget.value = null
        if (enabled.getAndSet(false)) {
            scope.launch { prefs.setEnabled(false) }
        }

        _engineState.value = EngineState.MACRO_RUNNING
        DiagnosticLogStore.log("MACRO", "Test single step ${stepIndex + 1}/${preset.steps.size}: ${step.label}")

        macroJob = scope.launch {
            try {
                delay(280L)
                _macroProgress.value = MacroProgress(
                    presetId = preset.id,
                    presetName = preset.name,
                    stepIndex = stepIndex + 1,
                    totalSteps = preset.steps.size,
                    stepLabel = step.label.ifBlank { step.type.name },
                    runIndex = 1,
                    totalRuns = 1,
                )
                executeMacroStep(step, stepIndex + 1, preset.steps.size, applyTrailingDelay = false)
            } finally {
                _macroProgress.value = null
                if (_engineState.value == EngineState.MACRO_RUNNING) {
                    _engineState.value = EngineState.OFF
                }
                onFinished()
            }
        }
    }

    fun stopMacro(reason: String = "user_stop") {
        val job = macroJob
        macroJob = null
        if (job != null) {
            DiagnosticLogStore.log("MACRO", "Stopping preset: $reason")
            job.cancel()
        }
        _macroProgress.value = null
        if (_engineState.value == EngineState.MACRO_RUNNING) {
            _engineState.value = EngineState.OFF
        }
    }

    private suspend fun executeMacroStep(
        rawStep: MacroStep,
        stepNumber: Int,
        totalSteps: Int,
        applyTrailingDelay: Boolean = true,
    ) {
        val linkedSector = rawStep.sectorId?.let { SectorStore.getSector(it) }
        val step = rawStep.resolveWithSectors { SectorStore.getSector(it) }
        val repeats = step.repeatCount.coerceIn(1, 50)
        for (rep in 1..repeats) {
            val screen = ScreenMetricsHelper.getScreenMetrics(this)
            when (step.type) {
                StepType.WAIT -> {
                    val ms = step.durationMs.coerceIn(50, 60_000).toLong()
                    DiagnosticLogStore.log("MACRO", "Step $stepNumber/$totalSteps WAIT ${ms}ms (${step.label})")
                    delay(ms)
                }
                StepType.TAP -> {
                    val (x, y) = screen.toTapPoint(step.x1, step.y1)
                    val dur = step.durationMs.coerceIn(15, 250).toLong()
                    DiagnosticLogStore.log(
                        "MACRO",
                        "Step $stepNumber/$totalSteps TAP (${x.toInt()},${y.toInt()}) ${dur}ms " +
                            "${step.sectorId?.let { "[$it] " } ?: ""}(${step.label})",
                    )
                    dispatchPathGestureAwait(
                        path = Path().apply {
                            moveTo(x, y)
                            lineTo((x + 0.5f).coerceAtMost(screen.width - 1f), y)
                        },
                        durationMs = dur,
                    )
                }
                StepType.HOLD -> {
                    val (x, y) = screen.toTapPoint(step.x1, step.y1)
                    val dur = step.durationMs.coerceIn(50, 30_000).toLong()
                    DiagnosticLogStore.log("MACRO", "Step $stepNumber/$totalSteps HOLD (${x.toInt()},${y.toInt()}) ${dur}ms (${step.label})")
                    dispatchAtomicGesture(step, screen.width, screen.height, startDwellMs = 0)
                }
                StepType.PINCH -> {
                    val (cx, cy) = screen.toTapPoint(step.x1, step.y1)
                    val dur = step.durationMs.coerceIn(120, 4_000).toLong()
                    val startHalf = (step.x2.coerceIn(0.03f, 0.35f) * screen.width).coerceAtLeast(32f)
                    val endHalf = (step.y2.coerceIn(0.03f, 0.42f) * screen.width).coerceAtLeast(32f)
                    DiagnosticLogStore.log(
                        "MACRO",
                        "Step $stepNumber/$totalSteps PINCH center=(${cx.toInt()},${cy.toInt()}) " +
                            "span=${startHalf.toInt()}->${endHalf.toInt()}px ${dur}ms (${step.label})",
                    )
                    dispatchPinchAwait(
                        cx = cx,
                        cy = cy,
                        startHalfSpanPx = startHalf,
                        endHalfSpanPx = endHalf,
                        durationMs = dur,
                        screenWidth = screen.width,
                        screenHeight = screen.height,
                    )
                }
                StepType.SWIPE -> {
                    // For vertical zoom slider sectors, visually locate the live diamond thumb icon first!
                    var effectiveStep = step
                    var dwellMs = 0
                    var skipAlreadyAtMax = false
                    if (linkedSector != null && linkedSector.style == SectorVisualStyle.SLIDER_V) {
                        dwellMs = 70
                        val thumb = detectLiveSliderThumb(linkedSector)
                        if (thumb != null) {
                            DiagnosticLogStore.log(
                                "MACRO",
                                "Slider thumb recognized at (${(thumb.xPct * 100).toInt()}%,${(thumb.yPct * 100).toInt()}%) " +
                                    "-> targetY=${(thumb.targetTopYPct * 100).toInt()}% alreadyMax=${thumb.alreadyAtMax}",
                            )
                            if (thumb.alreadyAtMax && step.y2 < step.y1) {
                                skipAlreadyAtMax = true
                            } else {
                                val targetY = if (step.y2 < step.y1) {
                                    thumb.targetTopYPct
                                } else {
                                    (linkedSector.cy + linkedSector.h * 0.36f).coerceIn(0.05f, 0.95f)
                                }
                                effectiveStep = step.copy(
                                    x1 = thumb.xPct,
                                    y1 = thumb.yPct,
                                    x2 = thumb.xPct,
                                    y2 = targetY,
                                    holdEndMs = step.holdEndMs.coerceAtLeast(60),
                                )
                            }
                        } else {
                            DiagnosticLogStore.warn(
                                "MACRO",
                                "Slider thumb not detected visually — falling back to calibrated slider track",
                            )
                        }
                    }

                    if (!skipAlreadyAtMax) {
                        val (x1, y1) = screen.toTapPoint(effectiveStep.x1, effectiveStep.y1)
                        val (x2, y2) = screen.toTapPoint(effectiveStep.x2, effectiveStep.y2)
                        val moveMs = effectiveStep.durationMs.coerceIn(20, 10_000).toLong()
                        val holdEndMs = effectiveStep.holdEndMs.coerceIn(0, 30_000).toLong()
                        DiagnosticLogStore.log(
                            "MACRO",
                            "Step $stepNumber/$totalSteps SWIPE (${x1.toInt()},${y1.toInt()})->(${x2.toInt()},${y2.toInt()}) " +
                                "move=${moveMs}ms hold=${holdEndMs}ms dwell=${dwellMs}ms " +
                                "segs=${effectiveStep.extraSegments.size} taps=${effectiveStep.overlayTaps.size} (${effectiveStep.label})",
                        )
                        if (holdEndMs > 0L || dwellMs > 0 || effectiveStep.extraSegments.isNotEmpty() || effectiveStep.overlayTaps.isNotEmpty()) {
                            dispatchAtomicGesture(effectiveStep, screen.width, screen.height, startDwellMs = dwellMs)
                        } else {
                            val path = Path().apply {
                                moveTo(x1, y1)
                                lineTo(x2, y2)
                            }
                            dispatchPathGestureAwait(path = path, durationMs = moveMs)
                        }
                    }
                }
            }
            if (step.delayAfterMs > 0 && (applyTrailingDelay || rep < repeats)) {
                delay(step.delayAfterMs.toLong())
            }
        }
    }

    private suspend fun detectLiveSliderThumb(slider: ScreenSector): ScreenSectorDetector.ZoomThumbMatch? {
        if (!refreshScreenshotCapability()) return null
        val bmp = withTimeoutOrNull(1800L) {
            suspendCancellableCoroutine<Bitmap?> { cont ->
                captureBitmapForCalibration { bitmap, _ ->
                    if (cont.isActive) cont.resume(bitmap)
                }
            }
        } ?: return null
        return try {
            ScreenSectorDetector.findZoomThumbInSlider(bmp, slider)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Dispatches a true 2-finger simultaneous diagonal pinch (expand to zoom in, shrink to zoom out)
     * centered at ([cx], [cy]). Works independently of phone aspect ratio, notch inset, or slider UI.
     */
    private suspend fun dispatchPinchAwait(
        cx: Float,
        cy: Float,
        startHalfSpanPx: Float,
        endHalfSpanPx: Float,
        durationMs: Long,
        screenWidth: Int,
        screenHeight: Int,
    ): Boolean {
        val margin = 20f
        val maxX = (screenWidth - margin).coerceAtLeast(margin + 1f)
        val maxY = (screenHeight - margin).coerceAtLeast(margin + 1f)
        // Diagonal 30-deg vector stays well clear of side UI bars and top/bottom panels
        val cosA = 0.866f
        val sinA = 0.500f

        val f1x0 = (cx - startHalfSpanPx * cosA).coerceIn(margin, maxX)
        val f1y0 = (cy - startHalfSpanPx * sinA).coerceIn(margin, maxY)
        val f1x1 = (cx - endHalfSpanPx * cosA).coerceIn(margin, maxX)
        val f1y1 = (cy - endHalfSpanPx * sinA).coerceIn(margin, maxY)

        val f2x0 = (cx + startHalfSpanPx * cosA).coerceIn(margin, maxX)
        val f2y0 = (cy + startHalfSpanPx * sinA).coerceIn(margin, maxY)
        val f2x1 = (cx + endHalfSpanPx * cosA).coerceIn(margin, maxX)
        val f2y1 = (cy + endHalfSpanPx * sinA).coerceIn(margin, maxY)

        val path1 = Path().apply {
            moveTo(f1x0, f1y0)
            lineTo(f1x1, f1y1)
        }
        val path2 = Path().apply {
            moveTo(f2x0, f2y0)
            lineTo(f2x1, f2y1)
        }
        val stroke1 = GestureDescription.StrokeDescription(path1, 0L, durationMs, false)
        val stroke2 = GestureDescription.StrokeDescription(path2, 0L, durationMs, false)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke1)
            .addStroke(stroke2)
            .build()
        return dispatchGestureAwait(gesture, durationMs)
    }

    private suspend fun dispatchPathGestureAwait(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        return dispatchGestureAwait(GestureDescription.Builder().addStroke(stroke).build(), durationMs)
    }

    /**
     * Executes a Hold, Swipe+Hold, or multi-segment Joystick Walk + simultaneous 2nd-finger taps
     * inside ONE SINGLE atomic [GestureDescription] (no `continueStroke` roundtrips!).
     * Guarantees continuous pointer hold on Android 15-17 / Samsung without dropping after the initial swipe.
     */
    private suspend fun dispatchAtomicGesture(
        step: MacroStep,
        screenWidth: Int,
        screenHeight: Int,
        startDwellMs: Int = 0,
    ) {
        val plan = MacroGesturePlanner.buildAtomicPlan(
            step = step,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            startDwellMs = startDwellMs,
        )
        if (plan.points.isEmpty()) return

        val mainPath = Path().apply {
            moveTo(plan.points.first().x, plan.points.first().y)
            for (i in 1 until plan.points.size) {
                lineTo(plan.points[i].x, plan.points[i].y)
            }
        }
        val builder = GestureDescription.Builder().addStroke(
            GestureDescription.StrokeDescription(mainPath, 0L, plan.totalDurationMs.toLong(), false),
        )
        for (tap in plan.overlayTaps) {
            val tapPath = Path().apply {
                moveTo(tap.xPx, tap.yPx)
                lineTo((tap.xPx + 1f).coerceAtMost((screenWidth - 1).toFloat()), tap.yPx)
            }
            builder.addStroke(
                GestureDescription.StrokeDescription(
                    tapPath,
                    tap.startTimeMs.toLong(),
                    tap.durationMs.toLong(),
                    false,
                ),
            )
        }

        val lastPt = plan.points.last()
        var completed = false
        try {
            completed = dispatchGestureAwait(builder.build(), plan.totalDurationMs.toLong())
        } finally {
            if (!completed) {
                // Immediately interrupt any in-flight long gesture so virtual fingers lift cleanly
                runCatching {
                    val release = GestureDescription.StrokeDescription(
                        Path().apply {
                            moveTo(lastPt.x, lastPt.y)
                            lineTo((lastPt.x + 0.5f).coerceAtMost((screenWidth - 1).toFloat()), lastPt.y)
                        },
                        0L,
                        15L,
                        false,
                    )
                    dispatchGesture(GestureDescription.Builder().addStroke(release).build(), null, null)
                }
            }
        }
    }

    private suspend fun dispatchGestureAwait(
        gesture: GestureDescription,
        durationMs: Long,
    ): Boolean {
        return withTimeoutOrNull(durationMs + 2000L) {
            suspendCancellableCoroutine { cont ->
                val accepted = try {
                    dispatchGesture(
                        gesture,
                        object : GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                lastClickAtMs.set(System.currentTimeMillis())
                                DiagnosticLogStore.recordCompleted(0f, 0f, lastClickAtMs.get())
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                DiagnosticLogStore.recordCancelled("macro_gesture_cancelled")
                                DiagnosticLogStore.warn("MACRO", "Gesture cancelled (${durationMs}ms)")
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        null,
                    )
                } catch (t: Throwable) {
                    DiagnosticLogStore.error("MACRO", "dispatchGesture error: ${t.message}")
                    false
                }
                if (accepted) {
                    DiagnosticLogStore.recordDispatched()
                } else {
                    DiagnosticLogStore.recordFailed("macro_dispatch_false")
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }

    // ------------------------------------------------------------------
    // Dialogue HUD Watcher (API 30+ AccessibilityService.takeScreenshot)
    // ------------------------------------------------------------------

    private fun startDialogueWatcherIfNeeded() {
        if (!enabled.get() || !settings.autoDetectDialogue) return
        if (watcherJob?.isActive == true) return

        // Stop any leftover manual click loop until dialogue HUD is confirmed
        if (!_dialogueDetected.value) {
            stopClickLoop("entering_auto_watch")
            _engineState.value = EngineState.WATCHING
        }

        DiagnosticLogStore.log(
            "VISION",
            "Watcher started (poll=${screenshotPollIntervalMs}ms, canScreenshot=${refreshScreenshotCapability()})",
        )

        watcherJob = scope.launch {
            var dialogueActive = false
            var consecutiveMisses = 0
            var warnedNoCap = false
            var lastSkipLog: String? = null

            try {
                while (isActive && enabled.get() && settings.autoDetectDialogue) {
                    val current = settings

                    if (!refreshScreenshotCapability()) {
                        if (!warnedNoCap) {
                            DiagnosticLogStore.error(
                                "VISION",
                                "Cannot watch dialogue: CAPABILITY_CAN_TAKE_SCREENSHOT is false. Re-enable AccessibilityService.",
                            )
                            warnedNoCap = true
                        }
                        if (dialogueActive) {
                            dialogueActive = false
                            _dialogueDetected.value = false
                            _matchSource.value = DialogueHudDetector.MatchSource.NONE
                            _autoTapTarget.value = null
                            _engineState.value = EngineState.WATCHING
                            stopClickLoop("missing_screenshot_capability")
                        }
                        delay(1500L)
                        continue
                    }
                    warnedNoCap = false

                    val pause = computePauseReason(current)
                    val screen = ScreenMetricsHelper.getScreenMetrics(this@DialogSkipAccessibilityService)
                    val skipReason = when {
                        pause != null -> pause
                        !screen.isLandscape -> "portrait_screen"
                        else -> null
                    }
                    if (skipReason != null) {
                        if (skipReason != lastSkipLog) {
                            DiagnosticLogStore.log("VISION", "Watch paused: $skipReason")
                            lastSkipLog = skipReason
                        }
                        if (dialogueActive && skipReason == "portrait_screen") {
                            dialogueActive = false
                            consecutiveMisses = 0
                            _dialogueDetected.value = false
                            _matchSource.value = DialogueHudDetector.MatchSource.NONE
                            _autoTapTarget.value = null
                            _engineState.value = EngineState.WATCHING
                            stopClickLoop("left_landscape")
                        }
                        delay(400L)
                        continue
                    }
                    if (lastSkipLog != null) {
                        DiagnosticLogStore.log("VISION", "Watch resumed (was: $lastSkipLog)")
                        lastSkipLog = null
                    }

                    val outcome = captureAndAnalyze(startMode = !dialogueActive, choiceMode = current.choiceMode)
                    when (outcome) {
                        is CaptureOutcome.Success -> {
                            val res = outcome.result
                            if (!loggedFirstScreenshotSize) {
                                loggedFirstScreenshotSize = true
                                DiagnosticLogStore.log("VISION", "First capture: ${res.shortSummary()}")
                            }
                            if (res.dialogueDetected) {
                                consecutiveMisses = 0
                                val prevAim = _autoTapTarget.value
                                val nextAim = res.autoTapTarget
                                _matchSource.value = res.matchSource
                                _autoTapTarget.value = nextAim
                                if (nextAim != null && (
                                        prevAim == null ||
                                            prevAim.reason != nextAim.reason ||
                                            kotlin.math.abs(prevAim.yPercent - nextAim.yPercent) > 0.02f
                                        )
                                ) {
                                    DiagnosticLogStore.log(
                                        "VISION",
                                        "Auto-aim -> X=${(nextAim.xPercent * 100).toInt()}% Y=${(nextAim.yPercent * 100).toInt()}% (${nextAim.reason})",
                                    )
                                }
                                if (!dialogueActive) {
                                    dialogueActive = true
                                    _dialogueDetected.value = true
                                    _engineState.value = EngineState.AUTO_CLICKING
                                    DiagnosticLogStore.log(
                                        "VISION",
                                        "DIALOGUE STARTED -> auto-click ON (${res.shortSummary()})",
                                    )
                                    startClickLoopIfNeeded()
                                }
                            } else if (dialogueActive) {
                                consecutiveMisses++
                                if (consecutiveMisses >= AUTO_STOP_CONSECUTIVE_MISSES) {
                                    dialogueActive = false
                                    consecutiveMisses = 0
                                    _dialogueDetected.value = false
                                    _matchSource.value = DialogueHudDetector.MatchSource.NONE
                                    _autoTapTarget.value = null
                                    _engineState.value = EngineState.WATCHING
                                    DiagnosticLogStore.log(
                                        "VISION",
                                        "DIALOGUE ENDED -> auto-click OFF (${res.shortSummary()})",
                                    )
                                    stopClickLoop("dialogue_ended")
                                } else {
                                    DiagnosticLogStore.log(
                                        "VISION",
                                        "Dialogue HUD miss $consecutiveMisses/$AUTO_STOP_CONSECUTIVE_MISSES (${res.shortSummary()})",
                                    )
                                }
                            }
                        }
                        is CaptureOutcome.RateLimited -> {
                            val next = max(screenshotPollIntervalMs + 150L, 1100L).coerceAtMost(1500L)
                            if (next != screenshotPollIntervalMs) {
                                screenshotPollIntervalMs = next
                                DiagnosticLogStore.warn(
                                    "VISION",
                                    "Screenshot rate-limited (code 5) -> adjusted poll interval to ${screenshotPollIntervalMs}ms",
                                )
                            }
                        }
                        is CaptureOutcome.Failed -> {
                            DiagnosticLogStore.warn("VISION", "Screenshot failed: ${outcome.reason}")
                        }
                    }

                    delay(screenshotPollIntervalMs)
                }
            } finally {
                _dialogueDetected.value = false
                _matchSource.value = DialogueHudDetector.MatchSource.NONE
                _autoTapTarget.value = null
                if (settings.enabled && settings.autoDetectDialogue) {
                    _engineState.value = EngineState.WATCHING
                }
                DiagnosticLogStore.log("VISION", "Watcher stopped")
            }
        }
    }

    private fun stopDialogueWatcher(reason: String) {
        val job = watcherJob
        watcherJob = null
        if (job != null) {
            DiagnosticLogStore.log("VISION", "Stopping watcher: $reason")
            job.cancel()
        }
    }

    private sealed class CaptureOutcome {
        data class Success(val result: DialogueHudDetector.DetectionResult) : CaptureOutcome()
        data object RateLimited : CaptureOutcome()
        data class Failed(val reason: String) : CaptureOutcome()
    }

    private suspend fun captureAndAnalyze(
        startMode: Boolean,
        choiceMode: ModulePrefs.ChoiceMode,
    ): CaptureOutcome {
        return withTimeoutOrNull(2000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        visionExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val outcome = processScreenshot(screenshot, startMode, choiceMode)
                                if (cont.isActive) cont.resume(outcome)
                            }

                            override fun onFailure(errorCode: Int) {
                                val outcome = when (errorCode) {
                                    ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> CaptureOutcome.RateLimited
                                    ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> {
                                        _canTakeScreenshot.value = false
                                        CaptureOutcome.Failed("NO_ACCESSIBILITY_ACCESS (code=$errorCode)")
                                    }
                                    else -> CaptureOutcome.Failed("errorCode=$errorCode")
                                }
                                if (cont.isActive) cont.resume(outcome)
                            }
                        },
                    )
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resume(CaptureOutcome.Failed("${t.javaClass.simpleName}: ${t.message}"))
                    }
                }
            }
        } ?: CaptureOutcome.Failed("timeout_2000ms")
    }

    private fun processScreenshot(
        screenshot: ScreenshotResult,
        startMode: Boolean,
        choiceMode: ModulePrefs.ChoiceMode,
    ): CaptureOutcome {
        val hwBuffer = screenshot.hardwareBuffer
        try {
            val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                ?: return CaptureOutcome.Failed("wrapHardwareBuffer_null")
            try {
                val swBitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                    ?: return CaptureOutcome.Failed("bitmap_copy_null")
                try {
                    val result = DialogueHudDetector.detect(
                        bitmap = swBitmap,
                        startMode = startMode,
                        choiceMode = choiceMode,
                    )
                    return CaptureOutcome.Success(result)
                } finally {
                    swBitmap.recycle()
                }
            } finally {
                wrapped.recycle()
            }
        } catch (t: Throwable) {
            return CaptureOutcome.Failed("${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { hwBuffer.close() }
        }
    }

    /**
     * Captures a single software ARGB_8888 screenshot for in-game sector auto-calibration.
     * Caller owns and must recycle the returned [Bitmap] once analysis finishes.
     */
    fun captureBitmapForCalibration(onResult: (bitmap: Bitmap?, error: String?) -> Unit) {
        scope.launch {
            if (!refreshScreenshotCapability()) {
                onResult(null, "Нет доступа к скриншоту (перевключите «Luxin Tap» в Спец. возможностях)")
                return@launch
            }
            val result = withTimeoutOrNull(2500L) {
                suspendCancellableCoroutine<Pair<Bitmap?, String?>> { cont ->
                    try {
                        takeScreenshot(
                            Display.DEFAULT_DISPLAY,
                            visionExecutor,
                            object : TakeScreenshotCallback {
                                override fun onSuccess(screenshot: ScreenshotResult) {
                                    val hwBuffer = screenshot.hardwareBuffer
                                    val pair = try {
                                        val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                        if (wrapped == null) {
                                            null to "Не удалось получить изображение экрана"
                                        } else {
                                            try {
                                                val copy = wrapped.copy(Bitmap.Config.ARGB_8888, false)
                                                if (copy != null) copy to null else null to "Ошибка копирования кадра"
                                            } finally {
                                                wrapped.recycle()
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        null to (t.message ?: t.javaClass.simpleName)
                                    } finally {
                                        runCatching { hwBuffer.close() }
                                    }
                                    if (cont.isActive) cont.resume(pair)
                                }

                                override fun onFailure(errorCode: Int) {
                                    val msg = when (errorCode) {
                                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Подождите 1 секунду и повторите"
                                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> {
                                            _canTakeScreenshot.value = false
                                            "Перевключите «Luxin Tap» в Спец. возможностях"
                                        }
                                        else -> "Ошибка скриншота ($errorCode)"
                                    }
                                    if (cont.isActive) cont.resume(null to msg)
                                }
                            },
                        )
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resume(null to (t.message ?: t.javaClass.simpleName))
                    }
                }
            } ?: (null to "Таймаут захвата экрана")
            onResult(result.first, result.second)
        }
    }

    /**
     * One-shot diagnostic test for dialogue/cutscene/popup HUD detection.
     */
    fun forceTestDetect(onResult: (detected: Boolean, message: String) -> Unit) {
        scope.launch {
            if (!refreshScreenshotCapability()) {
                val msg = "Нет доступа к скриншоту (перевключите спец. возможности)"
                DiagnosticLogStore.warn("VISION", "Manual detect test blocked: $msg")
                onResult(false, msg)
                return@launch
            }
            val outcome = captureAndAnalyze(startMode = true, choiceMode = settings.choiceMode)
            when (outcome) {
                is CaptureOutcome.Success -> {
                    val r = outcome.result
                    val iconsDetail = r.icons.joinToString { ic ->
                        "(${ic.cx},${ic.cy} br=${(ic.ringBright * 100).toInt()}% dk=${(ic.coreDark * 100).toInt()}% play=${ic.isPlayShape})"
                    }
                    DiagnosticLogStore.log("VISION", "Manual detect test: ${r.shortSummary()} [$iconsDetail]")
                    val aimPart = r.autoTapTarget?.let {
                        " · цель ${(it.xPercent * 100).toInt()}%/${(it.yPercent * 100).toInt()}%"
                    }.orEmpty()
                    val msg = if (r.dialogueDetected) {
                        val kind = when (r.matchSource) {
                            DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> "Подсказка (голубой ◆)"
                            DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> "Катсцена (жёлтый ◆)"
                            DialogueHudDetector.MatchSource.HUD_AND_DIAMOND -> "Диалог (▶ + ромб ◆)"
                            DialogueHudDetector.MatchSource.TOP_LEFT_HUD -> "Диалог (HUD ▶)"
                            DialogueHudDetector.MatchSource.NONE -> r.note
                        }
                        "$kind$aimPart (${"%.1f".format(r.elapsedMs)}мс)"
                    } else {
                        "Не найдено (HUD: ${r.totalIconsFound}, ромб: нет, ${r.width}×${r.height})"
                    }
                    onResult(r.dialogueDetected, msg)
                }
                is CaptureOutcome.RateLimited -> {
                    DiagnosticLogStore.warn("VISION", "Manual detect test rate-limited")
                    onResult(false, "Слишком частый скриншот — повторите через 1 сек")
                }
                is CaptureOutcome.Failed -> {
                    DiagnosticLogStore.error("VISION", "Manual detect test failed: ${outcome.reason}")
                    onResult(false, "Ошибка скриншота: ${outcome.reason}")
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Timer-driven autoclick loop (default 100ms)
    // ------------------------------------------------------------------

    private fun startClickLoopIfNeeded() {
        if (!enabled.get()) return
        if (settings.autoDetectDialogue && !_dialogueDetected.value) return
        if (clickLoopJob?.isActive == true) return

        sessionCompletedCount = 0L
        probeIndex = 0
        _loopRunning.value = true
        val initial = settings
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val (tapX, tapY) = screen.toTapPoint(initial.coordXPercent, initial.coordYPercent)
        DiagnosticLogStore.log(
            "LOOP",
            "Started (${_engineState.value}): interval=${initial.clickDelayMs}ms stroke=${initial.gestureDurationMs}ms " +
                "target=(${tapX.toInt()},${tapY.toInt()}) screen=${screen.summary()}",
        )

        clickLoopJob = scope.launch {
            var lastPause: String? = null
            try {
                while (isActive && enabled.get()) {
                    val current = settings
                    if (current.autoDetectDialogue && !_dialogueDetected.value) {
                        break
                    }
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

        val liveAuto = if (current.autoDetectDialogue && current.autoAdaptTapPoint) _autoTapTarget.value else null
        if (liveAuto != null && liveAuto.pauseForManualChoice) {
            DiagnosticLogStore.recordSkipped()
            return
        }

        val effectiveX: Float
        val effectiveY: Float
        val clickReason: String
        if (liveAuto != null) {
            effectiveX = liveAuto.xPercent
            val exactDetectedPoint = liveAuto.reason.startsWith("choice_") || liveAuto.reason.startsWith("diamond_")
            effectiveY = if (exactDetectedPoint) {
                liveAuto.yPercent
            } else {
                resolveProbeY(liveAuto.yPercent, current.useMultiPointProbe, probeIndex++)
            }
            clickReason = "auto:${liveAuto.reason}"
        } else {
            effectiveX = current.coordXPercent
            effectiveY = resolveProbeY(current.coordYPercent, current.useMultiPointProbe, probeIndex++)
            clickReason = "auto"
        }

        val (x, y) = screen.toTapPoint(effectiveX, effectiveY)
        val strokeMs = resolveStrokeDurationMs(current.gestureDurationMs, current.clickDelayMs)
        dispatchTapGesture(
            x = x,
            y = y,
            strokeMs = strokeMs,
            screenSummary = screen.summary(),
            reason = clickReason,
            onResult = null,
        )
    }

    /**
     * Fires a single immediate gesture tap for diagnostics/testing.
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

        val path = Path().apply { moveTo(x, y) }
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

                        val shouldLog = !reason.startsWith("auto") || sessionCompletedCount <= 15L || sessionCompletedCount % 25L == 0L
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
