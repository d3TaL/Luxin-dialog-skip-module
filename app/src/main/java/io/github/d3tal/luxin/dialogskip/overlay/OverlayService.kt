package io.github.d3tal.luxin.dialogskip.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import io.github.d3tal.luxin.dialogskip.MainActivity
import io.github.d3tal.luxin.dialogskip.R
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.LogExporter
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroProgress
import io.github.d3tal.luxin.dialogskip.macro.MacroStep
import io.github.d3tal.luxin.dialogskip.macro.MacroStore
import io.github.d3tal.luxin.dialogskip.macro.ScreenSector
import io.github.d3tal.luxin.dialogskip.macro.SectorGroup
import io.github.d3tal.luxin.dialogskip.macro.SectorStore
import io.github.d3tal.luxin.dialogskip.macro.SectorVisualStyle
import io.github.d3tal.luxin.dialogskip.macro.StepType
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService.EngineState
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.shizuku.ShizukuRecorderController
import io.github.d3tal.luxin.dialogskip.shizuku.ShizukuRecorderController.ShizukuStatus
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
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Minimalist floating overlay for Luxin Tap:
 * - Single sleek floating dot:
 *   • Short tap: cycles mode (Выкл → Авто → Вкл → Выкл), or stops a running Preset immediately
 *   • Long press: opens floating settings with two tabs (Автоклик | Пресеты)
 *   • Drag: moves freely anywhere on screen
 * - Visual on-screen Tap & Swipe step picker for building Preset sequences right on top of apps.
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OVERLAY"
        private const val CHANNEL_ID = "luxin_tap_overlay"
        private const val NOTIF_ID = 4201
        private const val LONG_PRESS_MS = 400L

        const val ACTION_SHOW = "io.github.d3tal.luxin.dialogskip.SHOW_OVERLAY"
        const val ACTION_HIDE = "io.github.d3tal.luxin.dialogskip.HIDE_OVERLAY"
        const val ACTION_TOGGLE_VISIBILITY = "io.github.d3tal.luxin.dialogskip.TOGGLE_VISIBILITY"
        const val ACTION_TOGGLE_ENABLED = "io.github.d3tal.luxin.dialogskip.TOGGLE_ENABLED"
        const val ACTION_OPEN_STEP_PICKER = "io.github.d3tal.luxin.dialogskip.OPEN_STEP_PICKER"
        const val ACTION_OPEN_SECTOR_MARKUP = "io.github.d3tal.luxin.dialogskip.OPEN_SECTOR_MARKUP"
        const val ACTION_OPEN_IN_GAME_STEPS = "io.github.d3tal.luxin.dialogskip.OPEN_IN_GAME_STEPS"
        const val ACTION_START_LIVE_RECORD = "io.github.d3tal.luxin.dialogskip.START_LIVE_RECORD"
        const val EXTRA_PICKER_PRESET_ID = "picker_preset_id"
        const val EXTRA_PICKER_IS_SWIPE = "picker_is_swipe"
        const val EXTRA_MARKUP_GROUP = "markup_group"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isCollapsed = MutableStateFlow(true)
        val isCollapsed: StateFlow<Boolean> = _isCollapsed.asStateFlow()

        private val _isOverlayHidden = MutableStateFlow(false)
        val isOverlayHidden: StateFlow<Boolean> = _isOverlayHidden.asStateFlow()

        val isSettingsPanelOpen = AtomicBoolean(false)
        val isTargetEditMode = AtomicBoolean(false)

        fun start(context: Context) {
            val i = Intent(context, OverlayService::class.java).setAction(ACTION_SHOW)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun startStepPicker(context: Context, presetId: String, isSwipe: Boolean) {
            val i = Intent(context, OverlayService::class.java)
                .setAction(ACTION_OPEN_STEP_PICKER)
                .putExtra(EXTRA_PICKER_PRESET_ID, presetId)
                .putExtra(EXTRA_PICKER_IS_SWIPE, isSwipe)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun startSectorMarkup(context: Context, group: SectorGroup = SectorGroup.HUD) {
            val i = Intent(context, OverlayService::class.java)
                .setAction(ACTION_OPEN_SECTOR_MARKUP)
                .putExtra(EXTRA_MARKUP_GROUP, group.name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun startInGameSteps(context: Context) {
            val i = Intent(context, OverlayService::class.java)
                .setAction(ACTION_OPEN_IN_GAME_STEPS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun startLiveRecording(context: Context) {
            val i = Intent(context, OverlayService::class.java)
                .setAction(ACTION_START_LIVE_RECORD)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private enum class UserMode { OFF, AUTO, ON }
    private enum class PanelTab { AUTOCLICK, PRESETS }

    // Luxin dark-gold palette
    private val colorBg = Color.parseColor("#ED18171E")
    private val colorCard = Color.parseColor("#FF24232D")
    private val colorTextPrimary = Color.parseColor("#FFECE5D8")
    private val colorTextSecondary = Color.parseColor("#FFB5AEA0")
    private val colorGold = Color.parseColor("#FFD3BC8E")
    private val colorAmber = Color.parseColor("#FFB58A3A")
    private val colorOnGold = Color.parseColor("#FF221C12")
    private val colorGreen = Color.parseColor("#FF388E3C")
    private val colorPurple = Color.parseColor("#FF7E57C2")
    private val colorPurpleBorder = Color.parseColor("#FFB39DDB")
    private val colorCyan = Color.parseColor("#FF0097A7")
    private val colorCyanBorder = Color.parseColor("#FF4DD0E1")
    private val colorYellowActive = Color.parseColor("#FF9E9D24")
    private val colorYellowBorder = Color.parseColor("#FFFFD54F")
    private val colorRed = Color.parseColor("#FFC62828")
    private val colorNeutral = Color.parseColor("#FF383744")
    private val colorBorder = Color.parseColor("#77D3BC8E")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: ModulePrefs
    private lateinit var windowManager: WindowManager
    private var displayManager: DisplayManager? = null

    private var currentSettings: ModulePrefs.Settings = ModulePrefs.defaultSettings()
    private var a11yConnected: Boolean = false
    private var canTakeScreenshot: Boolean = false
    private var engineState: EngineState = EngineState.OFF
    private var matchSource: DialogueHudDetector.MatchSource = DialogueHudDetector.MatchSource.NONE
    private var liveAutoTarget: DialogueHudDetector.AutoTapTarget? = null
    private var macroProgress: MacroProgress? = null
    private var presets: List<MacroPreset> = emptyList()
    private var selectedPresetId: String? = null
    private var sectors: List<ScreenSector> = emptyList()
    private var userDraggedDot: Boolean = false
    private var currentPanelTab: PanelTab = PanelTab.AUTOCLICK

    // Floating dot
    private var dotView: TextView? = null
    private var dotParams: WindowManager.LayoutParams? = null

    // Target crosshair overlay (for autoclick tap point)
    private var targetView: CrosshairView? = null
    private var targetParams: WindowManager.LayoutParams? = null

    // On-screen visual step picker (for adding Tap or Swipe to a Preset)
    private var stepPickerView: StepPickerOverlayView? = null
    private var stepPickerBar: View? = null
    private var stepPickerPresetId: String? = null
    private var stepPickerIsSwipe: Boolean = false

    private sealed class RecordTarget {
        data object NewPreset : RecordTarget()
        data class AppendToPreset(val presetId: String) : RecordTarget()
        data class ReplaceStep(
            val presetId: String,
            val stepIndex: Int,
            val originalLabel: String,
            val originalDelayAfterMs: Int,
        ) : RecordTarget()
    }

    // Interactive in-game Sector Markup overlay (draggable UI zones + auto-calibration)
    private var sectorMarkupView: SectorMarkupOverlayView? = null
    private var sectorMarkupBar: View? = null
    private var sectorMarkupReturnPill: View? = null
    private var sectorMarkupGroup: SectorGroup = SectorGroup.HUD
    private var sectorMarkupGroupButtons: Map<SectorGroup, TextView> = emptyMap()
    private var sectorAutoBusy: Boolean = false

    // In-game Step Tester & Editor overlay + Shizuku Live Recording pill
    private var stepsPanelView: View? = null
    private var stepsListContainer: LinearLayout? = null
    private var stepsHeaderTitle: TextView? = null
    private var stepsShizukuBadge: TextView? = null
    private var liveRecordPillView: View? = null
    private var liveRecordLabel: TextView? = null
    private var liveRecordTimerJob: Job? = null
    private var activeRecordTarget: RecordTarget? = null
    private var shizukuStatus: ShizukuStatus = ShizukuStatus.UNAVAILABLE

    // Settings panel
    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var panelControls: PanelControls? = null
    private var updatingPanelUi = false
    private var activeSeekBars = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            scope.launch { onScreenGeometryChanged() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = ModulePrefs(this)
        SectorStore.ensureLoaded(this)
        MacroStore.ensureLoaded(this)
        ShizukuRecorderController.init(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DisplayManager::class.java)
        displayManager?.registerDisplayListener(displayListener, mainHandler)

        createChannel()
        startAsForeground()
        _isRunning.value = true
        _isCollapsed.value = true
        _isOverlayHidden.value = false
        DiagnosticLogStore.log(TAG, "OverlayService created")

        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                currentSettings = s
                DialogSkipAccessibilityService.enabled.set(s.enabled)
                updateDotUi()
                syncTargetMarker()
                updatePanelUi()
                updateNotification()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.connected.collectLatest { isConn ->
                a11yConnected = isConn
                updateDotUi()
                updatePanelUi()
                updateNotification()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.canTakeScreenshot.collectLatest { canShot ->
                canTakeScreenshot = canShot
                updatePanelUi()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.engineState.collectLatest { state ->
                engineState = state
                updateDotUi()
                syncTargetMarker()
                updatePanelUi()
                updateNotification()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.matchSource.collectLatest { src ->
                matchSource = src
                updateDotUi()
                updatePanelUi()
                updateNotification()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.autoTapTarget.collectLatest { target ->
                liveAutoTarget = target
                syncTargetMarker()
            }
        }
        scope.launch {
            DialogSkipAccessibilityService.macroProgress.collectLatest { prog ->
                macroProgress = prog
                updateDotUi()
                updatePanelUi()
                updateNotification()
            }
        }
        scope.launch {
            MacroStore.presets.collectLatest { list ->
                presets = list
                rebuildPresetListInPanel()
                rebuildInGameStepsList()
                updatePanelUi()
            }
        }
        scope.launch {
            MacroStore.selectedPresetId.collectLatest { id ->
                selectedPresetId = id
                rebuildPresetListInPanel()
                rebuildInGameStepsList()
                updatePanelUi()
            }
        }
        scope.launch {
            SectorStore.sectors.collectLatest { list ->
                sectors = list
                sectorMarkupView?.setSectors(list.filter { it.group == sectorMarkupGroup })
            }
        }
        scope.launch {
            ShizukuRecorderController.status.collectLatest { st ->
                shizukuStatus = st
                updateDotUi()
                updateStepsPanelShizukuBadge()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                DiagnosticLogStore.log(TAG, "Overlay stopped")
                removeAllOverlayViews()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_VISIBILITY -> {
                if (_isOverlayHidden.value) showDotOverlay() else hideOverlayCompletely()
            }
            ACTION_TOGGLE_ENABLED -> {
                if (engineState == EngineState.MACRO_RUNNING) {
                    DialogSkipAccessibilityService.instance?.stopMacro("notification_stop")
                } else {
                    cycleModeFromUser(showToast = false)
                }
            }
            ACTION_OPEN_STEP_PICKER -> {
                showDotOverlay()
                val presetId = intent.getStringExtra(EXTRA_PICKER_PRESET_ID) ?: MacroStore.getSelectedPreset()?.id
                val isSwipe = intent.getBooleanExtra(EXTRA_PICKER_IS_SWIPE, false)
                if (presetId != null) {
                    startVisualStepPicker(presetId, isSwipe)
                }
            }
            ACTION_OPEN_SECTOR_MARKUP -> {
                showDotOverlay()
                val groupName = intent.getStringExtra(EXTRA_MARKUP_GROUP)
                val group = runCatching { SectorGroup.valueOf(groupName ?: SectorGroup.HUD.name) }
                    .getOrDefault(SectorGroup.HUD)
                openSectorMarkup(group)
            }
            ACTION_OPEN_IN_GAME_STEPS -> {
                showDotOverlay()
                showInGameStepsPanel()
            }
            ACTION_START_LIVE_RECORD -> {
                showDotOverlay()
                startShizukuLiveRecord(RecordTarget.NewPreset)
            }
            ACTION_SHOW, null -> {
                showDotOverlay()
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenGeometryChanged()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        displayManager?.unregisterDisplayListener(displayListener)
        ShizukuRecorderController.cancelRecording()
        removeAllOverlayViews()
        isSettingsPanelOpen.set(false)
        isTargetEditMode.set(false)
        _isOverlayHidden.value = false
        _isRunning.value = false
        DiagnosticLogStore.log(TAG, "OverlayService destroyed")
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Mode & Preset actions
    // ------------------------------------------------------------------

    private fun currentUserMode(): UserMode = when {
        !currentSettings.enabled -> UserMode.OFF
        currentSettings.autoDetectDialogue -> UserMode.AUTO
        else -> UserMode.ON
    }

    private fun cycleModeFromUser(showToast: Boolean) {
        val next = when (currentUserMode()) {
            UserMode.OFF -> UserMode.AUTO
            UserMode.AUTO -> UserMode.ON
            UserMode.ON -> UserMode.OFF
        }
        applyUserMode(next, showToast = showToast)
    }

    private fun applyUserMode(mode: UserMode, showToast: Boolean = false) {
        scope.launch {
            if (mode != UserMode.OFF && !DialogSkipAccessibilityService.isConnected()) {
                Toast.makeText(this@OverlayService, "Включите «Luxin Tap» в Спец. возможностях", Toast.LENGTH_LONG).show()
                if (!_isOverlayHidden.value) showSettingsPanel()
                return@launch
            }
            if (mode == UserMode.AUTO && !DialogSkipAccessibilityService.canTakeScreenshot.value) {
                Toast.makeText(
                    this@OverlayService,
                    "Для режима «Авто» перевключите «Luxin Tap» в Спец. возможностях",
                    Toast.LENGTH_LONG,
                ).show()
            }
            if (engineState == EngineState.MACRO_RUNNING) {
                DialogSkipAccessibilityService.instance?.stopMacro("mode_change")
            }
            when (mode) {
                UserMode.OFF -> {
                    prefs.setEnabled(false)
                    DialogSkipAccessibilityService.enabled.set(false)
                }
                UserMode.AUTO -> {
                    prefs.setAutoDetectDialogue(true)
                    prefs.setEnabled(true)
                    DialogSkipAccessibilityService.enabled.set(true)
                }
                UserMode.ON -> {
                    prefs.setAutoDetectDialogue(false)
                    prefs.setEnabled(true)
                    DialogSkipAccessibilityService.enabled.set(true)
                }
            }
            if (showToast) {
                val label = when (mode) {
                    UserMode.OFF -> "Выкл"
                    UserMode.AUTO -> "Режим: Авто"
                    UserMode.ON -> "Режим: Вкл"
                }
                Toast.makeText(this@OverlayService, label, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startSelectedPresetFromOverlay() {
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Включите «Luxin Tap» в Спец. возможностях", Toast.LENGTH_LONG).show()
            return
        }
        val preset = MacroStore.getSelectedPreset()
        if (preset == null || preset.steps.isEmpty()) {
            Toast.makeText(this, "Пресет пустой — добавьте шаги", Toast.LENGTH_SHORT).show()
            return
        }
        hideSettingsPanel()
        hideInGameStepsPanel()
        if (isTargetEditMode.get()) setTargetEditMode(false)
        closeVisualStepPicker()
        closeSectorMarkup()
        Toast.makeText(this, "Запуск: ${preset.name}", Toast.LENGTH_SHORT).show()
        svc.startMacro(preset)
    }

    private fun stopRunningPresetFromOverlay() {
        DialogSkipAccessibilityService.instance?.stopMacro("overlay_stop")
        Toast.makeText(this, "Пресет остановлен", Toast.LENGTH_SHORT).show()
    }

    private fun hideOverlayCompletely() {
        hideSettingsPanel()
        closeVisualStepPicker()
        closeSectorMarkup()
        if (isTargetEditMode.get()) setTargetEditMode(false)
        removeAllOverlayViews()
        _isOverlayHidden.value = true
        updateNotification()
        Toast.makeText(this, "Кнопка скрыта. Вернуть можно из уведомления.", Toast.LENGTH_SHORT).show()
    }

    private fun setTargetEditMode(edit: Boolean) {
        val prev = isTargetEditMode.getAndSet(edit)
        if (prev != edit && edit) {
            Toast.makeText(this, "Перетащите метку в нужное место и нажмите на неё", Toast.LENGTH_SHORT).show()
        }
        syncTargetMarker()
    }

    private fun openAccessibilitySettings() {
        if (isSettingsPanelOpen.get()) hideSettingsPanel()
        startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun openMainApp(openPresetsTab: Boolean = false) {
        if (isSettingsPanelOpen.get()) hideSettingsPanel()
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_PRESETS_TAB, openPresetsTab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    // ------------------------------------------------------------------
    // 1. Sleek Floating Dot (tap = switch mode / stop preset, hold = settings)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showDotOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Выдайте разрешение «Поверх других приложений»", Toast.LENGTH_SHORT).show()
            return
        }
        _isOverlayHidden.value = false
        if (dotView != null) {
            updateDotUi()
            syncTargetMarker()
            updateNotification()
            return
        }

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val dotSize = dp(34)
        val dot = TextView(this).apply {
            text = "○"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            alpha = 0.72f
        }

        attachDotTouchListener(dot)

        val (initX, initY) = computeDefaultDotPosition(screen)
        val lp = createOverlayLayoutParams(
            width = dotSize,
            height = dotSize,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }

        dotView = dot
        dotParams = lp
        safeAddView(dot, lp)
        updateDotUi()
        syncTargetMarker()
        updateNotification()
    }

    private fun updateDotUi() {
        val dot = dotView ?: return
        val radius = dp(17).toFloat()
        when {
            shizukuStatus == ShizukuStatus.RECORDING -> {
                dot.text = "●"
                dot.background = roundedRect(colorRed, radius, Color.WHITE, dp(2))
            }
            !a11yConnected -> {
                dot.text = "!"
                dot.background = roundedRect(colorRed, radius, colorBorder, dp(1))
            }
            engineState == EngineState.MACRO_RUNNING -> {
                val prog = macroProgress
                dot.text = prog?.stepIndex?.toString() ?: "▶"
                dot.background = roundedRect(colorPurple, radius, colorPurpleBorder, dp(2))
            }
            !currentSettings.enabled -> {
                dot.text = "○"
                dot.background = roundedRect(colorNeutral, radius, colorBorder, dp(1))
            }
            engineState == EngineState.AUTO_CLICKING -> {
                when (matchSource) {
                    DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> {
                        dot.text = "◆"
                        dot.background = roundedRect(colorCyan, radius, colorCyanBorder, dp(2))
                    }
                    DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> {
                        dot.text = "◆"
                        dot.background = roundedRect(colorYellowActive, radius, colorYellowBorder, dp(2))
                    }
                    else -> {
                        dot.text = "▶"
                        dot.background = roundedRect(colorGreen, radius, colorBorder, dp(1))
                    }
                }
            }
            engineState == EngineState.WATCHING -> {
                dot.text = "A"
                dot.background = roundedRect(colorAmber, radius, colorBorder, dp(1))
            }
            else -> {
                dot.text = "●"
                dot.background = roundedRect(colorGreen, radius, colorBorder, dp(1))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDotTouchListener(dot: View) {
        val slop = dp(8)
        dot.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var dragged = false
            private var longPressed = false

            private val longPressRunnable = Runnable {
                if (!dragged) {
                    longPressed = true
                    dot.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (isTargetEditMode.get()) setTargetEditMode(false)
                    closeVisualStepPicker()
                    closeSectorMarkup()
                    hideInGameStepsPanel()
                    if (isSettingsPanelOpen.get()) hideSettingsPanel() else showSettingsPanel()
                }
            }

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val lp = dotParams ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        dragged = false
                        longPressed = false
                        mainHandler.removeCallbacks(longPressRunnable)
                        mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (!dragged && (abs(dx) > slop || abs(dy) > slop)) {
                            dragged = true
                            mainHandler.removeCallbacks(longPressRunnable)
                        }
                        if (dragged && !longPressed) {
                            userDraggedDot = true
                            val screen = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)
                            val size = lp.width.coerceAtLeast(dp(34))
                            val maxX = (screen.width - size).coerceAtLeast(0)
                            val maxY = (screen.height - size).coerceAtLeast(0)
                            lp.x = (startX + dx).coerceIn(0, maxX)
                            lp.y = (startY + dy).coerceIn(0, maxY)
                            safeUpdateViewLayout(v, lp)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        if (!dragged && !longPressed) {
                            when {
                                shizukuStatus == ShizukuStatus.RECORDING -> finishShizukuLiveRecord(save = true)
                                engineState == EngineState.MACRO_RUNNING -> stopRunningPresetFromOverlay()
                                stepsPanelView != null -> hideInGameStepsPanel()
                                isSettingsPanelOpen.get() -> hideSettingsPanel()
                                else -> {
                                    if (isTargetEditMode.get()) setTargetEditMode(false)
                                    cycleModeFromUser(showToast = true)
                                }
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressRunnable)
                        return true
                    }
                }
                return false
            }
        })
    }

    // ------------------------------------------------------------------
    // 2. Visual On-Screen Tap / Swipe Step Picker (for Presets!)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun startVisualStepPicker(presetId: String, isSwipe: Boolean) {
        if (!Settings.canDrawOverlays(this)) return
        hideSettingsPanel()
        closeVisualStepPicker()
        if (isTargetEditMode.get()) setTargetEditMode(false)

        stepPickerPresetId = presetId
        stepPickerIsSwipe = isSwipe
        isTargetEditMode.set(true)

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val picker = StepPickerOverlayView(this, isSwipe = isSwipe)
        val pickerLp = createOverlayLayoutParams(
            width = screen.width,
            height = screen.height,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        // Compact floating action bar at top-center
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colorBg, dp(14).toFloat(), colorBorder, dp(1))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        bar.addView(
            makeActionButton("Отмена", colorNeutral, colorTextPrimary) {
                closeVisualStepPicker()
            },
        )
        if (isSwipe) {
            bar.addView(
                makeActionButton("Свайп", colorGold, colorOnGold) {
                    savePickedStep(picker, holdEndMs = 0)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(6) }
                },
            )
            bar.addView(
                makeActionButton("Свайп + удерж. 2с", colorPurple, Color.WHITE) {
                    savePickedStep(picker, holdEndMs = 2000)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(6) }
                },
            )
        } else {
            bar.addView(
                makeActionButton("Сохранить тап", colorGold, colorOnGold) {
                    savePickedStep(picker, holdEndMs = 0)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = dp(6) }
                },
            )
        }
        val barLp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(12)
        }

        stepPickerView = picker
        stepPickerBar = bar
        safeAddView(picker, pickerLp)
        safeAddView(bar, barLp)
        Toast.makeText(
            this,
            if (isSwipe) "Перетащите точки A и B, затем нажмите «Свайп»" else "Перетащите точку и нажмите «Сохранить тап»",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun savePickedStep(picker: StepPickerOverlayView, holdEndMs: Int) {
        val presetId = stepPickerPresetId ?: return
        val preset = MacroStore.getPresetById(presetId) ?: return
        val num = preset.steps.size + 1
        val step = if (stepPickerIsSwipe) {
            MacroStep(
                label = if (holdEndMs > 0) "Движение #$num" else "Свайп #$num",
                type = StepType.SWIPE,
                x1 = picker.x1Pct,
                y1 = picker.y1Pct,
                x2 = picker.x2Pct,
                y2 = picker.y2Pct,
                durationMs = if (holdEndMs > 0) 120 else 280,
                holdEndMs = holdEndMs,
                delayAfterMs = 400,
            )
        } else {
            MacroStep(
                label = "Нажатие #$num",
                type = StepType.TAP,
                x1 = picker.x1Pct,
                y1 = picker.y1Pct,
                durationMs = 40,
                delayAfterMs = 500,
            )
        }
        MacroStore.appendStep(presetId, step)
        Toast.makeText(this, "Шаг добавлен в «${preset.name}»", Toast.LENGTH_SHORT).show()
        closeVisualStepPicker()
    }

    private fun closeVisualStepPicker() {
        stepPickerBar?.let { safeRemoveView(it) }
        stepPickerView?.let { safeRemoveView(it) }
        stepPickerBar = null
        stepPickerView = null
        stepPickerPresetId = null
        if (sectorMarkupView == null) {
            isTargetEditMode.set(false)
        }
    }

    // ------------------------------------------------------------------
    // 2b. Interactive In-Game Sector Markup + Auto-Recognition
    // ------------------------------------------------------------------

    private fun openSectorMarkup(group: SectorGroup = sectorMarkupGroup) {
        if (!Settings.canDrawOverlays(this)) return
        hideSettingsPanel()
        closeVisualStepPicker()
        closeSectorMarkup()
        if (isTargetEditMode.get()) setTargetEditMode(false)

        sectorMarkupGroup = group
        isTargetEditMode.set(true)

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val markup = SectorMarkupOverlayView(this) { sectorId, newCx, newCy, newH ->
            SectorStore.updateSectorGeometry(sectorId, newCx, newCy, newH, markCalibrated = true)
        }
        markup.setSectors(SectorStore.getSectorsForGroup(group))

        val markupLp = createOverlayLayoutParams(
            width = screen.width,
            height = screen.height,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        // Compact 2-row control bar at top-center (clear of corner HUD icons on every screen)
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedRect(colorBg, dp(14).toFloat(), colorBorder, dp(1))
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        val groupRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val groupBtns = LinkedHashMap<SectorGroup, TextView>()
        SectorGroup.entries.forEachIndexed { idx, g ->
            val btn = makeActionButton(g.title, colorNeutral, colorTextPrimary) {
                sectorMarkupGroup = g
                markup.setSectors(SectorStore.getSectorsForGroup(g))
                updateSectorMarkupGroupTabs()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(9), dp(5), dp(9), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) marginStart = dp(4) }
            }
            groupBtns[g] = btn
            groupRow.addView(btn)
        }
        sectorMarkupGroupButtons = groupBtns
        bar.addView(groupRow)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(5) }
        }
        actionRow.addView(
            makeActionButton("✦ Авто", colorGold, colorOnGold) {
                runAutoCalibrateCurrentGroup()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(9), dp(6), dp(9), dp(6))
            },
        )
        actionRow.addView(
            makeActionButton("+ Зона", colorPurple, Color.WHITE) {
                val created = SectorStore.addCustomSector(
                    name = "",
                    group = sectorMarkupGroup,
                    style = SectorVisualStyle.BOX,
                    cx = 0.50f,
                    cy = 0.50f,
                )
                markup.setSectors(SectorStore.getSectorsForGroup(sectorMarkupGroup))
                Toast.makeText(
                    this@OverlayService,
                    "Добавлена «${created.name}» — перетащите на нужную кнопку",
                    Toast.LENGTH_SHORT,
                ).show()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(4) }
            },
        )
        actionRow.addView(
            makeActionButton("В игру", colorNeutral, colorTextPrimary) {
                pauseSectorMarkupToPlay()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(4) }
            },
        )
        actionRow.addView(
            makeActionButton("↺", colorNeutral, colorGold) {
                val metrics = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)
                SectorStore.autoAdaptForScreen(metrics, group = sectorMarkupGroup)
                markup.setSectors(SectorStore.getSectorsForGroup(sectorMarkupGroup))
                Toast.makeText(this@OverlayService, "Слой «${sectorMarkupGroup.title}» подогнан под экран", Toast.LENGTH_SHORT).show()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(4) }
            },
        )
        actionRow.addView(
            makeActionButton("✓ Готово", colorGreen, Color.WHITE) {
                closeSectorMarkup()
                Toast.makeText(this@OverlayService, "Разметка сохранена", Toast.LENGTH_SHORT).show()
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(9), dp(6), dp(9), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(4) }
            },
        )
        bar.addView(actionRow)

        val barLp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(6)
        }

        sectorMarkupView = markup
        sectorMarkupBar = bar
        safeAddView(markup, markupLp)
        safeAddView(bar, barLp)
        updateSectorMarkupGroupTabs()
        Toast.makeText(
            this,
            "Перетащите сектора на кнопки или нажмите «✦ Авто»",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun updateSectorMarkupGroupTabs() {
        sectorMarkupGroupButtons.forEach { (g, btn) ->
            val selected = g == sectorMarkupGroup
            btn.background = roundedRect(if (selected) colorPurple else colorNeutral, dp(8).toFloat())
            btn.setTextColor(if (selected) Color.WHITE else colorTextSecondary)
        }
    }

    private fun pauseSectorMarkupToPlay() {
        sectorMarkupBar?.let { safeRemoveView(it) }
        sectorMarkupView?.let { safeRemoveView(it) }
        sectorMarkupBar = null
        sectorMarkupView = null
        sectorMarkupGroupButtons = emptyMap()
        isTargetEditMode.set(false)

        sectorMarkupReturnPill?.let { safeRemoveView(it) }
        val pill = makeActionButton("⊞ Вернуть разметку (${sectorMarkupGroup.title})", colorPurple, Color.WHITE) {
            openSectorMarkup(sectorMarkupGroup)
        }.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = roundedRect(colorPurple, dp(16).toFloat(), colorPurpleBorder, dp(1))
        }
        val lp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(8)
        }
        sectorMarkupReturnPill = pill
        safeAddView(pill, lp)
    }

    private fun runAutoCalibrateCurrentGroup() {
        if (sectorAutoBusy) return
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Включите «Luxin Tap» в Спец. возможностях", Toast.LENGTH_LONG).show()
            return
        }
        val activeGroup = sectorMarkupGroup
        sectorAutoBusy = true

        // Briefly hide markup so the screenshot sees the clean unobstructed game UI
        sectorMarkupView?.visibility = View.INVISIBLE
        sectorMarkupBar?.visibility = View.INVISIBLE
        dotView?.visibility = View.INVISIBLE

        scope.launch {
            try {
                delay(150L)
                val (bmp, err) = kotlinx.coroutines.suspendCancellableCoroutine<Pair<android.graphics.Bitmap?, String?>> { cont ->
                    svc.captureBitmapForCalibration { bitmap, error ->
                        if (cont.isActive) cont.resumeWith(Result.success(bitmap to error))
                    }
                }
                if (bmp == null) {
                    Toast.makeText(this@OverlayService, err ?: "Не удалось распознать экран", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val summary = try {
                    withContext(Dispatchers.Default) {
                        ScreenSectorDetector.detectForGroup(bmp, activeGroup)
                    }
                } finally {
                    bmp.recycle()
                }
                if (summary.detectedSectors.isNotEmpty() || summary.detectedHeights.isNotEmpty()) {
                    SectorStore.applyBatchUpdates(
                        updates = summary.detectedSectors,
                        heightUpdates = summary.detectedHeights,
                        markCalibrated = true,
                    )
                }
                if (summary.measuredLeftInsetPct != null || summary.measuredRightInsetPct != null) {
                    val metrics = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)
                    SectorStore.propagateMeasuredInset(
                        measuredLeftInsetPct = summary.measuredLeftInsetPct,
                        measuredRightInsetPct = summary.measuredRightInsetPct,
                        screenWidth = metrics.width,
                        screenHeight = metrics.height,
                    )
                }
                sectorMarkupView?.setSectors(SectorStore.getSectorsForGroup(activeGroup))

                val msg = if (summary.detectedNames.isNotEmpty()) {
                    "Найдено (${summary.detectedNames.size}): ${summary.detectedNames.joinToString(", ")}"
                } else if (summary.measuredLeftInsetPct != null || summary.measuredRightInsetPct != null) {
                    "Отступы экрана определены — проверьте расположение секторов"
                } else {
                    "Кнопки слоя «${activeGroup.title}» не найдены — откройте нужный экран или перетащите вручную"
                }
                DiagnosticLogStore.log("SECTOR", "Auto-calibrate ${activeGroup.name}: $msg (${"%.1f".format(summary.elapsedMs)}ms)")
                Toast.makeText(this@OverlayService, msg, Toast.LENGTH_LONG).show()
            } finally {
                sectorMarkupView?.visibility = View.VISIBLE
                sectorMarkupBar?.visibility = View.VISIBLE
                dotView?.visibility = View.VISIBLE
                sectorAutoBusy = false
            }
        }
    }

    private fun closeSectorMarkup() {
        sectorMarkupBar?.let { safeRemoveView(it) }
        sectorMarkupView?.let { safeRemoveView(it) }
        sectorMarkupReturnPill?.let { safeRemoveView(it) }
        sectorMarkupBar = null
        sectorMarkupView = null
        sectorMarkupReturnPill = null
        sectorMarkupGroupButtons = emptyMap()
        if (stepPickerView == null) {
            isTargetEditMode.set(false)
        }
    }

    // ------------------------------------------------------------------
    // 3. Target Crosshair Marker (hidden by default; draggable only in edit mode)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun syncTargetMarker() {
        val editing = isTargetEditMode.get() && stepPickerView == null && sectorMarkupView == null
        val overlayVisible = !_isOverlayHidden.value
        val shouldShow = Settings.canDrawOverlays(this) && (editing || (overlayVisible && currentSettings.showTargetMarker))
        if (!shouldShow) {
            removeTargetMarker()
            return
        }

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val sizePx = dp(52)
        val useLiveAim = !editing && currentSettings.autoDetectDialogue && currentSettings.autoAdaptTapPoint && liveAutoTarget != null
        val aimX = if (useLiveAim) liveAutoTarget!!.xPercent else currentSettings.coordXPercent
        val aimY = if (useLiveAim) liveAutoTarget!!.yPercent else currentSettings.coordYPercent
        val (tapX, tapY) = screen.toTapPoint(aimX, aimY)
        val posX = (tapX - sizePx / 2f).roundToInt()
        val posY = (tapY - sizePx / 2f).roundToInt()
        val activelyClicking = engineState == EngineState.AUTO_CLICKING || engineState == EngineState.MANUAL_CLICKING

        val existing = targetView
        val existingLp = targetParams
        if (existing == null || existingLp == null) {
            val marker = CrosshairView(this)
            marker.configure(editing = editing, active = activelyClicking && a11yConnected)
            val lp = createOverlayLayoutParams(width = sizePx, height = sizePx, touchable = editing).apply {
                gravity = Gravity.TOP or Gravity.START
                x = posX
                y = posY
            }
            attachTargetDragListener(marker)
            targetView = marker
            targetParams = lp
            safeAddView(marker, lp)
        } else {
            existing.configure(editing = editing, active = activelyClicking && a11yConnected)
            val touchableFlag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            existingLp.flags = if (editing) existingLp.flags and touchableFlag.inv() else existingLp.flags or touchableFlag
            existingLp.x = posX
            existingLp.y = posY
            safeUpdateViewLayout(existing, existingLp)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachTargetDragListener(marker: CrosshairView) {
        val slop = dp(6)
        marker.setOnTouchListener(object : View.OnTouchListener {
            private var startCenterX = 0f
            private var startCenterY = 0f
            private var touchX = 0f
            private var touchY = 0f
            private var moved = false
            private var lastPctX = currentSettings.coordXPercent
            private var lastPctY = currentSettings.coordYPercent

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                if (!isTargetEditMode.get() || stepPickerView != null) return false
                val lp = targetParams ?: return false
                val sizePx = lp.width.coerceAtLeast(dp(52))
                val screen = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startCenterX = lp.x + sizePx / 2f
                        startCenterY = lp.y + sizePx / 2f
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - touchX
                        val dy = event.rawY - touchY
                        if (abs(dx) > slop || abs(dy) > slop) moved = true
                        val minX = screen.width * ModulePrefs.MIN_COORD_PERCENT
                        val maxX = screen.width * ModulePrefs.MAX_COORD_PERCENT
                        val minY = screen.height * ModulePrefs.MIN_COORD_PERCENT
                        val maxY = screen.height * ModulePrefs.MAX_COORD_PERCENT
                        val cx = (startCenterX + dx).coerceIn(minX, maxX)
                        val cy = (startCenterY + dy).coerceIn(minY, maxY)
                        lp.x = (cx - sizePx / 2f).roundToInt()
                        lp.y = (cy - sizePx / 2f).roundToInt()
                        lastPctX = (cx / screen.width.coerceAtLeast(1)).coerceIn(ModulePrefs.MIN_COORD_PERCENT, ModulePrefs.MAX_COORD_PERCENT)
                        lastPctY = (cy / screen.height.coerceAtLeast(1)).coerceIn(ModulePrefs.MIN_COORD_PERCENT, ModulePrefs.MAX_COORD_PERCENT)
                        safeUpdateViewLayout(v, lp)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            scope.launch { prefs.setCoords(lastPctX, lastPctY) }
                            Toast.makeText(
                                this@OverlayService,
                                "Точка сохранена (${(lastPctX * 100).roundToInt()}%, ${(lastPctY * 100).roundToInt()}%)",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else {
                            setTargetEditMode(false)
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun removeTargetMarker() {
        targetView?.let { safeRemoveView(it) }
        targetView = null
        targetParams = null
    }

    // ------------------------------------------------------------------
    // 4. Clean In-Overlay Settings Card (Tab 1: Автоклик | Tab 2: Пресеты)
    // ------------------------------------------------------------------

    private class PanelControls(
        val statusBadge: TextView,
        val permissionCard: View,
        val permissionText: TextView,
        val tabAutoclickBtn: TextView,
        val tabPresetsBtn: TextView,
        val autoclickContainer: View,
        val presetsContainer: View,
        // Autoclick tab
        val modeChips: Map<UserMode, TextView>,
        val modeHint: TextView,
        val delayLabel: TextView,
        val delaySeek: SeekBar,
        val delayChips: Map<Int, TextView>,
        val pointLabel: TextView,
        val xSeek: SeekBar,
        val ySeek: SeekBar,
        val switchAutoAdapt: Switch,
        val switchShowMarker: Switch,
        val choiceChips: Map<ModulePrefs.ChoiceMode, TextView>,
        // Presets tab
        val presetRunningLabel: TextView,
        val presetStartStopBtn: TextView,
        val presetListContainer: LinearLayout,
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun showSettingsPanel() {
        if (panelView != null) return
        if (!Settings.canDrawOverlays(this)) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val panelWidth = min(dp(312), (screen.width * 0.90f).toInt())
        val maxScrollHeight = (screen.height * 0.72f).toInt().coerceAtLeast(dp(180))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(colorBg, dp(16).toFloat(), colorBorder, dp(1))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(colorGold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val statusBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener { hideSettingsPanel() }
        }
        header.addView(title)
        header.addView(statusBadge)
        header.addView(closeBtn)
        root.addView(header)

        // Two-tab switcher: Автоклик | Пресеты
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val tabAutoclickBtn = makeActionButton("Автоклик", colorGold, colorOnGold) {
            currentPanelTab = PanelTab.AUTOCLICK
            updatePanelUi()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tabPresetsBtn = makeActionButton("Пресеты", colorNeutral, colorTextPrimary) {
            currentPanelTab = PanelTab.PRESETS
            updatePanelUi()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        }
        tabRow.addView(tabAutoclickBtn)
        tabRow.addView(tabPresetsBtn)
        root.addView(tabRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)

        // Permission banner (hidden once ready)
        val permissionCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(Color.parseColor("#FF3B1F22"), dp(10).toFloat(), colorRed, dp(1))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = sectionParams()
        }
        val permissionText = TextView(this).apply {
            setTextColor(Color.parseColor("#FFFFDAD6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        permissionCard.addView(permissionText)
        permissionCard.addView(
            makeActionButton("Открыть настройки", colorGold, colorOnGold) { openAccessibilitySettings() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        content.addView(permissionCard)

        // ---------- TAB 1: AUTOCLICK ----------
        val autoclickContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val modeCard = makeSectionCard()
        modeCard.addView(makeSectionTitle("Режим"))
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        val modeChips = LinkedHashMap<UserMode, TextView>()
        listOf(UserMode.OFF to "Выкл", UserMode.AUTO to "Авто", UserMode.ON to "Вкл").forEachIndexed { idx, (mode, label) ->
            val chip = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener { applyUserMode(mode) }
            }
            modeChips[mode] = chip
            modeRow.addView(chip)
        }
        modeCard.addView(modeRow)
        val modeHint = makeSmallHint("")
        modeCard.addView(modeHint)
        autoclickContainer.addView(modeCard)

        val delayCard = makeSectionCard()
        val delayLabel = makeSectionTitle("Задержка: 100 мс")
        delayCard.addView(delayLabel)
        val delayRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        val delayChips = LinkedHashMap<Int, TextView>()
        listOf(50, 100, 200, 400).forEachIndexed { idx, ms ->
            val chip = TextView(this).apply {
                text = "$ms мс"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener { scope.launch { prefs.setClickDelayMs(ms) } }
            }
            delayChips[ms] = chip
            delayRow.addView(chip)
        }
        delayCard.addView(delayRow)
        val delaySeek = makeSeekBar(
            max = 95,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                delayLabel.text = "Задержка: ${50 + p * 10} мс"
            },
            onStop = { p -> scope.launch { prefs.setClickDelayMs(50 + p * 10) } },
        )
        delayCard.addView(delaySeek)
        autoclickContainer.addView(delayCard)

        val pointCard = makeSectionCard()
        val pointLabel = makeSectionTitle("Точка нажатия")
        pointCard.addView(pointLabel)
        val switchAutoAdapt = addSwitchRow(pointCard, "Автоподстройка точки") { checked ->
            scope.launch { prefs.setAutoAdaptTapPoint(checked) }
        }
        pointCard.addView(
            makeActionButton("◎ Выбрать на экране", colorNeutral, colorGold) {
                hideSettingsPanel()
                setTargetEditMode(true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
            },
        )
        val xSeek = makeSeekBar(
            max = 96,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                pointLabel.text = "Точка нажатия · X ${2 + p}% · Y ${(currentSettings.coordYPercent * 100).roundToInt()}%"
            },
            onStop = { p -> scope.launch { prefs.setCoordXPercent((2 + p) / 100f) } },
        )
        val ySeek = makeSeekBar(
            max = 96,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                pointLabel.text = "Точка нажатия · X ${(currentSettings.coordXPercent * 100).roundToInt()}% · Y ${2 + p}%"
            },
            onStop = { p -> scope.launch { prefs.setCoordYPercent((2 + p) / 100f) } },
        )
        pointCard.addView(makeSmallHint("Горизонталь (X)"))
        pointCard.addView(xSeek)
        pointCard.addView(makeSmallHint("Вертикаль (Y)"))
        pointCard.addView(ySeek)
        val switchShowMarker = addSwitchRow(pointCard, "Показывать метку") { checked ->
            scope.launch { prefs.setShowTargetMarker(checked) }
        }
        pointCard.addView(makeSmallHint("Позиция при выборе"))
        val choiceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        }
        val choiceChips = LinkedHashMap<ModulePrefs.ChoiceMode, TextView>()
        listOf(
            ModulePrefs.ChoiceMode.PICK_LAST to "Нижняя",
            ModulePrefs.ChoiceMode.PICK_FIRST to "Верхняя",
            ModulePrefs.ChoiceMode.IGNORE to "Пауза",
        ).forEachIndexed { idx, (mode, label) ->
            val chip = TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener { scope.launch { prefs.setChoiceMode(mode) } }
            }
            choiceChips[mode] = chip
            choiceRow.addView(chip)
        }
        pointCard.addView(choiceRow)
        autoclickContainer.addView(pointCard)
        content.addView(autoclickContainer)

        // ---------- TAB 2: PRESETS ----------
        val presetsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val runCard = makeSectionCard()
        val presetRunningLabel = TextView(this).apply {
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dp(6))
        }
        val presetStartStopBtn = makeActionButton("▶ Запустить пресет", colorPurple, Color.WHITE) {
            if (engineState == EngineState.MACRO_RUNNING) {
                stopRunningPresetFromOverlay()
            } else {
                startSelectedPresetFromOverlay()
            }
        }
        runCard.addView(presetRunningLabel)
        runCard.addView(presetStartStopBtn)
        presetsContainer.addView(runCard)

        val listCard = makeSectionCard()
        listCard.addView(makeSectionTitle("Сохранённые пресеты"))
        val presetListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        listCard.addView(presetListContainer)
        presetsContainer.addView(listCard)

        val quickAddCard = makeSectionCard()
        quickAddCard.addView(makeSectionTitle("Добавить шаг на экране"))
        val addRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        addRow.addView(
            makeActionButton("+ Тап", colorNeutral, colorGold) {
                val id = MacroStore.getSelectedPreset()?.id
                if (id != null) startVisualStepPicker(id, isSwipe = false)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        addRow.addView(
            makeActionButton("+ Свайп", colorNeutral, colorGold) {
                val id = MacroStore.getSelectedPreset()?.id
                if (id != null) startVisualStepPicker(id, isSwipe = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        quickAddCard.addView(addRow)
        quickAddCard.addView(
            makeActionButton("✎ Шаги и тест в игре", colorPurple, Color.WHITE) {
                hideSettingsPanel()
                showInGameStepsPanel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        quickAddCard.addView(
            makeActionButton("● Живая запись (Shizuku)", colorRed, Color.WHITE) {
                hideSettingsPanel()
                startShizukuLiveRecord(RecordTarget.NewPreset)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        quickAddCard.addView(
            makeActionButton("⊞ Разметка секторов в игре", colorGold, colorOnGold) {
                openSectorMarkup(SectorGroup.HUD)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        quickAddCard.addView(
            makeActionButton("Редактор пресетов", colorCard, colorTextPrimary) {
                openMainApp(openPresetsTab = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        presetsContainer.addView(quickAddCard)
        content.addView(presetsContainer)

        // Footer actions
        val footerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        footerRow.addView(
            makeActionButton("Скрыть", colorNeutral, colorGold) { hideOverlayCompletely() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        footerRow.addView(
            makeActionButton("Приложение", colorCard, colorTextPrimary) {
                openMainApp(openPresetsTab = currentPanelTab == PanelTab.PRESETS)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        footerRow.addView(
            makeActionButton("Закрыть", Color.parseColor("#FF3B2022"), Color.parseColor("#FFFFCDD2")) {
                removeAllOverlayViews()
                stopSelf()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        content.addView(footerRow)

        val boundedScrollContainer = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHSpec = MeasureSpec.makeMeasureSpec(maxScrollHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, maxHSpec)
            }
        }
        boundedScrollContainer.addView(scroll)
        root.addView(boundedScrollContainer)

        val lp = createOverlayLayoutParams(
            width = panelWidth,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply { gravity = Gravity.CENTER }

        panelControls = PanelControls(
            statusBadge = statusBadge,
            permissionCard = permissionCard,
            permissionText = permissionText,
            tabAutoclickBtn = tabAutoclickBtn,
            tabPresetsBtn = tabPresetsBtn,
            autoclickContainer = autoclickContainer,
            presetsContainer = presetsContainer,
            modeChips = modeChips,
            modeHint = modeHint,
            delayLabel = delayLabel,
            delaySeek = delaySeek,
            delayChips = delayChips,
            pointLabel = pointLabel,
            xSeek = xSeek,
            ySeek = ySeek,
            switchAutoAdapt = switchAutoAdapt,
            switchShowMarker = switchShowMarker,
            choiceChips = choiceChips,
            presetRunningLabel = presetRunningLabel,
            presetStartStopBtn = presetStartStopBtn,
            presetListContainer = presetListContainer,
        )
        panelView = root
        panelParams = lp
        isSettingsPanelOpen.set(true)

        safeAddView(root, lp)
        rebuildPresetListInPanel()
        updatePanelUi()
    }

    private fun rebuildPresetListInPanel() {
        val c = panelControls ?: return
        c.presetListContainer.removeAllViews()
        if (presets.isEmpty()) {
            c.presetListContainer.addView(makeSmallHint("Нет пресетов. Создайте в приложении."))
            return
        }
        val activeId = selectedPresetId ?: presets.first().id
        presets.forEachIndexed { idx, preset ->
            val selected = preset.id == activeId
            val item = TextView(this).apply {
                text = "${preset.name}  ·  ${preset.steps.size} шаг."
                setTextColor(if (selected) colorOnGold else colorTextPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = roundedRect(
                    if (selected) colorGold else colorNeutral,
                    dp(8).toFloat(),
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (idx > 0) topMargin = dp(5) }
                setOnClickListener { MacroStore.selectPreset(preset.id) }
            }
            c.presetListContainer.addView(item)
        }
    }

    private fun hideSettingsPanel() {
        panelView?.let { safeRemoveView(it) }
        panelView = null
        panelParams = null
        panelControls = null
        activeSeekBars = 0
        if (stepsPanelView == null) {
            isSettingsPanelOpen.set(false)
        }
    }

    // ------------------------------------------------------------------
    // 4b. In-Game Step Tester, Quick Editor & Shizuku Live Touch Recorder
    // ------------------------------------------------------------------

    private fun showInGameStepsPanel() {
        if (!Settings.canDrawOverlays(this)) return
        hideSettingsPanel()
        closeVisualStepPicker()
        closeSectorMarkup()
        hideInGameStepsPanel()

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val panelWidth = min(dp(344), (screen.width * 0.92f).toInt())
        val maxScrollHeight = (screen.height * 0.72f).toInt().coerceAtLeast(dp(180))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(colorBg, dp(16).toFloat(), colorBorder, dp(1))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            setTextColor(colorGold)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val shizukuBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(7), dp(3), dp(7), dp(3))
            setOnClickListener {
                val st = ShizukuRecorderController.refreshStatus()
                when (st) {
                    ShizukuStatus.NO_PERMISSION -> {
                        ShizukuRecorderController.requestPermission()
                        Toast.makeText(this@OverlayService, "Подтвердите доступ в окне Shizuku", Toast.LENGTH_SHORT).show()
                    }
                    ShizukuStatus.UNAVAILABLE -> {
                        Toast.makeText(this@OverlayService, "Запустите Shizuku для живой записи пальцем", Toast.LENGTH_LONG).show()
                    }
                    else -> {
                        Toast.makeText(this@OverlayService, "Shizuku готов — жмите «●» на шаге для живой записи", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener { hideInGameStepsPanel() }
        }
        header.addView(titleTv)
        header.addView(shizukuBadge)
        header.addView(closeBtn)
        root.addView(header)

        // Top recording actions
        val topActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8); bottomMargin = dp(6) }
        }
        topActions.addView(
            makeActionButton("● Записать новый", colorRed, Color.WHITE) {
                startShizukuLiveRecord(RecordTarget.NewPreset)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        topActions.addView(
            makeActionButton("+ Записать шаг", colorPurple, Color.WHITE) {
                val presetId = MacroStore.getSelectedPreset()?.id
                if (presetId != null) {
                    startShizukuLiveRecord(RecordTarget.AppendToPreset(presetId))
                } else {
                    startShizukuLiveRecord(RecordTarget.NewPreset)
                }
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8), dp(7), dp(8), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        root.addView(topActions)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listContainer)

        val bounded = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHSpec = MeasureSpec.makeMeasureSpec(maxScrollHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, maxHSpec)
            }
        }
        bounded.addView(scroll)
        root.addView(bounded)

        val lp = createOverlayLayoutParams(
            width = panelWidth,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply { gravity = Gravity.CENTER }

        stepsPanelView = root
        stepsListContainer = listContainer
        stepsHeaderTitle = titleTv
        stepsShizukuBadge = shizukuBadge
        isSettingsPanelOpen.set(true)

        safeAddView(root, lp)
        ShizukuRecorderController.refreshStatus()
        updateStepsPanelShizukuBadge()
        rebuildInGameStepsList()
    }

    private fun updateStepsPanelShizukuBadge() {
        val badge = stepsShizukuBadge ?: return
        when (shizukuStatus) {
            ShizukuStatus.READY -> {
                badge.text = "Shizuku ✓"
                badge.background = roundedRect(colorGreen, dp(8).toFloat())
                badge.setTextColor(Color.WHITE)
            }
            ShizukuStatus.RECORDING -> {
                badge.text = "● Запись"
                badge.background = roundedRect(colorRed, dp(8).toFloat())
                badge.setTextColor(Color.WHITE)
            }
            ShizukuStatus.NO_PERMISSION -> {
                badge.text = "Shizuku ?"
                badge.background = roundedRect(colorAmber, dp(8).toFloat())
                badge.setTextColor(Color.WHITE)
            }
            else -> {
                badge.text = "Нет Shizuku"
                badge.background = roundedRect(colorNeutral, dp(8).toFloat())
                badge.setTextColor(colorTextSecondary)
            }
        }
    }

    private fun rebuildInGameStepsList() {
        val container = stepsListContainer ?: return
        val preset = MacroStore.getSelectedPreset()
        stepsHeaderTitle?.text = if (preset != null) "${preset.name} (${preset.steps.size})" else "Нет пресета"
        container.removeAllViews()

        if (preset == null || preset.steps.isEmpty()) {
            container.addView(makeSmallHint("Шагов нет — нажмите «● Записать новый» или «+ Записать шаг»."))
            return
        }

        preset.steps.forEachIndexed { idx, step ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedRect(colorCard, dp(10).toFloat())
                setPadding(dp(9), dp(7), dp(9), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
            }

            val title = TextView(this).apply {
                text = "${idx + 1}. ${step.label.ifBlank { step.type.name }}"
                setTextColor(colorTextPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.DEFAULT_BOLD
            }
            val secName = step.sectorId?.let { SectorStore.getSector(it)?.name }
            val infoStr = buildString {
                when (step.type) {
                    StepType.TAP -> append("Тап")
                    StepType.HOLD -> append("Удерж. ${step.durationMs} мс")
                    StepType.PINCH -> append("Зум ×${step.repeatCount}")
                    StepType.WAIT -> append("Пауза ${step.durationMs} мс")
                    StepType.SWIPE -> {
                        if (step.extraSegments.isNotEmpty() || step.holdEndMs > 0) {
                            append("Ходьба ${step.totalGestureDurationMs()} мс")
                        } else {
                            append("Свайп ${step.durationMs} мс")
                        }
                        if (step.overlayTaps.isNotEmpty()) append(" (+${step.overlayTaps.size})")
                    }
                }
                if (secName != null) append(" · [$secName]")
                if (step.type != StepType.WAIT) append(" · пауза ${step.delayAfterMs} мс")
            }
            val sub = TextView(this).apply {
                text = infoStr
                setTextColor(colorTextSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }

            fun miniBtn(txt: String, bg: Int, fg: Int, weight: Float = 0f, onClick: () -> Unit): TextView =
                TextView(this).apply {
                    text = txt
                    setTextColor(fg)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setPadding(dp(7), dp(5), dp(7), dp(5))
                    background = roundedRect(bg, dp(7).toFloat())
                    layoutParams = if (weight > 0f) {
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
                            marginEnd = dp(4)
                        }
                    } else {
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = dp(4) }
                    }
                    setOnClickListener { onClick() }
                }

            // 1. Test ONLY this step live in-game, then bring panel back!
            btnRow.addView(
                miniBtn("▶ Тест", colorGreen, Color.WHITE, weight = 1f) {
                    val svc = DialogSkipAccessibilityService.instance
                    if (svc == null) {
                        Toast.makeText(this, "Включите «Luxin Tap» в Спец. возможностях", Toast.LENGTH_LONG).show()
                        return@miniBtn
                    }
                    hideInGameStepsPanel()
                    Toast.makeText(this, "Тест шага ${idx + 1}: ${step.label}", Toast.LENGTH_SHORT).show()
                    svc.testSingleStep(preset, idx) {
                        scope.launch {
                            delay(450L)
                            if (!_isOverlayHidden.value && liveRecordPillView == null) {
                                showInGameStepsPanel()
                            }
                        }
                    }
                },
            )
            // 2. Run preset from this step onward
            btnRow.addView(
                miniBtn("▶▶", colorPurple, Color.WHITE) {
                    val svc = DialogSkipAccessibilityService.instance ?: return@miniBtn
                    hideInGameStepsPanel()
                    Toast.makeText(this, "Запуск с шага ${idx + 1}", Toast.LENGTH_SHORT).show()
                    svc.startMacro(preset, startStepIndex = idx)
                },
            )
            // 3. Re-record THIS step with your real finger via Shizuku!
            btnRow.addView(
                miniBtn("● Зап.", colorRed, Color.WHITE, weight = 1f) {
                    startShizukuLiveRecord(
                        RecordTarget.ReplaceStep(
                            presetId = preset.id,
                            stepIndex = idx,
                            originalLabel = step.label,
                            originalDelayAfterMs = step.delayAfterMs,
                        ),
                    )
                },
            )
            // 4. Quick inline timing adjust (-200 / +200 ms)
            val adjustsHold = (step.type == StepType.SWIPE && step.holdEndMs > 0) ||
                step.type == StepType.HOLD || step.type == StepType.WAIT
            btnRow.addView(
                miniBtn("−200", colorNeutral, colorTextPrimary) {
                    tweakStepTiming(preset.id, idx, deltaMs = -200, adjustHold = adjustsHold)
                },
            )
            btnRow.addView(
                miniBtn("+200", colorNeutral, colorTextPrimary) {
                    tweakStepTiming(preset.id, idx, deltaMs = +200, adjustHold = adjustsHold)
                },
            )
            // 5. Delete step
            btnRow.addView(
                miniBtn("✕", Color.parseColor("#FF3B2022"), Color.parseColor("#FFFFCDD2")) {
                    MacroStore.deleteStepAt(preset.id, idx)
                }.apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
                },
            )

            card.addView(title)
            card.addView(sub)
            card.addView(btnRow)
            container.addView(card)
        }
    }

    private fun tweakStepTiming(presetId: String, stepIndex: Int, deltaMs: Int, adjustHold: Boolean) {
        MacroStore.updateStepAt(presetId, stepIndex) { st ->
            when {
                st.type == StepType.WAIT || st.type == StepType.HOLD ->
                    st.copy(durationMs = (st.durationMs + deltaMs).coerceIn(100, 30_000))
                st.type == StepType.SWIPE && adjustHold ->
                    st.copy(holdEndMs = (st.holdEndMs + deltaMs).coerceIn(0, 30_000))
                else ->
                    st.copy(delayAfterMs = (st.delayAfterMs + deltaMs).coerceIn(50, 20_000))
            }
        }
        val kind = if (adjustHold) "Длительность" else "Пауза"
        val sign = if (deltaMs > 0) "+$deltaMs" else "$deltaMs"
        Toast.makeText(this, "$kind: $sign мс", Toast.LENGTH_SHORT).show()
    }

    private fun hideInGameStepsPanel() {
        stepsPanelView?.let { safeRemoveView(it) }
        stepsPanelView = null
        stepsListContainer = null
        stepsHeaderTitle = null
        stepsShizukuBadge = null
        if (panelView == null) {
            isSettingsPanelOpen.set(false)
        }
    }

    private fun startShizukuLiveRecord(target: RecordTarget) {
        if (!Settings.canDrawOverlays(this)) return
        DialogSkipAccessibilityService.instance?.stopMacro("start_recording")
        hideSettingsPanel()
        hideInGameStepsPanel()
        closeVisualStepPicker()
        closeSectorMarkup()

        activeRecordTarget = target
        ShizukuRecorderController.startRecording(this) { ok, err ->
            scope.launch {
                if (!ok) {
                    activeRecordTarget = null
                    Toast.makeText(this@OverlayService, err ?: "Не удалось начать запись Shizuku", Toast.LENGTH_LONG).show()
                    showInGameStepsPanel()
                } else {
                    showLiveRecorderPill(target)
                    val hint = when (target) {
                        is RecordTarget.ReplaceStep -> "Выполните шаг пальцем в игре, затем нажмите «✓ Сохранить»"
                        else -> "Запись идёт — играйте как обычно, затем нажмите «✓ Сохранить»"
                    }
                    Toast.makeText(this@OverlayService, hint, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showLiveRecorderPill(target: RecordTarget) {
        removeLiveRecorderPill()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colorBg, dp(16).toFloat(), colorRed, dp(2))
            setPadding(dp(10), dp(6), dp(8), dp(6))
        }
        val statusTv = TextView(this).apply {
            text = "● 0.0с · 0"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, dp(8), 0)
        }
        bar.addView(statusTv)
        bar.addView(
            makeActionButton("✓ Сохранить", colorGreen, Color.WHITE) {
                finishShizukuLiveRecord(save = true)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(9), dp(5), dp(9), dp(5))
            },
        )
        bar.addView(
            makeActionButton("✕", colorNeutral, colorTextPrimary) {
                finishShizukuLiveRecord(save = false)
            }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(5) }
            },
        )

        val lp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(4)
        }
        liveRecordPillView = bar
        liveRecordLabel = statusTv
        safeAddView(bar, lp)

        liveRecordTimerJob?.cancel()
        liveRecordTimerJob = scope.launch {
            val prefix = if (target is RecordTarget.ReplaceStep) "● Шаг ${target.stepIndex + 1} · " else "● "
            while (isActive && liveRecordPillView != null) {
                val info = ShizukuRecorderController.liveInfo.value
                val sec = if (info.startedAtElapsedMs > 0L) {
                    (SystemClock.elapsedRealtime() - info.startedAtElapsedMs) / 1000f
                } else {
                    0f
                }
                liveRecordLabel?.text = "${prefix}${"%.1f".format(sec)}с · ${info.completedGestures}"
                delay(150L)
            }
        }
    }

    private fun finishShizukuLiveRecord(save: Boolean) {
        val target = activeRecordTarget
        activeRecordTarget = null
        removeLiveRecorderPill()

        if (!save || target == null) {
            ShizukuRecorderController.cancelRecording()
            Toast.makeText(this, "Запись отменена", Toast.LENGTH_SHORT).show()
            showInGameStepsPanel()
            return
        }

        val recorded = ShizukuRecorderController.stopRecordingAndCompile(labelPrefix = "Запись")
        if (recorded.isEmpty()) {
            Toast.makeText(this, "Касаний не записано — попробуйте ещё раз", Toast.LENGTH_SHORT).show()
            showInGameStepsPanel()
            return
        }

        when (target) {
            is RecordTarget.ReplaceStep -> {
                val updated = if (recorded.size == 1) {
                    val only = recorded.first()
                    listOf(
                        only.copy(
                            label = target.originalLabel.ifBlank { only.label },
                            delayAfterMs = target.originalDelayAfterMs,
                            sectorId = null,
                        ),
                    )
                } else {
                    recorded
                }
                MacroStore.replaceStepAt(target.presetId, target.stepIndex, updated)
                Toast.makeText(
                    this,
                    "Шаг ${target.stepIndex + 1} перезаписан (${updated.first().totalGestureDurationMs()} мс)",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            is RecordTarget.AppendToPreset -> {
                MacroStore.appendSteps(target.presetId, recorded)
                Toast.makeText(this, "Добавлено шагов: ${recorded.size}", Toast.LENGTH_SHORT).show()
            }
            is RecordTarget.NewPreset -> {
                val num = MacroStore.presets.value.size + 1
                val created = MacroPreset(
                    id = UUID.randomUUID().toString(),
                    name = "Запись #$num",
                    repeatRuns = 1,
                    steps = recorded,
                )
                MacroStore.upsertPreset(created)
                MacroStore.selectPreset(created.id)
                Toast.makeText(this, "Создан пресет «${created.name}» (${recorded.size} шаг.)", Toast.LENGTH_SHORT).show()
            }
        }
        showInGameStepsPanel()
    }

    private fun removeLiveRecorderPill() {
        liveRecordTimerJob?.cancel()
        liveRecordTimerJob = null
        liveRecordPillView?.let { safeRemoveView(it) }
        liveRecordPillView = null
        liveRecordLabel = null
    }

    private fun updatePanelUi() {
        val c = panelControls ?: return
        updatingPanelUi = true
        try {
            c.statusBadge.text = when {
                !a11yConnected -> "Нет доступа"
                engineState == EngineState.MACRO_RUNNING -> "Пресет"
                engineState == EngineState.AUTO_CLICKING || engineState == EngineState.MANUAL_CLICKING -> "Активно"
                engineState == EngineState.WATCHING -> "Ожидание"
                else -> "Пауза"
            }
            c.statusBadge.background = roundedRect(
                when {
                    !a11yConnected -> colorRed
                    engineState == EngineState.MACRO_RUNNING -> colorPurple
                    engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> colorCyan
                    engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> colorYellowActive
                    engineState == EngineState.AUTO_CLICKING || engineState == EngineState.MANUAL_CLICKING -> colorGreen
                    engineState == EngineState.WATCHING -> colorAmber
                    else -> colorNeutral
                },
                dp(8).toFloat(),
            )
            c.statusBadge.setTextColor(Color.WHITE)

            // Tab styling
            val isAutoTab = currentPanelTab == PanelTab.AUTOCLICK
            c.tabAutoclickBtn.background = roundedRect(if (isAutoTab) colorGold else colorNeutral, dp(8).toFloat())
            c.tabAutoclickBtn.setTextColor(if (isAutoTab) colorOnGold else colorTextPrimary)
            c.tabPresetsBtn.background = roundedRect(if (!isAutoTab) colorPurple else colorNeutral, dp(8).toFloat())
            c.tabPresetsBtn.setTextColor(if (!isAutoTab) Color.WHITE else colorTextPrimary)
            c.autoclickContainer.visibility = if (isAutoTab) View.VISIBLE else View.GONE
            c.presetsContainer.visibility = if (!isAutoTab) View.VISIBLE else View.GONE

            val needA11y = !a11yConnected
            val needRefresh = a11yConnected && isAutoTab && currentSettings.autoDetectDialogue && !canTakeScreenshot
            c.permissionCard.visibility = if (needA11y || needRefresh) View.VISIBLE else View.GONE
            if (needA11y) {
                c.permissionText.text = "Включите «Luxin Tap» в разделе Спец. возможности."
            } else if (needRefresh) {
                c.permissionText.text = "Для режима «Авто» выключите и снова включите «Luxin Tap» в Спец. возможностях."
            }

            // Autoclick controls
            val activeMode = currentUserMode()
            c.modeChips.forEach { (mode, chip) ->
                val selected = mode == activeMode && engineState != EngineState.MACRO_RUNNING
                val bg = when {
                    !selected -> colorNeutral
                    mode == UserMode.OFF -> Color.parseColor("#FF585666")
                    mode == UserMode.AUTO -> colorAmber
                    else -> colorGreen
                }
                chip.background = roundedRect(bg, dp(8).toFloat())
                chip.setTextColor(if (selected) Color.WHITE else colorTextSecondary)
            }
            c.modeHint.text = when (activeMode) {
                UserMode.OFF -> "Короткий тап по точке меняет режим, удержание — настройки"
                UserMode.AUTO -> "Автоматически запускается и останавливается сам"
                UserMode.ON -> "Постоянные нажатия в выбранную точку"
            }

            val s = currentSettings
            c.delayLabel.text = "Задержка: ${s.clickDelayMs} мс"
            if (activeSeekBars == 0) {
                c.delaySeek.progress = ((s.clickDelayMs - 50) / 10).coerceIn(0, c.delaySeek.max)
            }
            c.delayChips.forEach { (ms, chip) ->
                val selected = s.clickDelayMs == ms
                chip.background = roundedRect(if (selected) colorGold else colorNeutral, dp(8).toFloat())
                chip.setTextColor(if (selected) colorOnGold else colorTextPrimary)
            }

            val xPct = (s.coordXPercent * 100).roundToInt()
            val yPct = (s.coordYPercent * 100).roundToInt()
            c.pointLabel.text = "Точка нажатия · X $xPct% · Y $yPct%"
            if (activeSeekBars == 0) {
                c.xSeek.progress = (xPct - 2).coerceIn(0, c.xSeek.max)
                c.ySeek.progress = (yPct - 2).coerceIn(0, c.ySeek.max)
            }
            c.switchAutoAdapt.isChecked = s.autoAdaptTapPoint
            c.switchShowMarker.isChecked = s.showTargetMarker
            c.choiceChips.forEach { (mode, chip) ->
                val selected = s.choiceMode == mode
                chip.background = roundedRect(if (selected) colorGold else colorNeutral, dp(8).toFloat())
                chip.setTextColor(if (selected) colorOnGold else colorTextPrimary)
            }

            // Presets controls
            val prog = macroProgress
            val isMacro = engineState == EngineState.MACRO_RUNNING
            if (isMacro && prog != null) {
                c.presetRunningLabel.text = "Выполняется: ${prog.presetName} · шаг ${prog.stepIndex}/${prog.totalSteps}"
                c.presetStartStopBtn.text = "■ Остановить"
                c.presetStartStopBtn.background = roundedRect(colorRed, dp(8).toFloat())
            } else {
                val sel = MacroStore.getSelectedPreset()
                c.presetRunningLabel.text = if (sel != null) {
                    "Выбран: ${sel.name} (${sel.steps.size} шаг.) · тап по точке остановит выполнение"
                } else {
                    "Выберите или создайте пресет"
                }
                c.presetStartStopBtn.text = "▶ Запустить пресет"
                c.presetStartStopBtn.background = roundedRect(colorPurple, dp(8).toFloat())
            }
        } finally {
            updatingPanelUi = false
        }
    }

    // ------------------------------------------------------------------
    // Positioning & rotation
    // ------------------------------------------------------------------

    private fun computeDefaultDotPosition(screen: ScreenMetrics): Pair<Int, Int> {
        val dotSize = dp(34)
        return if (screen.isLandscape) {
            val centerX = (screen.width * 0.272f + screen.height * 0.088f).roundToInt()
            val centerY = (screen.height * 0.054f).roundToInt()
            val x = (centerX - dotSize / 2).coerceIn(0, (screen.width - dotSize).coerceAtLeast(0))
            val y = (centerY - dotSize / 2).coerceAtLeast(dp(4))
            x to y
        } else {
            val x = (screen.width - dotSize - dp(12)).coerceAtLeast(0)
            val y = (screen.height * 0.14f).roundToInt().coerceAtLeast(dp(24))
            x to y
        }
    }

    private fun onScreenGeometryChanged() {
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        dotView?.let { v ->
            dotParams?.let { lp ->
                if (!userDraggedDot) {
                    val (dx, dy) = computeDefaultDotPosition(screen)
                    lp.x = dx
                    lp.y = dy
                } else {
                    val size = lp.width.coerceAtLeast(dp(34))
                    val maxX = (screen.width - size).coerceAtLeast(0)
                    val maxY = (screen.height - size).coerceAtLeast(0)
                    lp.x = lp.x.coerceIn(0, maxX)
                    lp.y = lp.y.coerceIn(0, maxY)
                }
                safeUpdateViewLayout(v, lp)
            }
        }
        syncTargetMarker()
        if (sectorMarkupView != null) {
            val activeGroup = sectorMarkupGroup
            openSectorMarkup(activeGroup)
        }
        if (panelView != null) {
            hideSettingsPanel()
            showSettingsPanel()
        }
    }

    private fun removeAllOverlayViews() {
        hideSettingsPanel()
        hideInGameStepsPanel()
        removeLiveRecorderPill()
        closeVisualStepPicker()
        closeSectorMarkup()
        removeTargetMarker()
        dotView?.let { safeRemoveView(it) }
        dotView = null
        dotParams = null
    }

    // ------------------------------------------------------------------
    // WindowManager & UI builder helpers
    // ------------------------------------------------------------------

    private fun createOverlayLayoutParams(width: Int, height: Int, touchable: Boolean): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!touchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return WindowManager.LayoutParams(width, height, type, flags, PixelFormat.TRANSLUCENT).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun safeAddView(view: View, lp: WindowManager.LayoutParams) {
        try {
            windowManager.addView(view, lp)
        } catch (t: Throwable) {
            DiagnosticLogStore.error(TAG, "addView failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun safeUpdateViewLayout(view: View, lp: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        try {
            windowManager.updateViewLayout(view, lp)
        } catch (_: Throwable) {
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        }
    }

    private fun makeSectionCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedRect(colorCard, dp(10).toFloat())
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = sectionParams()
    }

    private fun sectionParams(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { bottomMargin = dp(8) }

    private fun makeSectionTitle(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(colorTextPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
    }

    private fun makeActionButton(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = roundedRect(bg, dp(8).toFloat())
            setOnClickListener { onClick() }
        }

    private fun makeSmallHint(textValue: String): TextView = TextView(this).apply {
        text = textValue
        setTextColor(colorTextSecondary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setPadding(0, dp(4), 0, 0)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeSeekBar(
        max: Int,
        onProgress: (progress: Int, fromUser: Boolean) -> Unit,
        onStop: (progress: Int) -> Unit,
    ): SeekBar = SeekBar(this).apply {
        this.max = max
        val goldTint = ColorStateList.valueOf(colorGold)
        progressTintList = goldTint
        thumbTintList = goldTint
        progressBackgroundTintList = ColorStateList.valueOf(colorNeutral)
        setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                v.parent?.requestDisallowInterceptTouchEvent(true)
            }
            false
        }
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                onProgress(progress, fromUser)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                activeSeekBars++
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                activeSeekBars = (activeSeekBars - 1).coerceAtLeast(0)
                onStop(seekBar?.progress ?: 0)
            }
        })
    }

    private fun addSwitchRow(parent: LinearLayout, label: String, onToggle: (Boolean) -> Unit): Switch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(3))
        }
        val tv = TextView(this).apply {
            text = label
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(this).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colorGold, Color.parseColor("#FFB5AEA0")),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#88D3BC8E"), colorNeutral),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingPanelUi) onToggle(isChecked)
            }
        }
        row.addView(tv)
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun roundedRect(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeColor != null && strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    // ------------------------------------------------------------------
    // Custom Views: Crosshair & Full-screen Tap/Swipe Step Picker
    // ------------------------------------------------------------------

    private inner class CrosshairView(context: Context) : View(context) {
        private var editing = false
        private var active = false
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun configure(editing: Boolean, active: Boolean) {
            this.editing = editing
            this.active = active
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = (min(width, height) / 2f) - dp(4)
            val mainColor = when {
                editing -> colorGold
                active -> Color.parseColor("#FF66BB6A")
                else -> Color.parseColor("#FFD3BC8E")
            }
            fillPaint.color = mainColor
            fillPaint.alpha = if (editing) 70 else 28
            canvas.drawCircle(cx, cy, radius, fillPaint)

            ringPaint.color = mainColor
            ringPaint.alpha = if (editing) 255 else 170
            ringPaint.strokeWidth = dp(if (editing) 3 else 2).toFloat()
            canvas.drawCircle(cx, cy, radius, ringPaint)

            val tick = dp(6).toFloat()
            canvas.drawLine(cx - radius - dp(2), cy, cx - radius + tick, cy, ringPaint)
            canvas.drawLine(cx + radius - tick, cy, cx + radius + dp(2), cy, ringPaint)
            canvas.drawLine(cx, cy - radius - dp(2), cx, cy - radius + tick, ringPaint)
            canvas.drawLine(cx, cy + radius - tick, cx, cy + radius + dp(2), ringPaint)

            dotPaint.color = if (editing) Color.WHITE else mainColor
            dotPaint.alpha = if (editing) 255 else 210
            canvas.drawCircle(cx, cy, dp(3).toFloat(), dotPaint)
        }
    }

    /**
     * Full-screen translucent canvas allowing the user to visually place a Tap point (A)
     * or a Swipe arrow (A -> B) directly over any game screen.
     */
    private inner class StepPickerOverlayView(
        context: Context,
        private val isSwipe: Boolean,
    ) : View(context) {
        var x1Pct: Float = if (isSwipe) 0.35f else 0.50f
        var y1Pct: Float = if (isSwipe) 0.65f else 0.50f
        var x2Pct: Float = 0.65f
        var y2Pct: Float = 0.45f

        private var activeHandle = 0 // 1 = A, 2 = B
        private val handleRadius = dp(24).toFloat()

        private val scrimPaint = Paint().apply { color = Color.parseColor("#33000000") }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorGold
            strokeWidth = dp(3).toFloat()
            style = Paint.Style.STROKE
        }
        private val fillA = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorGold }
        private val fillB = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorPurple }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorOnGold
            textSize = dp(14).toFloat()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(11).toFloat()
            textAlign = Paint.Align.CENTER
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

            val ax = x1Pct * width
            val ay = y1Pct * height

            if (isSwipe) {
                val bx = x2Pct * width
                val by = y2Pct * height
                canvas.drawLine(ax, ay, bx, by, linePaint)
                // Arrowhead near B
                val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
                val tipX = bx - cos(angle).toFloat() * handleRadius
                val tipY = by - sin(angle).toFloat() * handleRadius
                val arrowLen = dp(12).toFloat()
                canvas.drawLine(
                    tipX,
                    tipY,
                    tipX - cos(angle - 0.5).toFloat() * arrowLen,
                    tipY - sin(angle - 0.5).toFloat() * arrowLen,
                    linePaint,
                )
                canvas.drawLine(
                    tipX,
                    tipY,
                    tipX - cos(angle + 0.5).toFloat() * arrowLen,
                    tipY - sin(angle + 0.5).toFloat() * arrowLen,
                    linePaint,
                )

                // Draw handle B
                canvas.drawCircle(bx, by, handleRadius, fillB)
                canvas.drawCircle(bx, by, handleRadius, ringPaint)
                textPaint.color = Color.WHITE
                canvas.drawText("B", bx, by + dp(5), textPaint)
                canvas.drawText("${(x2Pct * 100).roundToInt()}%, ${(y2Pct * 100).roundToInt()}%", bx, by + handleRadius + dp(14), labelPaint)
            }

            // Draw handle A
            canvas.drawCircle(ax, ay, handleRadius, fillA)
            canvas.drawCircle(ax, ay, handleRadius, ringPaint)
            textPaint.color = colorOnGold
            canvas.drawText(if (isSwipe) "A" else "◎", ax, ay + dp(5), textPaint)
            canvas.drawText("${(x1Pct * 100).roundToInt()}%, ${(y1Pct * 100).roundToInt()}%", ax, ay + handleRadius + dp(14), labelPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (width <= 0 || height <= 0) return false
            val tx = event.x
            val ty = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val distA = kotlin.math.hypot((tx - x1Pct * width).toDouble(), (ty - y1Pct * height).toDouble())
                    if (isSwipe) {
                        val distB = kotlin.math.hypot((tx - x2Pct * width).toDouble(), (ty - y2Pct * height).toDouble())
                        activeHandle = if (distB < distA) 2 else 1
                    } else {
                        activeHandle = 1
                    }
                    updateHandle(tx, ty)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    updateHandle(tx, ty)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activeHandle = 0
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateHandle(px: Float, py: Float) {
            val pctX = (px / width).coerceIn(0.02f, 0.98f)
            val pctY = (py / height).coerceIn(0.02f, 0.98f)
            if (activeHandle == 2) {
                x2Pct = pctX
                y2Pct = pctY
            } else {
                x1Pct = pctX
                y1Pct = pctY
            }
            invalidate()
        }
    }

    /**
     * Full-screen interactive sector markup canvas displayed directly over the live game.
     * Shows draggable labeled boxes/circles for the active [SectorGroup] so users can visually
     * align or auto-calibrate every button on their phone.
     */
    private inner class SectorMarkupOverlayView(
        context: Context,
        private val onCommitGeometry: (sectorId: String, cx: Float, cy: Float, h: Float) -> Unit,
    ) : View(context) {

        private var items: MutableList<ScreenSector> = mutableListOf()
        private var draggingIndex: Int = -1
        private var dragHandleMode: Int = 0 // 0 = move center, 1 = resize SLIDER_V top (+), 2 = resize SLIDER_V bottom (-)
        private var dragOffsetX: Float = 0f
        private var dragOffsetY: Float = 0f

        private val scrimPaint = Paint().apply { color = Color.parseColor("#2B000000") }
        private val boxFillDefault = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38D3BC8E")
            style = Paint.Style.FILL
        }
        private val boxFillCalibrated = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3866BB6A")
            style = Paint.Style.FILL
        }
        private val boxFillActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#557E57C2")
            style = Paint.Style.FILL
        }
        private val strokeDefault = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorGold
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val strokeCalibrated = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF66BB6A")
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val strokeActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
        }
        private val dashedStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF4DD0E1")
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(8).toFloat(), dp(5).toFloat()), 0f)
        }
        private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC18171E")
            style = Paint.Style.FILL
        }
        private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(11).toFloat()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val coordTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colorGold
            textSize = dp(10).toFloat()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val tmpRect = RectF()

        fun setSectors(list: List<ScreenSector>) {
            items = list.toMutableList()
            draggingIndex = -1
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

            val wF = width.toFloat().coerceAtLeast(1f)
            val hF = height.toFloat().coerceAtLeast(1f)
            val corner = dp(10).toFloat()

            items.forEachIndexed { idx, sector ->
                val isDragging = idx == draggingIndex
                val cx = sector.cx * wF
                val cy = sector.cy * hF
                val halfW = (sector.w * wF) / 2f
                val halfH = (sector.h * hF) / 2f

                val fill = when {
                    isDragging -> boxFillActive
                    sector.calibrated -> boxFillCalibrated
                    else -> boxFillDefault
                }
                val stroke = when {
                    isDragging -> strokeActive
                    sector.style == SectorVisualStyle.PINCH_ZONE -> dashedStroke
                    sector.calibrated -> strokeCalibrated
                    else -> strokeDefault
                }

                when (sector.style) {
                    SectorVisualStyle.JOYSTICK -> {
                        val radius = min(halfW, halfH).coerceAtLeast(dp(36).toFloat())
                        canvas.drawCircle(cx, cy, radius, fill)
                        canvas.drawCircle(cx, cy, radius, stroke)
                        // Directional cross inside joystick
                        canvas.drawLine(cx - radius * 0.45f, cy, cx + radius * 0.45f, cy, stroke)
                        canvas.drawLine(cx, cy - radius * 0.45f, cx, cy + radius * 0.45f, stroke)
                        canvas.drawCircle(cx, cy, dp(5).toFloat(), centerDotPaint)
                    }
                    SectorVisualStyle.SLIDER_V -> {
                        tmpRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                        canvas.drawRoundRect(tmpRect, corner, corner, fill)
                        canvas.drawRoundRect(tmpRect, corner, corner, stroke)

                        val topY = cy - halfH
                        val botY = cy + halfH
                        val handleR = dp(10).toFloat()
                        // Vertical slider track + upward swipe arrow (exact start -> end)
                        val swipeStartY = cy + sector.h * hF * 0.25f
                        val swipeEndY = cy - sector.h * hF * 0.36f
                        canvas.drawLine(cx, topY + handleR, cx, botY - handleR, stroke)
                        canvas.drawLine(cx, swipeStartY, cx, swipeEndY, strokeActive)
                        val arr = dp(6).toFloat()
                        canvas.drawLine(cx, swipeEndY, cx - arr, swipeEndY + arr, strokeActive)
                        canvas.drawLine(cx, swipeEndY, cx + arr, swipeEndY + arr, strokeActive)

                        // Top `+` and bottom `-` draggable resize handles
                        canvas.drawCircle(cx, topY, handleR, labelBgPaint)
                        canvas.drawCircle(cx, topY, handleR, stroke)
                        canvas.drawText("+", cx, topY + dp(4), labelTextPaint)

                        canvas.drawCircle(cx, botY, handleR, labelBgPaint)
                        canvas.drawCircle(cx, botY, handleR, stroke)
                        canvas.drawText("−", cx, botY + dp(4), labelTextPaint)
                    }
                    SectorVisualStyle.PINCH_ZONE -> {
                        tmpRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                        canvas.drawRoundRect(tmpRect, corner, corner, fill)
                        canvas.drawRoundRect(tmpRect, corner, corner, stroke)
                        // Diagonal pinch-out arrows (top-left & bottom-right)
                        val spanX = halfW * 0.65f
                        val spanY = halfH * 0.50f
                        canvas.drawLine(cx - spanX * 0.25f, cy - spanY * 0.25f, cx - spanX, cy - spanY, strokeDefault)
                        canvas.drawLine(cx + spanX * 0.25f, cy + spanY * 0.25f, cx + spanX, cy + spanY, strokeDefault)
                        canvas.drawCircle(cx - spanX, cy - spanY, dp(5).toFloat(), centerDotPaint)
                        canvas.drawCircle(cx + spanX, cy + spanY, dp(5).toFloat(), centerDotPaint)
                    }
                    SectorVisualStyle.BOX -> {
                        tmpRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                        canvas.drawRoundRect(tmpRect, corner, corner, fill)
                        canvas.drawRoundRect(tmpRect, corner, corner, stroke)
                        canvas.drawCircle(cx, cy, dp(3).toFloat(), centerDotPaint)
                    }
                }

                // Crisp readable pill label
                val tag = if (sector.calibrated) "✓ ${sector.name}" else sector.name
                val textW = labelTextPaint.measureText(tag)
                val padX = dp(7).toFloat()
                val pillH = dp(18).toFloat()
                val labelY = when (sector.style) {
                    SectorVisualStyle.PINCH_ZONE -> cy
                    SectorVisualStyle.SLIDER_V -> (cy - halfH - dp(20)).coerceAtLeast(pillH + dp(4))
                    else -> (cy - halfH - dp(10)).coerceAtLeast(pillH + dp(4))
                }
                val labelCx = (cx).coerceIn(textW / 2f + padX + dp(4), wF - textW / 2f - padX - dp(4))
                tmpRect.set(labelCx - textW / 2f - padX, labelY - pillH / 2f, labelCx + textW / 2f + padX, labelY + pillH / 2f)
                canvas.drawRoundRect(tmpRect, dp(6).toFloat(), dp(6).toFloat(), labelBgPaint)
                canvas.drawText(tag, labelCx, labelY + dp(4), labelTextPaint)

                if (isDragging) {
                    val coords = "${(sector.cx * 100).roundToInt()}%, ${(sector.cy * 100).roundToInt()}%"
                    canvas.drawText(coords, labelCx, labelY - pillH / 2f - dp(4), coordTextPaint)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (width <= 0 || height <= 0 || items.isEmpty()) return false
            val tx = event.x
            val ty = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Prefer a sector whose bounding box contains the touch; otherwise pick nearest within generous radius
                    var hitIdx = -1
                    var bestDist = Double.MAX_VALUE
                    items.forEachIndexed { idx, s ->
                        val cx = s.cx * width
                        val cy = s.cy * height
                        val hw = (s.w * width) / 2f + dp(14)
                        val hh = (s.h * height) / 2f + dp(14)
                        val dist = kotlin.math.hypot((tx - cx).toDouble(), (ty - cy).toDouble())
                        val inside = abs(tx - cx) <= hw && abs(ty - cy) <= hh
                        if (inside && dist < bestDist) {
                            bestDist = dist
                            hitIdx = idx
                        }
                    }
                    if (hitIdx < 0) {
                        items.forEachIndexed { idx, s ->
                            val dist = kotlin.math.hypot((tx - s.cx * width).toDouble(), (ty - s.cy * height).toDouble())
                            if (dist < dp(72) && dist < bestDist) {
                                bestDist = dist
                                hitIdx = idx
                            }
                        }
                    }
                    if (hitIdx >= 0) {
                        val s = items[hitIdx]
                        draggingIndex = hitIdx
                        dragHandleMode = 0
                        if (s.style == SectorVisualStyle.SLIDER_V) {
                            val topY = (s.cy - s.h / 2f) * height
                            val botY = (s.cy + s.h / 2f) * height
                            val handleHit = dp(24).toFloat()
                            if (abs(ty - topY) <= handleHit) {
                                dragHandleMode = 1
                            } else if (abs(ty - botY) <= handleHit) {
                                dragHandleMode = 2
                            }
                        }
                        dragOffsetX = tx - s.cx * width
                        dragOffsetY = ty - s.cy * height
                        invalidate()
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (draggingIndex in items.indices) {
                        val s = items[draggingIndex]
                        if (s.style == SectorVisualStyle.SLIDER_V && dragHandleMode != 0) {
                            val curTop = s.cy - s.h / 2f
                            val curBot = s.cy + s.h / 2f
                            val touchY = (ty / height).coerceIn(0.08f, 0.92f)
                            val newTop = if (dragHandleMode == 1) touchY.coerceAtMost(curBot - 0.12f) else curTop
                            val newBot = if (dragHandleMode == 2) touchY.coerceAtLeast(curTop + 0.12f) else curBot
                            val newH = (newBot - newTop).coerceIn(0.12f, 0.58f)
                            val newCy = ((newTop + newBot) / 2f).coerceIn(0.08f, 0.92f)
                            items[draggingIndex] = s.copy(cy = newCy, h = newH, calibrated = true)
                        } else {
                            val newCx = ((tx - dragOffsetX) / width).coerceIn(0.02f, 0.98f)
                            val newCy = ((ty - dragOffsetY) / height).coerceIn(0.02f, 0.98f)
                            items[draggingIndex] = s.copy(cx = newCx, cy = newCy, calibrated = true)
                        }
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (draggingIndex in items.indices) {
                        val moved = items[draggingIndex]
                        onCommitGeometry(moved.id, moved.cx, moved.cy, moved.h)
                        draggingIndex = -1
                        dragHandleMode = 0
                        invalidate()
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }
    }

    // ------------------------------------------------------------------
    // Notification
    // ------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.overlay_notification_title),
                NotificationManager.IMPORTANCE_LOW,
            )
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun startAsForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggle = PendingIntent.getService(
            this,
            1,
            Intent(this, OverlayService::class.java).setAction(ACTION_TOGGLE_ENABLED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggleVis = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayService::class.java).setAction(ACTION_TOGGLE_VISIBILITY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, OverlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val prog = macroProgress
        val statusText = when {
            engineState == EngineState.MACRO_RUNNING && prog != null ->
                "Пресет «${prog.presetName}» · шаг ${prog.stepIndex}/${prog.totalSteps}"
            !currentSettings.enabled -> "Выключено"
            engineState == EngineState.AUTO_CLICKING -> "Авто · активно (${currentSettings.clickDelayMs} мс)"
            engineState == EngineState.WATCHING -> "Авто · ожидание"
            else -> "Включено (${currentSettings.clickDelayMs} мс)"
        }
        val modeBtn = when {
            engineState == EngineState.MACRO_RUNNING -> "Стоп"
            currentUserMode() == UserMode.OFF -> "Авто"
            currentUserMode() == UserMode.AUTO -> "Вкл"
            else -> "Выкл"
        }
        val visLabel = if (_isOverlayHidden.value) "Показать" else "Скрыть"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(0, modeBtn, toggle)
            .addAction(0, visLabel, toggleVis)
            .addAction(0, "Закрыть", stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
