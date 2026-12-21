package io.github.d3tal.luxin.dialogskip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.d3tal.luxin.dialogskip.contract.LuxinModuleContract
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.LogExporter
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroStore
import io.github.d3tal.luxin.dialogskip.macro.SectorGroup
import io.github.d3tal.luxin.dialogskip.macro.SectorStore
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.shizuku.ShizukuRecorderController
import io.github.d3tal.luxin.dialogskip.ui.SettingsScreen
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_PRESETS_TAB = "open_presets_tab"
        val isForeground = AtomicBoolean(false)
    }

    private lateinit var prefs: ModulePrefs
    private var a11yEnabledInSystem by mutableStateOf(false)
    private var overlayPerm by mutableStateOf(false)
    private var requestedTab by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = ModulePrefs(this)
        SectorStore.ensureLoaded(this)
        MacroStore.ensureLoaded(this)
        ShizukuRecorderController.init(this)

        if (intent?.getBooleanExtra(EXTRA_OPEN_PRESETS_TAB, false) == true) {
            requestedTab = 1
        }

        when (intent?.action) {
            LuxinModuleContract.ACTION_TOGGLE -> {
                handleToggle(intent)
            }
            LuxinModuleContract.ACTION_GET_STATUS -> {
                setResult(RESULT_OK, buildStatusIntent())
                finish()
                return
            }
            LuxinModuleContract.ACTION_START_OVERLAY -> {
                if (Settings.canDrawOverlays(this)) {
                    OverlayService.start(this)
                }
            }
            LuxinModuleContract.ACTION_STOP_OVERLAY -> {
                OverlayService.stop(this)
            }
        }

        setContent {
            val a11yConnected by DialogSkipAccessibilityService.connected.collectAsState()
            val canTakeScreenshot by DialogSkipAccessibilityService.canTakeScreenshot.collectAsState()
            val engineState by DialogSkipAccessibilityService.engineState.collectAsState()
            val overlayRunning by OverlayService.isRunning.collectAsState()
            val presets by MacroStore.presets.collectAsState()
            val selectedPresetId by MacroStore.selectedPresetId.collectAsState()
            val sectors by SectorStore.sectors.collectAsState()
            val macroProgress by DialogSkipAccessibilityService.macroProgress.collectAsState()
            val shizukuStatus by ShizukuRecorderController.status.collectAsState()

            SettingsScreen(
                prefs = prefs,
                initialTab = requestedTab,
                a11yEnabledInSystem = a11yEnabledInSystem,
                a11yConnected = a11yConnected,
                canTakeScreenshot = canTakeScreenshot,
                engineState = engineState,
                overlayPermGranted = overlayPerm,
                overlayRunning = overlayRunning,
                presets = presets,
                selectedPresetId = selectedPresetId,
                sectors = sectors,
                macroProgress = macroProgress,
                shizukuStatus = shizukuStatus,
                onOpenA11ySettings = { openAccessibilitySettings() },
                onOpenOverlaySettings = { openOverlaySettings() },
                onStartOverlay = {
                    if (Settings.canDrawOverlays(this)) {
                        OverlayService.start(this)
                    } else {
                        openOverlaySettings()
                    }
                },
                onStopOverlay = { OverlayService.stop(this) },
                onRunPreset = { preset -> runPresetFromApp(preset) },
                onStopPreset = { DialogSkipAccessibilityService.instance?.stopMacro("app_stop") },
                onLaunchStepPicker = { presetId, isSwipe -> launchVisualStepPicker(presetId, isSwipe) },
                onLaunchSectorMarkup = { launchSectorMarkup() },
                onLaunchInGameSteps = { launchInGameSteps() },
                onStartLiveRecord = { launchLiveRecord() },
                onRequestShizukuPermission = {
                    if (!ShizukuRecorderController.requestPermission()) {
                        Toast.makeText(this, "Сначала запустите приложение Shizuku", Toast.LENGTH_LONG).show()
                    }
                },
                onAutoAdaptSectors = {
                    val metrics = ScreenMetricsHelper.getScreenMetrics(this)
                    SectorStore.autoAdaptForScreen(metrics, group = null)
                    Toast.makeText(this, "Сектора подогнаны под экран (${metrics.width}×${metrics.height})", Toast.LENGTH_SHORT).show()
                },
                onCopyPresetJson = { preset -> copyPresetJson(preset) },
                onImportPresetJson = { importPresetFromClipboard() },
                onExportLogs = { exportLogs() },
                onCopyLogs = { copyLogs() },
                onClearLogs = {
                    DiagnosticLogStore.clear()
                    Toast.makeText(this, "Логи очищены", Toast.LENGTH_SHORT).show()
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground.set(true)
        a11yEnabledInSystem = LogExporter.isAccessibilityEnabledInSystem(this)
        overlayPerm = Settings.canDrawOverlays(this)
        ShizukuRecorderController.refreshStatus()
    }

    override fun onPause() {
        isForeground.set(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PRESETS_TAB, false)) {
            requestedTab = 1
        }
        when (intent.action) {
            LuxinModuleContract.ACTION_TOGGLE -> handleToggle(intent)
            LuxinModuleContract.ACTION_GET_STATUS -> {
                setResult(RESULT_OK, buildStatusIntent())
                finish()
            }
            LuxinModuleContract.ACTION_START_OVERLAY -> {
                if (Settings.canDrawOverlays(this)) {
                    OverlayService.start(this)
                }
            }
            LuxinModuleContract.ACTION_STOP_OVERLAY -> {
                OverlayService.stop(this)
            }
        }
    }

    private fun runPresetFromApp(preset: MacroPreset) {
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            Toast.makeText(this, "Включите «Luxin Tap» в Спец. возможностях", Toast.LENGTH_LONG).show()
            return
        }
        if (Settings.canDrawOverlays(this) && !OverlayService.isRunning.value) {
            OverlayService.start(this)
        }
        svc.startMacro(preset)
        Toast.makeText(this, "Пресет «${preset.name}» готов — переключитесь в нужное приложение", Toast.LENGTH_LONG).show()
        moveTaskToBack(true)
    }

    private fun launchVisualStepPicker(presetId: String, isSwipe: Boolean) {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        OverlayService.startStepPicker(this, presetId, isSwipe)
        moveTaskToBack(true)
    }

    private fun launchSectorMarkup() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        OverlayService.startSectorMarkup(this, SectorGroup.HUD)
        moveTaskToBack(true)
    }

    private fun launchInGameSteps() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        OverlayService.startInGameSteps(this)
        moveTaskToBack(true)
    }

    private fun launchLiveRecord() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        OverlayService.startLiveRecording(this)
        moveTaskToBack(true)
    }

    private fun copyPresetJson(preset: MacroPreset) {
        val json = MacroStore.exportPresetToJson(preset)
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(preset.name, json))
        Toast.makeText(this, "Пресет «${preset.name}» скопирован (JSON)", Toast.LENGTH_SHORT).show()
    }

    private fun importPresetFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, "Буфер обмена пуст", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val imported = MacroStore.importPresetFromJson(text)
            Toast.makeText(this, "Импортирован: ${imported.name} (${imported.steps.size} шаг.)", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Неверный формат JSON в буфере обмена", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleToggle(intent: Intent) {
        lifecycleScope.launch {
            val force = if (intent.hasExtra(LuxinModuleContract.EXTRA_FORCE_STATE)) {
                intent.getBooleanExtra(LuxinModuleContract.EXTRA_FORCE_STATE, false)
            } else {
                null
            }
            val next = force ?: !prefs.get().enabled
            prefs.setEnabled(next)
            DialogSkipAccessibilityService.enabled.set(next)
            setResult(RESULT_OK, buildStatusIntent())
        }
    }

    private fun buildStatusIntent(): Intent {
        val enabled = runCatching {
            kotlinx.coroutines.runBlocking { prefs.get().enabled }
        }.getOrDefault(false)
        return Intent().apply {
            putExtra(LuxinModuleContract.EXTRA_MODULE_ID, LuxinModuleContract.MODULE_ID)
            putExtra(LuxinModuleContract.EXTRA_ENABLED, enabled)
            putExtra(
                LuxinModuleContract.EXTRA_A11Y_ENABLED,
                LogExporter.isAccessibilityEnabledInSystem(this@MainActivity) && DialogSkipAccessibilityService.isConnected(),
            )
            putExtra(LuxinModuleContract.EXTRA_OVERLAY_VISIBLE, OverlayService.isRunning.value)
            putExtra(
                LuxinModuleContract.EXTRA_LAST_CLICK_AT_MS,
                DialogSkipAccessibilityService.lastClickAtMs.get(),
            )
            putExtra(
                LuxinModuleContract.EXTRA_STATUS_TEXT,
                if (enabled) "ON" else "OFF",
            )
        }
    }

    private fun exportLogs() {
        lifecycleScope.launch {
            val settings = prefs.get()
            val result = LogExporter.exportAndShare(this@MainActivity, settings, openShareSheet = true)
            Toast.makeText(this@MainActivity, "Лог сохранён: ${result.file.name}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyLogs() {
        lifecycleScope.launch {
            val settings = prefs.get()
            LogExporter.copyReportToClipboard(this@MainActivity, settings)
            Toast.makeText(this@MainActivity, "Логи скопированы", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        startActivity(intent)
    }
}
