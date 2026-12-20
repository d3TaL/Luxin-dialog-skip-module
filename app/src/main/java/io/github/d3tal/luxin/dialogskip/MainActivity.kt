package io.github.d3tal.luxin.dialogskip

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.d3tal.luxin.dialogskip.contract.LuxinModuleContract
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.LogExporter
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.ui.SettingsScreen
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    companion object {
        val isForeground = AtomicBoolean(false)
    }

    private lateinit var prefs: ModulePrefs
    private var a11yEnabledInSystem by mutableStateOf(false)
    private var overlayPerm by mutableStateOf(false)
    private var lastTestResult by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = ModulePrefs(this)

        DiagnosticLogStore.log(
            "UI",
            "MainActivity onCreate action=${intent?.action ?: "null"} screen=${ScreenMetricsHelper.getScreenMetrics(this).summary()}",
        )

        // Handle Luxin intents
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
            val stats by DiagnosticLogStore.stats.collectAsState()
            val logLines by DiagnosticLogStore.lines.collectAsState()

            SettingsScreen(
                prefs = prefs,
                a11yEnabledInSystem = a11yEnabledInSystem,
                a11yConnected = a11yConnected,
                canTakeScreenshot = canTakeScreenshot,
                engineState = engineState,
                overlayPermGranted = overlayPerm,
                overlayRunning = overlayRunning,
                stats = stats,
                logLines = logLines,
                lastTestResult = lastTestResult,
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
                onTestTapAt = { x, y -> runTestTap(x, y) },
                onExportLogs = { exportLogs() },
                onCopyLogs = { copyLogs() },
                onClearLogs = {
                    DiagnosticLogStore.clear()
                    lastTestResult = null
                },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground.set(true)
        a11yEnabledInSystem = LogExporter.isAccessibilityEnabledInSystem(this)
        overlayPerm = Settings.canDrawOverlays(this)
        DiagnosticLogStore.log(
            "UI",
            "onResume a11ySystem=$a11yEnabledInSystem a11yConnected=${DialogSkipAccessibilityService.isConnected()} " +
                "overlayPerm=$overlayPerm overlayRunning=${OverlayService.isRunning.value}",
        )
    }

    override fun onPause() {
        isForeground.set(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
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
            DiagnosticLogStore.log("CONTRACT", "ACTION_TOGGLE -> enabled=$next")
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

    private fun runTestTap(x: Float?, y: Float?) {
        val svc = DialogSkipAccessibilityService.instance
        if (svc == null) {
            val msg = "Служба спец. возможностей не подключена"
            lastTestResult = "✗ $msg"
            DiagnosticLogStore.warn("TEST", msg)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }
        svc.forceTestClick(explicitX = x, explicitY = y) { ok, message ->
            lastTestResult = if (ok) "✓ $message" else "✗ $message"
            Toast.makeText(this, lastTestResult, Toast.LENGTH_SHORT).show()
        }
    }

    private fun exportLogs() {
        lifecycleScope.launch {
            val settings = prefs.get()
            val result = LogExporter.exportAndShare(this@MainActivity, settings, openShareSheet = true)
            val msg = buildString {
                append("Лог сохранён: ${result.file.name}")
                if (result.downloadsPath != null) {
                    append("\nDownloads/${result.downloadsPath}")
                }
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun copyLogs() {
        lifecycleScope.launch {
            val settings = prefs.get()
            LogExporter.copyReportToClipboard(this@MainActivity, settings)
            Toast.makeText(this@MainActivity, "Логи скопированы в буфер обмена", Toast.LENGTH_SHORT).show()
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
