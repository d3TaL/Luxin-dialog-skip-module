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
import io.github.d3tal.luxin.dialogskip.diagnostics.ClickStats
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Floating overlay with:
 * - Compact draggable control pill (AUTO/ON/OFF + live counter, target drag ◎, settings ⚙, collapse —)
 * - Collapsed mini-dot mode (tiny translucent handle, hides crosshair; 1 tap expands back)
 * - Full-hide mode (zero pixels on screen while auto-detect keeps running; restore from notification)
 * - Touch-transparent (or draggable when editing) target crosshair aligned 1:1 with dispatchGesture
 * - Full in-overlay settings panel (auto-detect, 100ms presets, X/Y sliders, test click/detect, log export)
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OVERLAY"
        private const val CHANNEL_ID = "dialog_skip_overlay"
        private const val NOTIF_ID = 4201

        const val ACTION_SHOW = "io.github.d3tal.luxin.dialogskip.SHOW_OVERLAY"
        const val ACTION_HIDE = "io.github.d3tal.luxin.dialogskip.HIDE_OVERLAY"
        const val ACTION_TOGGLE_VISIBILITY = "io.github.d3tal.luxin.dialogskip.TOGGLE_VISIBILITY"
        const val ACTION_TOGGLE_ENABLED = "io.github.d3tal.luxin.dialogskip.TOGGLE_ENABLED"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isCollapsed = MutableStateFlow(false)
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

    // Luxin dark-gold palette
    private val colorBg = Color.parseColor("#EB18171E")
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
    private val colorNeutral = Color.parseColor("#FF3E3D4A")
    private val colorBorder = Color.parseColor("#66D3BC8E")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var prefs: ModulePrefs
    private lateinit var windowManager: WindowManager
    private var displayManager: DisplayManager? = null

    private var currentSettings: ModulePrefs.Settings = ModulePrefs.defaultSettings()
    private var currentStats: ClickStats = ClickStats()
    private var a11yConnected: Boolean = false
    private var canTakeScreenshot: Boolean = false
    private var engineState: EngineState = EngineState.OFF
    private var matchSource: DialogueHudDetector.MatchSource = DialogueHudDetector.MatchSource.NONE
    private var liveAutoTarget: DialogueHudDetector.AutoTapTarget? = null
    private var userDraggedPill: Boolean = false

    // Floating control pill (or collapsed mini-dot)
    private var pillView: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillExpandedRow: View? = null
    private var pillCollapsedDot: TextView? = null
    private var pillToggleBtn: TextView? = null
    private var pillTargetBtn: TextView? = null
    private var pillSettingsBtn: TextView? = null

    // Target crosshair overlay
    private var targetView: CrosshairView? = null
    private var targetParams: WindowManager.LayoutParams? = null

    // In-overlay settings panel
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
        displayManager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))

        createChannel()
        startAsForeground()
        _isRunning.value = true
        _isCollapsed.value = true
        _isOverlayHidden.value = false
        DiagnosticLogStore.log(TAG, "OverlayService created (collapsed default)")

        scope.launch {
            prefs.settingsFlow.collectLatest { s ->
                currentSettings = s
                DialogSkipAccessibilityService.enabled.set(s.enabled)
                updatePillUi()
                syncTargetMarker()
                updatePanelUi()
                updateNotification()
            }
        }

        scope.launch {
            DialogSkipAccessibilityService.connected.collectLatest { isConn ->
                a11yConnected = isConn
                updatePillUi()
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
                updatePillUi()
                syncTargetMarker()
                updatePanelStatsOnly()
                updateNotification()
            }
        }

        scope.launch {
            DialogSkipAccessibilityService.matchSource.collectLatest { src ->
                matchSource = src
                updatePillUi()
                updatePanelUi()
                updateNotification()
            }
        }

        scope.launch {
            DialogSkipAccessibilityService.autoTapTarget.collectLatest { target ->
                liveAutoTarget = target
                syncTargetMarker()
                updatePanelStatsOnly()
            }
        }

        scope.launch {
            DiagnosticLogStore.stats.collectLatest { st ->
                currentStats = st
                updatePillUi()
                updatePanelStatsOnly()
                updateNotification()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                DiagnosticLogStore.log(TAG, "ACTION_HIDE received — stopping overlay service")
                removeAllOverlayViews()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_VISIBILITY -> {
                if (_isOverlayHidden.value) {
                    restoreOverlayVisible(startCollapsed = true)
                } else if (_isCollapsed.value) {
                    restoreOverlayVisible(startCollapsed = false)
                } else {
                    hideOverlayCompletely()
                }
            }
            ACTION_TOGGLE_ENABLED -> {
                toggleAutoclickFromUi()
            }
            ACTION_SHOW, null -> {
                val firstShow = pillView == null && !_isOverlayHidden.value
                restoreOverlayVisible(startCollapsed = firstShow)
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onScreenGeometryChanged()
    }

    override fun onDestroy() {
        displayManager?.unregisterDisplayListener(displayListener)
        removeAllOverlayViews()
        isSettingsPanelOpen.set(false)
        isTargetEditMode.set(false)
        _isCollapsed.value = false
        _isOverlayHidden.value = false
        _isRunning.value = false
        DiagnosticLogStore.log(TAG, "OverlayService destroyed")
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Actions & Hide/Collapse controls
    // ------------------------------------------------------------------

    private fun restoreOverlayVisible(startCollapsed: Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            DiagnosticLogStore.warn(TAG, "SYSTEM_ALERT_WINDOW not granted; cannot show overlay")
            Toast.makeText(this, "Выдайте разрешение «Поверх других приложений»", Toast.LENGTH_SHORT).show()
            return
        }
        _isOverlayHidden.value = false
        _isCollapsed.value = startCollapsed
        showPillOverlay()
        applyCollapsedState()
        syncTargetMarker()
        updateNotification()
        DiagnosticLogStore.log(TAG, "Overlay shown (collapsed=$startCollapsed)")
    }

    private fun setCollapsed(collapsed: Boolean) {
        if (collapsed) {
            if (isSettingsPanelOpen.get()) hideSettingsPanel()
            if (isTargetEditMode.get()) setTargetEditMode(false)
        }
        _isCollapsed.value = collapsed
        applyCollapsedState()
        syncTargetMarker()
        updateNotification()
        DiagnosticLogStore.log(TAG, "Overlay collapsed=$collapsed")
    }

    private fun hideOverlayCompletely() {
        hideSettingsPanel()
        if (isTargetEditMode.get()) setTargetEditMode(false)
        removeAllOverlayViews()
        _isOverlayHidden.value = true
        _isCollapsed.value = false
        updateNotification()
        DiagnosticLogStore.log(TAG, "Overlay hidden from screen (service & auto-detect stay active; restore via notification)")
        Toast.makeText(
            this,
            "Оверлей скрыт. Вернуть можно из шторки уведомлений («Показать»).",
            Toast.LENGTH_LONG,
        ).show()
    }

    private fun toggleAutoclickFromUi() {
        scope.launch {
            val s = prefs.get()
            val wantEnabled = !s.enabled
            if (wantEnabled && !DialogSkipAccessibilityService.isConnected()) {
                DiagnosticLogStore.warn(
                    TAG,
                    "Toggle ON blocked: AccessibilityService not connected " +
                        "(systemEnabled=${LogExporter.isAccessibilityEnabledInSystem(this@OverlayService)})",
                )
                Toast.makeText(
                    this@OverlayService,
                    "Включите спец. возможности (Luxin Dialog Skip)",
                    Toast.LENGTH_LONG,
                ).show()
                if (!_isOverlayHidden.value) {
                    if (_isCollapsed.value) setCollapsed(false)
                    showSettingsPanel()
                }
                return@launch
            }
            if (wantEnabled && s.autoDetectDialogue && !DialogSkipAccessibilityService.canTakeScreenshot.value) {
                DiagnosticLogStore.warn(TAG, "Auto-detect enabled without CAPABILITY_CAN_TAKE_SCREENSHOT")
                Toast.makeText(
                    this@OverlayService,
                    "Для авто-детекта перевключите спец. возможности (1 раз) или выключите «Авто по ▶»",
                    Toast.LENGTH_LONG,
                ).show()
                if (!_isOverlayHidden.value) {
                    if (_isCollapsed.value) setCollapsed(false)
                    showSettingsPanel()
                }
            }
            if (wantEnabled) {
                if (isSettingsPanelOpen.get()) hideSettingsPanel()
                if (isTargetEditMode.get()) setTargetEditMode(false)
            }
            prefs.setEnabled(wantEnabled)
            DialogSkipAccessibilityService.enabled.set(wantEnabled)
            DiagnosticLogStore.log(TAG, "Overlay toggle -> enabled=$wantEnabled autoDetect=${s.autoDetectDialogue}")
        }
    }

    private fun setTargetEditMode(edit: Boolean) {
        val prev = isTargetEditMode.getAndSet(edit)
        if (prev != edit) {
            DiagnosticLogStore.log(TAG, "Target edit mode -> $edit")
            if (edit) {
                Toast.makeText(this, "Перетащите цель на нужную точку, затем нажмите ◎", Toast.LENGTH_SHORT).show()
            }
        }
        syncTargetMarker()
        updatePillUi()
    }

    private fun triggerTestClick() {
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            DiagnosticLogStore.warn(TAG, "Test click failed: AccessibilityService not connected")
            Toast.makeText(this, "Служба спец. возможностей не подключена", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSettingsPanelOpen.get()) hideSettingsPanel()
        scope.launch {
            delay(120L)
            svc.forceTestClick { ok, message ->
                Toast.makeText(this@OverlayService, if (ok) "✓ $message" else "✗ $message", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun triggerTestDetect() {
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Служба спец. возможностей не подключена", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSettingsPanelOpen.get()) hideSettingsPanel()
        scope.launch {
            delay(150L)
            svc.forceTestDetect { detected, message ->
                Toast.makeText(
                    this@OverlayService,
                    if (detected) "✓ $message" else "✗ $message",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun exportLogsFromOverlay() {
        scope.launch {
            val s = prefs.get()
            if (isSettingsPanelOpen.get()) hideSettingsPanel()
            val result = LogExporter.exportAndShare(this@OverlayService, s, openShareSheet = true)
            val msg = buildString {
                append("Лог сохранён: ${result.file.name}")
                if (result.downloadsPath != null) {
                    append(" (Downloads/${result.downloadsPath})")
                }
            }
            Toast.makeText(this@OverlayService, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun copyLogsFromOverlay() {
        scope.launch {
            val s = prefs.get()
            LogExporter.copyReportToClipboard(this@OverlayService, s)
            Toast.makeText(this@OverlayService, "Диагностический лог скопирован", Toast.LENGTH_SHORT).show()
        }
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
    // 1. Compact Floating Control Pill + Collapsed Mini-Dot
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showPillOverlay() {
        if (pillView != null) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val wrapper = FrameLayout(this)

        // Expanded pill bar
        val expandedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colorBg, dp(20).toFloat(), colorBorder, dp(1))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

        val handle = TextView(this).apply {
            text = "⋮"
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(3), dp(4), dp(3), dp(4))
        }

        val toggleBtn = TextView(this).apply {
            text = "OFF"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(52)
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = roundedRect(colorNeutral, dp(14).toFloat())
        }

        val targetBtn = TextView(this).apply {
            text = "◎"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minWidth = dp(32)
            setPadding(dp(7), dp(5), dp(7), dp(5))
            background = roundedRect(colorCard, dp(14).toFloat())
        }

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            minWidth = dp(32)
            setPadding(dp(7), dp(5), dp(7), dp(5))
            background = roundedRect(colorCard, dp(14).toFloat())
        }

        val collapseBtn = TextView(this).apply {
            text = "—"
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(30)
            setPadding(dp(7), dp(5), dp(7), dp(5))
            background = roundedRect(colorCard, dp(14).toFloat())
        }

        fun gapParams() = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(4) }

        expandedRow.addView(handle)
        expandedRow.addView(toggleBtn)
        expandedRow.addView(targetBtn, gapParams())
        expandedRow.addView(settingsBtn, gapParams())
        expandedRow.addView(collapseBtn, gapParams())

        // Collapsed mini-dot (unobtrusive, semi-transparent, 1 tap to expand)
        val dotSize = dp(32)
        val collapsedDot = TextView(this).apply {
            text = "•"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            alpha = 0.55f
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dotSize, dotSize)
        }

        wrapper.addView(expandedRow)
        wrapper.addView(collapsedDot)

        attachPillDragOrClick(handle, onClick = null)
        attachPillDragOrClick(toggleBtn, onClick = { toggleAutoclickFromUi() })
        attachPillDragOrClick(targetBtn, onClick = {
            if (isSettingsPanelOpen.get()) hideSettingsPanel()
            setTargetEditMode(!isTargetEditMode.get())
        })
        attachPillDragOrClick(settingsBtn, onClick = {
            if (isSettingsPanelOpen.get()) {
                hideSettingsPanel()
            } else {
                if (isTargetEditMode.get()) setTargetEditMode(false)
                showSettingsPanel()
            }
        })
        attachPillDragOrClick(collapseBtn, onClick = { setCollapsed(true) })
        attachPillDragOrClick(collapsedDot, onClick = { setCollapsed(false) })

        val (initX, initY) = computeDefaultPillPosition(screen, _isCollapsed.value)
        val lp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initX
            y = initY
        }

        pillView = wrapper
        pillParams = lp
        pillExpandedRow = expandedRow
        pillCollapsedDot = collapsedDot
        pillToggleBtn = toggleBtn
        pillTargetBtn = targetBtn
        pillSettingsBtn = settingsBtn

        safeAddView(wrapper, lp)
        applyCollapsedState()
        updatePillUi()
        DiagnosticLogStore.log(TAG, "Control pill shown at (${lp.x},${lp.y}) screen=${screen.summary()}")
    }

    private fun applyCollapsedState() {
        val collapsed = _isCollapsed.value
        pillExpandedRow?.visibility = if (collapsed) View.GONE else View.VISIBLE
        pillCollapsedDot?.visibility = if (collapsed) View.VISIBLE else View.GONE
        updatePillUi()
        pillView?.let { v ->
            pillParams?.let { lp ->
                val screen = ScreenMetricsHelper.getScreenMetrics(this)
                val maxX = (screen.width - dp(36)).coerceAtLeast(0)
                val maxY = (screen.height - dp(36)).coerceAtLeast(0)
                lp.x = lp.x.coerceIn(0, maxX)
                lp.y = lp.y.coerceIn(0, maxY)
                safeUpdateViewLayout(v, lp)
            }
        }
    }

    private fun updatePillUi() {
        val toggle = pillToggleBtn ?: return
        val target = pillTargetBtn ?: return
        val gear = pillSettingsBtn ?: return
        val dot = pillCollapsedDot

        val count = currentStats.completed
        when {
            !a11yConnected -> {
                toggle.text = "!A11Y"
                toggle.background = roundedRect(colorRed, dp(14).toFloat())
                toggle.setTextColor(Color.WHITE)
                dot?.text = "!"
                dot?.background = roundedRect(colorRed, dp(16).toFloat(), colorBorder, dp(1))
            }
            !currentSettings.enabled -> {
                toggle.text = if (currentSettings.autoDetectDialogue) "AUTO" else "OFF"
                toggle.background = roundedRect(colorNeutral, dp(14).toFloat())
                toggle.setTextColor(colorTextSecondary)
                dot?.text = "○"
                dot?.background = roundedRect(colorNeutral, dp(16).toFloat(), colorBorder, dp(1))
            }
            engineState == EngineState.AUTO_CLICKING -> {
                when (matchSource) {
                    DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> {
                        toggle.text = if (count > 0) "◆ $count" else "◆ ON"
                        toggle.background = roundedRect(colorCyan, dp(14).toFloat(), colorCyanBorder, dp(1))
                        toggle.setTextColor(Color.WHITE)
                        dot?.text = "◆"
                        dot?.background = roundedRect(colorCyan, dp(16).toFloat(), colorCyanBorder, dp(2))
                    }
                    DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> {
                        toggle.text = if (count > 0) "◆ $count" else "◆ ON"
                        toggle.background = roundedRect(colorYellowActive, dp(14).toFloat(), colorYellowBorder, dp(1))
                        toggle.setTextColor(Color.WHITE)
                        dot?.text = "◆"
                        dot?.background = roundedRect(colorYellowActive, dp(16).toFloat(), colorYellowBorder, dp(2))
                    }
                    DialogueHudDetector.MatchSource.HUD_AND_DIAMOND -> {
                        toggle.text = if (count > 0) "▶◆ $count" else "▶◆"
                        toggle.background = roundedRect(colorGreen, dp(14).toFloat(), colorYellowBorder, dp(1))
                        toggle.setTextColor(Color.WHITE)
                        dot?.text = "▶"
                        dot?.background = roundedRect(colorGreen, dp(16).toFloat(), colorYellowBorder, dp(2))
                    }
                    else -> {
                        toggle.text = if (count > 0) "▶ $count" else "▶ ON"
                        toggle.background = roundedRect(colorGreen, dp(14).toFloat())
                        toggle.setTextColor(Color.WHITE)
                        dot?.text = "▶"
                        dot?.background = roundedRect(colorGreen, dp(16).toFloat(), colorBorder, dp(1))
                    }
                }
            }
            engineState == EngineState.WATCHING -> {
                toggle.text = "AUTO"
                toggle.background = roundedRect(colorAmber, dp(14).toFloat())
                toggle.setTextColor(Color.WHITE)
                dot?.text = "A"
                dot?.background = roundedRect(colorAmber, dp(16).toFloat(), colorBorder, dp(1))
            }
            else -> {
                toggle.text = if (count > 0) "ON $count" else "ON"
                toggle.background = roundedRect(colorGreen, dp(14).toFloat())
                toggle.setTextColor(Color.WHITE)
                dot?.text = "●"
                dot?.background = roundedRect(colorGreen, dp(16).toFloat(), colorBorder, dp(1))
            }
        }

        val editing = isTargetEditMode.get()
        target.background = roundedRect(if (editing) colorGold else colorCard, dp(14).toFloat())
        target.setTextColor(if (editing) colorOnGold else colorTextPrimary)

        val panelOpen = isSettingsPanelOpen.get()
        gear.background = roundedRect(if (panelOpen) colorGold else colorCard, dp(14).toFloat())
        gear.setTextColor(if (panelOpen) colorOnGold else colorTextPrimary)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPillDragOrClick(view: View, onClick: (() -> Unit)?) {
        val slop = dp(8)
        view.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            private var dragged = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val lp = pillParams ?: return false
                val root = pillView ?: return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        touchX = event.rawX
                        touchY = event.rawY
                        dragged = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchX).toInt()
                        val dy = (event.rawY - touchY).toInt()
                        if (abs(dx) > slop || abs(dy) > slop) dragged = true
                        if (dragged) {
                            userDraggedPill = true
                            val screen = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)
                            val maxX = (screen.width - root.width.coerceAtLeast(dp(32))).coerceAtLeast(0)
                            val maxY = (screen.height - root.height.coerceAtLeast(dp(32))).coerceAtLeast(0)
                            lp.x = (startX + dx).coerceIn(0, maxX)
                            lp.y = (startY + dy).coerceIn(0, maxY)
                            safeUpdateViewLayout(root, lp)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) onClick?.invoke()
                        return true
                    }
                }
                return false
            }
        })
    }

    // ------------------------------------------------------------------
    // 2. Target Crosshair Marker (hidden automatically when collapsed or hidden!)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun syncTargetMarker() {
        val editing = isTargetEditMode.get()
        val overlayVisible = !_isOverlayHidden.value && !_isCollapsed.value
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
            marker.configure(
                editing = editing,
                active = activelyClicking && a11yConnected,
                probeEnabled = currentSettings.useMultiPointProbe,
            )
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
            existing.configure(
                editing = editing,
                active = activelyClicking && a11yConnected,
                probeEnabled = currentSettings.useMultiPointProbe,
            )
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
                            val pxX = (lastPctX * screen.width).toInt()
                            val pxY = (lastPctY * screen.height).toInt()
                            scope.launch { prefs.setCoords(lastPctX, lastPctY) }
                            DiagnosticLogStore.log(
                                TAG,
                                "Target dragged to X=${(lastPctX * 100).toInt()}% Y=${(lastPctY * 100).toInt()}% " +
                                    "(${pxX},${pxY}) screen=${screen.summary()}",
                            )
                            Toast.makeText(
                                this@OverlayService,
                                "Точка: X ${(lastPctX * 100).toInt()}% · Y ${(lastPctY * 100).toInt()}%",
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
    // 3. In-Overlay Settings Panel
    // ------------------------------------------------------------------

    private class PanelControls(
        val statusBadge: TextView,
        val a11yWarningCard: View,
        val screenshotWarningCard: View,
        val statsLabel: TextView,
        val switchAutoDetect: Switch,
        val switchAutoAdapt: Switch,
        val choiceChips: Map<ModulePrefs.ChoiceMode, TextView>,
        val intervalLabel: TextView,
        val intervalSeek: SeekBar,
        val intervalChips: Map<Int, TextView>,
        val coordLabel: TextView,
        val xSeek: SeekBar,
        val ySeek: SeekBar,
        val switchShowTarget: Switch,
        val switchMultiProbe: Switch,
        val switchGenshinOnly: Switch,
        val switchTextDetect: Switch,
    )

    @SuppressLint("ClickableViewAccessibility")
    private fun showSettingsPanel() {
        if (panelView != null) return
        if (!Settings.canDrawOverlays(this)) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val panelWidth = min(dp(330), (screen.width * 0.92f).toInt())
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
            text = "Dialog Skip"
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

        // Warning 1: A11y disconnected
        val warningCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(Color.parseColor("#FF3B1B1E"), dp(10).toFloat(), colorRed, dp(1))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = sectionParams()
        }
        warningCard.addView(
            TextView(this).apply {
                text = "Служба спец. возможностей не подключена — клики невозможны!"
                setTextColor(Color.parseColor("#FFFFCDD2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            },
        )
        warningCard.addView(
            makeActionButton("Открыть настройки A11Y", colorRed, Color.WHITE) {
                openAccessibilitySettings()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        content.addView(warningCard)

        // Warning 2: Missing screenshot capability after APK update
        val screenshotWarnCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(Color.parseColor("#FF3A2D15"), dp(10).toFloat(), colorAmber, dp(1))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = sectionParams()
        }
        screenshotWarnCard.addView(
            TextView(this).apply {
                text = "Для авто-детекта по иконке ▶ перевключите «Luxin Dialog Skip» в спец. возможностях 1 раз."
                setTextColor(Color.parseColor("#FFFFE0B2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            },
        )
        screenshotWarnCard.addView(
            makeActionButton("Открыть спец. возможности", colorAmber, Color.WHITE) {
                openAccessibilitySettings()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            },
        )
        content.addView(screenshotWarnCard)

        // Stats strip
        val statsLabel = TextView(this).apply {
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        content.addView(statsLabel)

        // Section 0: Auto-detect dialogue/cutscene/popup + relative height auto-adaptation
        val autoCard = makeSectionCard()
        val switchAutoDetect = addSwitchRow(autoCard, "Авто-детектор (▶, катсцены, ромб)") { checked ->
            scope.launch { prefs.setAutoDetectDialogue(checked) }
        }
        val switchAutoAdapt = addSwitchRow(autoCard, "Автоподстройка под нижний бар и выбор") { checked ->
            scope.launch { prefs.setAutoAdaptTapPoint(checked) }
        }
        autoCard.addView(
            makeSmallHint("Видит ▶ слева сверху, жёлтый и голубой ромб снизу. Сам подстраивает высоту клика под 1–4 строки и варианты ответа."),
        )
        val choiceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        val choiceChips = LinkedHashMap<ModulePrefs.ChoiceMode, TextView>()
        listOf(
            ModulePrefs.ChoiceMode.PICK_LAST to "Последний",
            ModulePrefs.ChoiceMode.PICK_FIRST to "Первый",
            ModulePrefs.ChoiceMode.IGNORE to "Не трогать",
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
        autoCard.addView(choiceRow)
        content.addView(autoCard)

        // Section 1: Interval
        val intervalCard = makeSectionCard()
        val intervalLabel = TextView(this).apply {
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        intervalCard.addView(intervalLabel)

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        val presets = listOf(50, 100, 200, 450)
        val intervalChips = LinkedHashMap<Int, TextView>()
        presets.forEachIndexed { idx, ms ->
            val chip = TextView(this).apply {
                text = "${ms}мс"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(6), dp(6), dp(6), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(6)
                }
                setOnClickListener { scope.launch { prefs.setClickDelayMs(ms) } }
            }
            intervalChips[ms] = chip
            chipRow.addView(chip)
        }
        intervalCard.addView(chipRow)

        val intervalSeek = makeSeekBar(
            max = (ModulePrefs.MAX_CLICK_DELAY_MS - ModulePrefs.MIN_CLICK_DELAY_MS) / 10,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                val ms = ModulePrefs.MIN_CLICK_DELAY_MS + p * 10
                val cps = 1000.0 / ms
                intervalLabel.text = String.format(Locale.US, "Интервал: %d мс (%.1f/с)", ms, cps)
            },
            onStop = { p ->
                val ms = ModulePrefs.MIN_CLICK_DELAY_MS + p * 10
                scope.launch { prefs.setClickDelayMs(ms) }
            },
        )
        intervalCard.addView(intervalSeek)
        content.addView(intervalCard)

        // Section 2: Tap point & Genshin presets
        val coordCard = makeSectionCard()
        val coordLabel = TextView(this).apply {
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
        }
        coordCard.addView(coordLabel)

        val presetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        presetRow.addView(
            makeActionButton("Выбор+диалог", colorGold, colorOnGold) {
                scope.launch {
                    prefs.setCoords(0.72f, 0.64f)
                    prefs.setUseMultiPointProbe(true)
                }
                Toast.makeText(this, "Пресет: Выбор+диалог (72%, 64% ±2%)", Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        presetRow.addView(
            makeActionButton("Ромб (50/95)", colorNeutral, colorTextPrimary) {
                scope.launch {
                    prefs.setCoords(0.50f, 0.95f)
                    prefs.setUseMultiPointProbe(false)
                }
                Toast.makeText(this, "Пресет: Ромб (50%, 95%)", Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        presetRow.addView(
            makeActionButton("◎ Двигать", colorNeutral, colorGold) {
                hideSettingsPanel()
                setTargetEditMode(true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        coordCard.addView(presetRow)

        val xSeek = makeSeekBar(
            max = 96,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                val pctX = (2 + p) / 100f
                val sc = ScreenMetricsHelper.getScreenMetrics(this)
                val (px, py) = sc.toTapPoint(pctX, currentSettings.coordYPercent)
                coordLabel.text = "Точка: X ${2 + p}% · Y ${(currentSettings.coordYPercent * 100).toInt()}% (${px.toInt()}×${py.toInt()})"
            },
            onStop = { p -> scope.launch { prefs.setCoordXPercent((2 + p) / 100f) } },
        )
        val ySeek = makeSeekBar(
            max = 96,
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                val pctY = (2 + p) / 100f
                val sc = ScreenMetricsHelper.getScreenMetrics(this)
                val (px, py) = sc.toTapPoint(currentSettings.coordXPercent, pctY)
                coordLabel.text = "Точка: X ${(currentSettings.coordXPercent * 100).toInt()}% · Y ${2 + p}% (${px.toInt()}×${py.toInt()})"
            },
            onStop = { p -> scope.launch { prefs.setCoordYPercent((2 + p) / 100f) } },
        )
        coordCard.addView(makeSmallHint("X (горизонталь, 2%–98%)"))
        coordCard.addView(xSeek)
        coordCard.addView(makeSmallHint("Y (вертикаль, 2%–98%)"))
        coordCard.addView(ySeek)
        content.addView(coordCard)

        // Section 3: Switches
        val switchesCard = makeSectionCard()
        val switchShowTarget = addSwitchRow(switchesCard, "Показывать цель на экране") { checked ->
            scope.launch { prefs.setShowTargetMarker(checked) }
        }
        val switchMultiProbe = addSwitchRow(switchesCard, "Разброс Y (±2% для вариантов)") { checked ->
            scope.launch { prefs.setUseMultiPointProbe(checked) }
        }
        val switchGenshinOnly = addSwitchRow(switchesCard, "Только в Genshin Impact") { checked ->
            scope.launch { prefs.setOnlyInGenshin(checked) }
        }
        val switchTextDetect = addSwitchRow(switchesCard, "Поиск кнопок по тексту (a11y)") { checked ->
            scope.launch { prefs.setUseTextDetect(checked) }
        }
        content.addView(switchesCard)

        // Section 4: Diagnostics, Hide, Logs
        val actionsCard = makeSectionCard()
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(
            makeActionButton("Тест клик", colorGreen, Color.WHITE) { triggerTestClick() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        row1.addView(
            makeActionButton("Тест ▶/◆", colorAmber, Color.WHITE) { triggerTestDetect() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        row1.addView(
            makeActionButton("Экспорт лога", colorGold, colorOnGold) { exportLogsFromOverlay() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        actionsCard.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        row2.addView(
            makeActionButton("Свернуть —", colorNeutral, colorTextPrimary) { setCollapsed(true) }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        row2.addView(
            makeActionButton("Скрыть экран", colorNeutral, colorGold) { hideOverlayCompletely() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        actionsCard.addView(row2)

        val row3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        row3.addView(
            makeActionButton("Копир. лог", colorNeutral, colorTextPrimary) { copyLogsFromOverlay() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        row3.addView(
            makeActionButton("Приложение", colorNeutral, colorTextPrimary) { openMainApp() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        row3.addView(
            makeActionButton("Выйти", Color.parseColor("#FF4A2525"), Color.parseColor("#FFFFCDD2")) {
                removeAllOverlayViews()
                stopSelf()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        actionsCard.addView(row3)
        content.addView(actionsCard)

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
        ).apply {
            gravity = Gravity.CENTER
        }

        panelControls = PanelControls(
            statusBadge = statusBadge,
            a11yWarningCard = warningCard,
            screenshotWarningCard = screenshotWarnCard,
            statsLabel = statsLabel,
            switchAutoDetect = switchAutoDetect,
            switchAutoAdapt = switchAutoAdapt,
            choiceChips = choiceChips,
            intervalLabel = intervalLabel,
            intervalSeek = intervalSeek,
            intervalChips = intervalChips,
            coordLabel = coordLabel,
            xSeek = xSeek,
            ySeek = ySeek,
            switchShowTarget = switchShowTarget,
            switchMultiProbe = switchMultiProbe,
            switchGenshinOnly = switchGenshinOnly,
            switchTextDetect = switchTextDetect,
        )
        panelView = root
        panelParams = lp
        isSettingsPanelOpen.set(true)

        safeAddView(root, lp)
        updatePanelUi()
        updatePillUi()
        DiagnosticLogStore.log(TAG, "Overlay settings panel opened (screen=${screen.summary()})")
    }

    private fun hideSettingsPanel() {
        panelView?.let { safeRemoveView(it) }
        panelView = null
        panelParams = null
        panelControls = null
        activeSeekBars = 0
        if (isSettingsPanelOpen.getAndSet(false)) {
            DiagnosticLogStore.log(TAG, "Overlay settings panel closed")
        }
        updatePillUi()
    }

    private fun updatePanelUi() {
        val c = panelControls ?: return
        updatingPanelUi = true
        try {
            c.statusBadge.text = when {
                !a11yConnected -> "A11Y ВЫКЛ"
                engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN -> "ПОДСКАЗКА ◆"
                engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW -> "КАТСЦЕНА ◆"
                engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.HUD_AND_DIAMOND -> "ДИАЛОГ ▶◆"
                engineState == EngineState.AUTO_CLICKING -> "ДИАЛОГ ▶"
                engineState == EngineState.WATCHING -> "ЖДУ ▶/◆"
                engineState == EngineState.MANUAL_CLICKING -> "РУЧНОЙ ON"
                else -> "A11Y OK"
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

            c.a11yWarningCard.visibility = if (a11yConnected) View.GONE else View.VISIBLE
            c.screenshotWarningCard.visibility =
                if (a11yConnected && currentSettings.autoDetectDialogue && !canTakeScreenshot) View.VISIBLE else View.GONE

            val s = currentSettings
            c.switchAutoDetect.isChecked = s.autoDetectDialogue
            c.switchAutoAdapt.isChecked = s.autoAdaptTapPoint
            c.choiceChips.forEach { (mode, chip) ->
                val selected = s.choiceMode == mode
                chip.background = roundedRect(if (selected) colorGold else colorNeutral, dp(8).toFloat())
                chip.setTextColor(if (selected) colorOnGold else colorTextPrimary)
            }

            val cps = 1000.0 / s.clickDelayMs.coerceAtLeast(1)
            c.intervalLabel.text = String.format(Locale.US, "Интервал: %d мс (%.1f/с)", s.clickDelayMs, cps)
            if (activeSeekBars == 0) {
                c.intervalSeek.progress = ((s.clickDelayMs - ModulePrefs.MIN_CLICK_DELAY_MS) / 10)
                    .coerceIn(0, c.intervalSeek.max)
            }
            c.intervalChips.forEach { (ms, chip) ->
                val selected = s.clickDelayMs == ms
                chip.background = roundedRect(if (selected) colorGold else colorNeutral, dp(8).toFloat())
                chip.setTextColor(if (selected) colorOnGold else colorTextPrimary)
            }

            val screen = ScreenMetricsHelper.getScreenMetrics(this)
            val (px, py) = screen.toTapPoint(s.coordXPercent, s.coordYPercent)
            val xPct = (s.coordXPercent * 100).roundToInt()
            val yPct = (s.coordYPercent * 100).roundToInt()
            c.coordLabel.text = "Точка: X $xPct% · Y $yPct% (${px.toInt()}×${py.toInt()})"
            if (activeSeekBars == 0) {
                c.xSeek.progress = (xPct - 2).coerceIn(0, c.xSeek.max)
                c.ySeek.progress = (yPct - 2).coerceIn(0, c.ySeek.max)
            }

            c.switchShowTarget.isChecked = s.showTargetMarker
            c.switchMultiProbe.isChecked = s.useMultiPointProbe
            c.switchGenshinOnly.isChecked = s.onlyInGenshin
            c.switchTextDetect.isChecked = s.useTextDetect
        } finally {
            updatingPanelUi = false
        }
        updatePanelStatsOnly()
    }

    private fun updatePanelStatsOnly() {
        val c = panelControls ?: return
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val st = currentStats
        val stateStr = when (engineState) {
            EngineState.OFF -> "выкл"
            EngineState.WATCHING -> "жду диалог"
            EngineState.AUTO_CLICKING -> "кликаю диалог"
            EngineState.MANUAL_CLICKING -> "ручной"
        }
        c.statsLabel.text =
            "Режим: $stateStr · Кликов: ${st.completed} · Отмен: ${st.cancelled} | ${screen.width}×${screen.height}"
    }

    // ------------------------------------------------------------------
    // Screen rotation / geometry refresh
    // ------------------------------------------------------------------

    private fun computeDefaultPillPosition(screen: ScreenMetrics, collapsed: Boolean): Pair<Int, Int> {
        val dotSize = dp(32)
        return if (screen.isLandscape) {
            // Aligned right next to Genshin's 4th top-left dialogue icon (Speaker ~27.2% W + 8.8% H, cy ~5.4% H)
            val centerX = (screen.width * 0.272f + screen.height * 0.088f).roundToInt()
            val centerY = (screen.height * 0.054f).roundToInt()
            val halfH = if (collapsed) dotSize / 2 else dp(19)
            val x = (centerX - dotSize / 2).coerceIn(0, (screen.width - dotSize).coerceAtLeast(0))
            val y = (centerY - halfH).coerceAtLeast(dp(4))
            x to y
        } else {
            val x = (screen.width - dotSize - dp(12)).coerceAtLeast(0)
            val y = (screen.height * 0.14f).roundToInt().coerceAtLeast(dp(24))
            x to y
        }
    }

    private fun onScreenGeometryChanged() {
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        pillView?.let { root ->
            pillParams?.let { lp ->
                if (!userDraggedPill) {
                    val (dx, dy) = computeDefaultPillPosition(screen, _isCollapsed.value)
                    lp.x = dx
                    lp.y = dy
                } else {
                    val maxX = (screen.width - root.width.coerceAtLeast(dp(36))).coerceAtLeast(0)
                    val maxY = (screen.height - root.height.coerceAtLeast(dp(36))).coerceAtLeast(0)
                    lp.x = lp.x.coerceIn(0, maxX)
                    lp.y = lp.y.coerceIn(0, maxY)
                }
                safeUpdateViewLayout(root, lp)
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
        pillView?.let { safeRemoveView(it) }
        pillView = null
        pillParams = null
        pillExpandedRow = null
        pillCollapsedDot = null
        pillToggleBtn = null
        pillTargetBtn = null
        pillSettingsBtn = null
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

    private fun makeActionButton(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(8), dp(7), dp(8))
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
        private var probeEnabled = false

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        fun configure(editing: Boolean, active: Boolean, probeEnabled: Boolean) {
            this.editing = editing
            this.active = active
            this.probeEnabled = probeEnabled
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
            fillPaint.alpha = if (editing) 70 else 32
            canvas.drawCircle(cx, cy, radius, fillPaint)

            ringPaint.color = mainColor
            ringPaint.alpha = if (editing) 255 else 180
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

            if (probeEnabled) {
                dotPaint.alpha = if (editing) 220 else 150
                val spreadPx = dp(11).toFloat()
                canvas.drawCircle(cx, cy - spreadPx, dp(2).toFloat(), dotPaint)
                canvas.drawCircle(cx, cy + spreadPx, dp(2).toFloat(), dotPaint)
            }
        }
    }

    // ------------------------------------------------------------------
    // Notification (with Toggle, Show/Hide overlay, and Stop actions)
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
            !currentSettings.enabled -> getString(R.string.overlay_notification_text_off)
            engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_CYAN ->
                "Подсказка (голубой ◆): кликаю (${currentSettings.clickDelayMs} мс · ${currentStats.completed})"
            engineState == EngineState.AUTO_CLICKING && matchSource == DialogueHudDetector.MatchSource.BOTTOM_DIAMOND_YELLOW ->
                "Катсцена (жёлтый ◆): кликаю (${currentSettings.clickDelayMs} мс · ${currentStats.completed})"
            engineState == EngineState.AUTO_CLICKING ->
                "Диалог активен (▶): кликаю (${currentSettings.clickDelayMs} мс · ${currentStats.completed})"
            engineState == EngineState.WATCHING -> "Авто-ожидание (▶ / ромб ◆)"
            else -> "${getString(R.string.overlay_notification_text_on)} (${currentSettings.clickDelayMs} мс · ${currentStats.completed})"
        }
        val visLabel = if (_isOverlayHidden.value || _isCollapsed.value) "Показать" else "Скрыть"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(0, if (currentSettings.enabled) "Выкл" else "Вкл", toggle)
            .addAction(0, visLabel, toggleVis)
            .addAction(0, "Закрыть", stopIntent)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
