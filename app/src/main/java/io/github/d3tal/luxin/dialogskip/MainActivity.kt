package io.github.d3tal.luxin.dialogskip

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.d3tal.luxin.dialogskip.contract.LuxinModuleContract
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.ui.SettingsScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var prefs: ModulePrefs
    private var a11yEnabled by mutableStateOf(false)
    private var overlayPerm by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = ModulePrefs(this)

        // Handle Luxin intents without necessarily showing UI
        when (intent?.action) {
            LuxinModuleContract.ACTION_TOGGLE -> {
                handleToggle(intent)
                // still show UI so user can grant permissions if needed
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
            SettingsScreen(
                prefs = prefs,
                a11yEnabled = a11yEnabled,
                overlayPermGranted = overlayPerm,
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
            )
        }
    }

    override fun onResume() {
        super.onResume()
        a11yEnabled = isAccessibilityEnabled()
        overlayPerm = Settings.canDrawOverlays(this)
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
        }
    }

    private fun handleToggle(intent: Intent) {
        lifecycleScope.launch {
            val force = if (intent.hasExtra(LuxinModuleContract.EXTRA_FORCE_STATE)) {
                intent.getBooleanExtra(LuxinModuleContract.EXTRA_FORCE_STATE, false)
            } else null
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
            putExtra(LuxinModuleContract.EXTRA_A11Y_ENABLED, isAccessibilityEnabled())
            putExtra(LuxinModuleContract.EXTRA_OVERLAY_VISIBLE, OverlayService::class.java.let {
                // best-effort; exact visibility is local to the service
                Settings.canDrawOverlays(this@MainActivity)
            })
            putExtra(
                LuxinModuleContract.EXTRA_LAST_CLICK_AT_MS,
                DialogSkipAccessibilityService.lastClickAtMs.get()
            )
            putExtra(
                LuxinModuleContract.EXTRA_STATUS_TEXT,
                if (enabled) "ON" else "OFF"
            )
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val my = packageName + "/" + DialogSkipAccessibilityService::class.java.canonicalName
        return list.any { it.id == my || it.id.contains("DialogSkipAccessibilityService") }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }
}
