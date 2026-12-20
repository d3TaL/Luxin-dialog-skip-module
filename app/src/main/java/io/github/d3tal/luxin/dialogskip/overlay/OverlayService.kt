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
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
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
 * - Compact draggable control pill (ON/OFF + live counter, target crosshair drag toggle, settings button)
 * - Touch-transparent (or draggable when editing) target crosshair aligned 1:1 with dispatchGesture
 * - Full in-overlay settings panel (100ms presets, X/Y sliders, Genshin presets, test click, log export)
 */
class OverlayService : Service() {

    companion object {
        private const val TAG = "OVERLAY"
        private const val CHANNEL_ID = "dialog_skip_overlay"
        private const val NOTIF_ID = 4201

        const val ACTION_SHOW = "io.github.d3tal.luxin.dialogskip.SHOW_OVERLAY"
        const val ACTION_HIDE = "io.github.d3tal.luxin.dialogskip.HIDE_OVERLAY"
        const val ACTION_TOGGLE_ENABLED = "io.github.d3tal.luxin.dialogskip.TOGGLE_ENABLED"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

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
    private val colorOnGold = Color.parseColor("#FF221C12")
    private val colorGreen = Color.parseColor("#FF388E3C")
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

    // Floating control pill
    private var pillView: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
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
        startAsForeground(enabled = false)
        _isRunning.value = true
        DiagnosticLogStore.log(TAG, "OverlayService created")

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
            }
        }

        scope.launch {
            DiagnosticLogStore.stats.collectLatest { st ->
                currentStats = st
                updatePillUi()
                updatePanelStatsOnly()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                DiagnosticLogStore.log(TAG, "ACTION_HIDE received")
                removeAllOverlayViews()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_ENABLED -> {
                toggleAutoclickFromUi()
            }
            ACTION_SHOW, null -> {
                if (Settings.canDrawOverlays(this)) {
                    showPillOverlay()
                    syncTargetMarker()
                } else {
                    DiagnosticLogStore.warn(TAG, "SYSTEM_ALERT_WINDOW not granted; cannot show overlay")
                    Toast.makeText(this, "Выдайте разрешение «Поверх других приложений»", Toast.LENGTH_SHORT).show()
                }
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
        _isRunning.value = false
        DiagnosticLogStore.log(TAG, "OverlayService destroyed")
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private fun toggleAutoclickFromUi() {
        scope.launch {
            val s = prefs.get()
            val wantEnabled = !s.enabled
            if (wantEnabled && !DialogSkipAccessibilityService.isConnected()) {
                DiagnosticLogStore.warn(
                    TAG,
                    "Toggle ON blocked: AccessibilityService is not connected " +
                        "(systemEnabled=${LogExporter.isAccessibilityEnabledInSystem(this@OverlayService)})",
                )
                Toast.makeText(
                    this@OverlayService,
                    "Включите спец. возможности (Luxin Dialog Skip)",
                    Toast.LENGTH_LONG,
                ).show()
                showSettingsPanel()
                return@launch
            }
            if (wantEnabled) {
                // Close settings/edit mode automatically so clicking begins right away
                if (isSettingsPanelOpen.get()) hideSettingsPanel()
                if (isTargetEditMode.get()) setTargetEditMode(false)
            }
            prefs.setEnabled(wantEnabled)
            DialogSkipAccessibilityService.enabled.set(wantEnabled)
            DiagnosticLogStore.log(TAG, "Overlay toggle -> enabled=$wantEnabled")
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
        val wasPanelOpen = isSettingsPanelOpen.get()
        if (wasPanelOpen) {
            hideSettingsPanel()
        }
        scope.launch {
            delay(120L)
            svc.forceTestClick { ok, message ->
                Toast.makeText(this@OverlayService, if (ok) "✓ $message" else "✗ $message", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun exportLogsFromOverlay() {
        scope.launch {
            val s = prefs.get()
            if (isSettingsPanelOpen.get()) {
                hideSettingsPanel()
            }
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
    // 1. Compact Floating Control Pill
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun showPillOverlay() {
        if (pillView != null) return

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedRect(colorBg, dp(20).toFloat(), colorBorder, dp(1))
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

        val handle = TextView(this).apply {
            text = "⋮"
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        val toggleBtn = TextView(this).apply {
            text = "OFF"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(52)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedRect(colorNeutral, dp(14).toFloat())
        }

        val targetBtn = TextView(this).apply {
            text = "◎"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            minWidth = dp(34)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = roundedRect(colorCard, dp(14).toFloat())
        }

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            setTextColor(colorTextPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            minWidth = dp(34)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = roundedRect(colorCard, dp(14).toFloat())
        }

        val gap = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(5) }

        container.addView(handle)
        container.addView(toggleBtn)
        container.addView(targetBtn, gap)
        container.addView(settingsBtn, LinearLayout.LayoutParams(gap))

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

        val lp = createOverlayLayoutParams(
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            touchable = true,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screen.width * 0.68f).toInt().coerceAtLeast(dp(12))
            y = (screen.height * 0.05f).toInt().coerceAtLeast(dp(24))
        }

        pillView = container
        pillParams = lp
        pillToggleBtn = toggleBtn
        pillTargetBtn = targetBtn
        pillSettingsBtn = settingsBtn

        safeAddView(container, lp)
        updatePillUi()
        DiagnosticLogStore.log(TAG, "Control pill shown at (${lp.x},${lp.y}) screen=${screen.summary()}")
    }

    private fun updatePillUi() {
        val toggle = pillToggleBtn ?: return
        val target = pillTargetBtn ?: return
        val gear = pillSettingsBtn ?: return

        when {
            !a11yConnected -> {
                toggle.text = "!A11Y"
                toggle.background = roundedRect(colorRed, dp(14).toFloat())
                toggle.setTextColor(Color.WHITE)
            }
            currentSettings.enabled -> {
                val count = currentStats.completed
                toggle.text = if (count > 0) "ON $count" else "ON"
                toggle.background = roundedRect(colorGreen, dp(14).toFloat())
                toggle.setTextColor(Color.WHITE)
            }
            else -> {
                toggle.text = "OFF"
                toggle.background = roundedRect(colorNeutral, dp(14).toFloat())
                toggle.setTextColor(colorTextPrimary)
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
                        if (abs(dx) > slop || abs(dy) > slop) {
                            dragged = true
                        }
                        if (dragged) {
                            val screen = ScreenMetricsHelper.getScreenMetrics(this@OverlayService)
                            val maxX = (screen.width - root.width.coerceAtLeast(dp(120))).coerceAtLeast(0)
                            val maxY = (screen.height - root.height.coerceAtLeast(dp(40))).coerceAtLeast(0)
                            lp.x = (startX + dx).coerceIn(0, maxX)
                            lp.y = (startY + dy).coerceIn(0, maxY)
                            safeUpdateViewLayout(root, lp)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragged) {
                            onClick?.invoke()
                        }
                        return true
                    }
                }
                return false
            }
        })
    }

    // ------------------------------------------------------------------
    // 2. Target Crosshair Marker (touch-through normally, draggable in edit mode)
    // ------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun syncTargetMarker() {
        val editing = isTargetEditMode.get()
        val shouldShow = Settings.canDrawOverlays(this) && (currentSettings.showTargetMarker || editing)
        if (!shouldShow) {
            removeTargetMarker()
            return
        }

        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        val sizePx = dp(52)
        val (tapX, tapY) = screen.toTapPoint(currentSettings.coordXPercent, currentSettings.coordYPercent)
        val posX = (tapX - sizePx / 2f).roundToInt()
        val posY = (tapY - sizePx / 2f).roundToInt()

        val existing = targetView
        val existingLp = targetParams
        if (existing == null || existingLp == null) {
            val marker = CrosshairView(this)
            marker.configure(
                editing = editing,
                active = currentSettings.enabled && a11yConnected,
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
                active = currentSettings.enabled && a11yConnected,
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
                            // Short tap on target locks it back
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
        val statsLabel: TextView,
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
        val panelWidth = min(dp(320), (screen.width * 0.92f).toInt())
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

        // Scrollable content (critical for landscape 720px height!)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content)

        // A11y disconnected warning card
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

        // Stats line
        val statsLabel = TextView(this).apply {
            setTextColor(colorTextSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        content.addView(statsLabel)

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
                setOnClickListener {
                    scope.launch { prefs.setClickDelayMs(ms) }
                }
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
            max = 96, // 2%..98%
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                val pctX = (2 + p) / 100f
                val sc = ScreenMetricsHelper.getScreenMetrics(this)
                val (px, py) = sc.toTapPoint(pctX, currentSettings.coordYPercent)
                coordLabel.text = "Точка: X ${2 + p}% · Y ${(currentSettings.coordYPercent * 100).toInt()}% (${px.toInt()}×${py.toInt()})"
            },
            onStop = { p ->
                scope.launch { prefs.setCoordXPercent((2 + p) / 100f) }
            },
        )
        val ySeek = makeSeekBar(
            max = 96, // 2%..98%
            onProgress = { p, fromUser ->
                if (!fromUser || updatingPanelUi) return@makeSeekBar
                val pctY = (2 + p) / 100f
                val sc = ScreenMetricsHelper.getScreenMetrics(this)
                val (px, py) = sc.toTapPoint(currentSettings.coordXPercent, pctY)
                coordLabel.text = "Точка: X ${(currentSettings.coordXPercent * 100).toInt()}% · Y ${2 + p}% (${px.toInt()}×${py.toInt()})"
            },
            onStop = { p ->
                scope.launch { prefs.setCoordYPercent((2 + p) / 100f) }
            },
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

        // Section 4: Test & Export Logs & Utility
        val actionsCard = makeSectionCard()
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(
            makeActionButton("Тест клик", colorGreen, Color.WHITE) { triggerTestClick() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        row1.addView(
            makeActionButton("Экспорт логов", colorGold, colorOnGold) { exportLogsFromOverlay() }.apply {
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
            makeActionButton("Копир. лог", colorNeutral, colorTextPrimary) { copyLogsFromOverlay() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        row2.addView(
            makeActionButton("Приложение", colorNeutral, colorTextPrimary) { openMainApp() }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        row2.addView(
            makeActionButton("Скрыть", Color.parseColor("#FF4A2525"), Color.parseColor("#FFFFCDD2")) {
                removeAllOverlayViews()
                stopSelf()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            },
        )
        actionsCard.addView(row2)
        content.addView(actionsCard)

        // Cap ScrollView height cleanly for landscape screens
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
            statsLabel = statsLabel,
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
            c.statusBadge.text = if (a11yConnected) "A11Y OK" else "A11Y ВЫКЛ"
            c.statusBadge.background = roundedRect(if (a11yConnected) colorGreen else colorRed, dp(8).toFloat())
            c.statusBadge.setTextColor(Color.WHITE)
            c.a11yWarningCard.visibility = if (a11yConnected) View.GONE else View.VISIBLE

            val s = currentSettings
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
        c.statsLabel.text =
            "Кликов: ${st.completed} · Отмен: ${st.cancelled} · Ошибок: ${st.failed} | ${screen.width}×${screen.height}"
    }

    // ------------------------------------------------------------------
    // Screen rotation / geometry refresh
    // ------------------------------------------------------------------

    private fun onScreenGeometryChanged() {
        val screen = ScreenMetricsHelper.getScreenMetrics(this)
        pillView?.let { root ->
            pillParams?.let { lp ->
                val maxX = (screen.width - root.width.coerceAtLeast(dp(120))).coerceAtLeast(0)
                val maxY = (screen.height - root.height.coerceAtLeast(dp(40))).coerceAtLeast(0)
                lp.x = lp.x.coerceIn(0, maxX)
                lp.y = lp.y.coerceIn(0, maxY)
                safeUpdateViewLayout(root, lp)
            }
        }
        syncTargetMarker()
        if (panelView != null) {
            // Recreate panel so maxHeight matches new portrait/landscape bounds cleanly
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
        val goldTint = android.content.res.ColorStateList.valueOf(colorGold)
        progressTintList = goldTint
        thumbTintList = goldTint
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(colorNeutral)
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
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colorGold, Color.parseColor("#FFB5AEA0")),
            )
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#88D3BC8E"), colorNeutral),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (!updatingPanelUi) {
                    onToggle(isChecked)
                }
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

            // Crosshair ticks
            val tick = dp(6).toFloat()
            canvas.drawLine(cx - radius - dp(2), cy, cx - radius + tick, cy, ringPaint)
            canvas.drawLine(cx + radius - tick, cy, cx + radius + dp(2), cy, ringPaint)
            canvas.drawLine(cx, cy - radius - dp(2), cx, cy - radius + tick, ringPaint)
            canvas.drawLine(cx, cy + radius - tick, cx, cy + radius + dp(2), ringPaint)

            // Center dot
            dotPaint.color = if (editing) Color.WHITE else mainColor
            dotPaint.alpha = if (editing) 255 else 210
            canvas.drawCircle(cx, cy, dp(3).toFloat(), dotPaint)

            // Upper/lower probe markers when ±2% Y-spread is enabled
            if (probeEnabled) {
                dotPaint.alpha = if (editing) 220 else 150
                val spreadPx = dp(11).toFloat()
                canvas.drawCircle(cx, cy - spreadPx, dp(2).toFloat(), dotPaint)
                canvas.drawCircle(cx, cy + spreadPx, dp(2).toFloat(), dotPaint)
            }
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

    private fun startAsForeground(enabled: Boolean) {
        val notif = buildNotification(enabled)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(currentSettings.enabled))
    }

    private fun buildNotification(enabled: Boolean): Notification {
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
        val hide = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.overlay_notification_title))
            .setContentText(
                if (enabled) {
                    "${getString(R.string.overlay_notification_text_on)} (${currentSettings.clickDelayMs} мс · кликов: ${currentStats.completed})"
                } else {
                    getString(R.string.overlay_notification_text_off)
                },
            )
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(0, if (enabled) "Выкл" else "Вкл", toggle)
            .addAction(0, "Скрыть", hide)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }
}
