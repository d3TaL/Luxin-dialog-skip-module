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
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService.EngineState
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.vision.DialogueHudDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Minimalist floating overlay for Luxin Tap:
 * - Single sleek floating dot (docked neatly in the top bar in landscape):
 *   • Short tap: cycles mode (Выкл → Авто → Вкл → Выкл)
 *   • Long press: opens floating settings (mode, delay, tap point adjustment)
 *   • Drag: moves freely anywhere on screen
 * - Tap target ring is hidden by default and only shown when enabled or while positioning ◎.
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

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private enum class UserMode {
        OFF,
        AUTO,
        ON,
    }

    // Luxin dark-gold palette
    private val colorBg = Color.parseColor("#ED18171E")
    private val colorCard = Color.parseColor("#FF24232D")
    private val colorTextPrimary = Color.parseColor("#FFECE5D8")
    private val colorTextSecondary = Color.parseColor("#FFB5AEA0")
    private val colorGold = Color.parseColor("#FFD3BC8E")
    private val colorAmber = Color.parseColor("#FFB58A3A")
    private val colorOnGold = Color.parseColor("#FF221C12")
    private val colorGreen = Color.parseColor("#FF388E3C")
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
    private var userDraggedDot: Boolean = false

    // Floating mini-dot button
    private var dotView: TextView? = null
    private var dotParams: WindowManager.LayoutParams? = null

    // Target crosshair overlay (hidden by default)
    private var targetView: CrosshairView? = null
    private var targetParams: WindowManager.LayoutParams? = null

    // Clean in-overlay settings card (opened by long press on dot)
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
                if (_isOverlayHidden.value) {
                    showDotOverlay()
                } else {
                    hideOverlayCompletely()
                }
            }
            ACTION_TOGGLE_ENABLED -> {
                cycleModeFromUser(showToast = false)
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
    // Mode cycling & visibility actions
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
                DiagnosticLogStore.warn(
                    TAG,
                    "Mode $mode blocked: service disconnected (systemEnabled=${LogExporter.isAccessibilityEnabledInSystem(this@OverlayService)})",
                )
                Toast.makeText(
                    this@OverlayService,
                    "Включите «Luxin Tap» в Спец. возможностях",
                    Toast.LENGTH_LONG,
                ).show()
                if (!_isOverlayHidden.value) {
                    showSettingsPanel()
                }
                return@launch
            }
            if (mode == UserMode.AUTO && !DialogSkipAccessibilityService.canTakeScreenshot.value) {
                Toast.makeText(
                    this@OverlayService,
                    "Для режима «Авто» перевключите «Luxin Tap» в Спец. возможностях",
                    Toast.LENGTH_LONG,
                ).show()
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
            DiagnosticLogStore.log(TAG, "Overlay mode -> $mode")
        }
    }

    private fun hideOverlayCompletely() {
        hideSettingsPanel()
        if (isTargetEditMode.get()) setTargetEditMode(false)
        removeAllOverlayViews()
        _isOverlayHidden.value = true
        updateNotification()
        Toast.makeText(
            this,
            "Кнопка скрыта. Вернуть можно из уведомления.",
            Toast.LENGTH_SHORT,
        ).show()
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

    private fun openMainApp() {
        if (isSettingsPanelOpen.get()) hideSettingsPanel()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    // ------------------------------------------------------------------
    // 1. Sleek Floating Dot (tap = switch mode, hold = settings, drag = move)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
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
        DiagnosticLogStore.log(TAG, "Overlay dot shown at (${lp.x},${lp.y}) screen=${screen.summary()}")
    }

    private fun updateDotUi() {
        val dot = dotView ?: return
        val radius = dp(17).toFloat()
        when {
            !a11yConnected -> {
                dot.text = "!"
                dot.background = roundedRect(colorRed, radius, colorBorder, dp(1))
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
                    if (isSettingsPanelOpen.get()) {
                        hideSettingsPanel()
                    } else {
                        showSettingsPanel()
                    }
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
                            if (isSettingsPanelOpen.get()) {
                                hideSettingsPanel()
                            } else {
                                if (isTargetEditMode.get()) setTargetEditMode(false)
                                cycleModeFromUser(showToast = true)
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
    // 2. Target Crosshair Marker (hidden by default; draggable only in edit mode)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun syncTargetMarker() {
        val editing = isTargetEditMode.get()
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
            val lp = createOverlayLayoutParams(
                width = sizePx,
                height = sizePx,
                touchable = editing,
            ).apply {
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
            existingLp.flags = if (editing) {
                existingLp.flags and touchableFlag.inv()
            } else {
                existingLp.flags or touchableFlag
            }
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
                if (!isTargetEditMode.get()) return false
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
                        lastPctX = (cx / screen.width.coerceAtLeast(1)).coerceIn(
                            ModulePrefs.MIN_COORD_PERCENT,
                            ModulePrefs.MAX_COORD_PERCENT,
                        )
                        lastPctY = (cy / screen.height.coerceAtLeast(1)).coerceIn(
                            ModulePrefs.MIN_COORD_PERCENT,
                            ModulePrefs.MAX_COORD_PERCENT,
                        )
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
    // 3. Clean In-Overlay Settings Card (Mode, Delay, Tap Point)
    // ------------------------------------------------------------------

    private class PanelControls(
        val statusBadge: TextView,
        val permissionCard: View,
        val permissionText: TextView,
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
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun showSettingsPanel() {
        if (panelView != null) return
        if (!Settings.canDrawOverlays(this)) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val panelWidth = min(dp(305), (screen.width * 0.90f).toInt())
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

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)

        // Friendly permission banner (hidden once ready)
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
            makeActionButton("Открыть настройки", colorGold, colorOnGold) {
                openAccessibilitySettings()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        content.addView(permissionCard)

        // 1. Mode selector: Выкл / Авто / Вкл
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
        listOf(
            UserMode.OFF to "Выкл",
            UserMode.AUTO to "Авто",
            UserMode.ON to "Вкл",
        ).forEachIndexed { idx, (mode, label) ->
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
        content.addView(modeCard)

        // 2. Delay (50..1000 ms)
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
        content.addView(delayCard)

        // 3. Tap Point Adjustment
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
        content.addView(pointCard)

        // 4. Clean footer actions
        val footerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        footerRow.addView(
            makeActionButton("Скрыть", colorNeutral, colorGold) { hideOverlayCompletely() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        footerRow.addView(
            makeActionButton("Приложение", colorCard, colorTextPrimary) { openMainApp() }.apply {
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
        )
        panelView = root
        panelParams = lp
        isSettingsPanelOpen.set(true)

        safeAddView(root, lp)
        updatePanelUi()
    }

    private fun hideSettingsPanel() {
        panelView?.let { safeRemoveView(it) }
        panelView = null
        panelParams = null
        panelControls = null
        activeSeekBars = 0
        isSettingsPanelOpen.set(false)
    }

    private fun updatePanelUi() {
        val c = panelControls ?: return
        updatingPanelUi = true
        try {
            c.statusBadge.text = when {
                !a11yConnected -> "Нет доступа"
                engineState == EngineState.AUTO_CLICKING || engineState == EngineState.MANUAL_CLICKING -> "Активно"
                engineState == EngineState.WATCHING -> "Ожидание"
                else -> "Пауза"
            }
            c.statusBadge.background = roundedRect(
                when {
                    !a11yConnected -> colorRed
                    engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> colorCyan
                    engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> colorYellowActive
                    engineState == EngineState.AUTO_CLICKING || engineState == EngineState.MANUAL_CLICKING -> colorGreen
                    engineState == EngineState.WATCHING -> colorAmber
                    else -> colorNeutral
                },
                dp(8).toFloat(),
            )
            c.statusBadge.setTextColor(Color.WHITE)

            val needA11y = !a11yConnected
            val needRefresh = a11yConnected && currentSettings.autoDetectDialogue && !canTakeScreenshot
            c.permissionCard.visibility = if (needA11y || needRefresh) View.VISIBLE else View.GONE
            if (needA11y) {
                c.permissionText.text = "Включите «Luxin Tap» в разделе Спец. возможности."
            } else if (needRefresh) {
                c.permissionText.text = "Для режима «Авто» выключите и снова включите «Luxin Tap» в Спец. возможностях."
            }

            val activeMode = currentUserMode()
            c.modeChips.forEach { (mode, chip) ->
                val selected = mode == activeMode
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
                UserMode.OFF -> "Короткий тап по кнопке меняет режим, удержание — настройки"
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
        if (panelView != null) {
            hideSettingsPanel()
            showSettingsPanel()
        }
    }

    private fun removeAllOverlayViews() {
        hideSettingsPanel()
        removeTargetMarker()
        dotView?.let { safeRemoveView(it) }
        dotView = null
        dotParams = null
    }

    // ------------------------------------------------------------------
    // WindowManager & UI builder helpers
    // ------------------------------------------------------------------

    private fun createOverlayLayoutParams(
        width: Int,
        height: Int,
        touchable: Boolean,
    ): WindowManager.LayoutParams {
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
    // Target Crosshair View
    // ------------------------------------------------------------------

    private inner class CrosshairView(context: Context) : View(context) {
        private var editing = false
        private var active = false

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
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

        val statusText = when {
            !currentSettings.enabled -> "Выключено"
            engineState == EngineState.AUTO_CLICKING -> "Авто · активно (${currentSettings.clickDelayMs} мс)"
            engineState == EngineState.WATCHING -> "Авто · ожидание"
            else -> "Включено (${currentSettings.clickDelayMs} мс)"
        }
        val modeBtn = when (currentUserMode()) {
            UserMode.OFF -> "Авто"
            UserMode.AUTO -> "Вкл"
            UserMode.ON -> "Выкл"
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
