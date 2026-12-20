package io.github.d3tal.luxin.dialogskip.diagnostics

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.FileProvider
import io.github.d3tal.luxin.dialogskip.overlay.OverlayService
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ExportResult(
    val file: File,
    val downloadsPath: String?,
    val shareLaunched: Boolean,
)

/**
 * Builds rich diagnostic reports and exports them to app storage, Downloads, Share sheet, or clipboard.
 */
object LogExporter {

    fun isAccessibilityEnabledInSystem(context: Context): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return false
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expected = "${context.packageName}/${DialogSkipAccessibilityService::class.java.canonicalName}"
        return list.any { it.id == expected || it.id.contains("DialogSkipAccessibilityService") }
    }

    fun buildReport(context: Context, settings: ModulePrefs.Settings): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val versionCode = pkgInfo?.let {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode
            else @Suppress("DEPRECATION") it.versionCode.toLong()
        }
        val screen = ScreenMetricsHelper.getScreenMetrics(context)
        val resDm = context.resources.displayMetrics
        val stats = DiagnosticLogStore.stats.value
        val service = DialogSkipAccessibilityService.instance
        val caps = service?.serviceInfo?.capabilities ?: 0
        val canGestures = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) != 0
        val canRetrieve = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT) != 0
        val canScreenshot = (caps and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
        val (tapX, tapY) = screen.toTapPoint(settings.coordXPercent, settings.coordYPercent)

        return buildString {
            appendLine("=== Luxin Dialog Skip Diagnostic Log ===")
            appendLine("Generated: $now")
            appendLine("App: ${context.packageName} ${pkgInfo?.versionName ?: "?"} ($versionCode)")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine()
            appendLine("--- Permissions & Services ---")
            appendLine("A11y enabled in system: ${isAccessibilityEnabledInSystem(context)}")
            appendLine("A11y service connected: ${service != null}")
            appendLine("A11y capability CAN_PERFORM_GESTURES: $canGestures (raw=0x${caps.toString(16)})")
            appendLine("A11y capability CAN_RETRIEVE_WINDOW_CONTENT: $canRetrieve")
            appendLine("A11y capability CAN_TAKE_SCREENSHOT: $canScreenshot")
            appendLine("A11y engine state: ${DialogSkipAccessibilityService.engineState.value}")
            appendLine("A11y dialogue active: ${DialogSkipAccessibilityService.dialogueDetected.value} (source=${DialogSkipAccessibilityService.matchSource.value})")
            val autoAim = DialogSkipAccessibilityService.autoTapTarget.value
            appendLine(
                "A11y auto-aim target: " + if (autoAim != null) {
                    "X=${(autoAim.xPercent * 100).toInt()}% Y=${(autoAim.yPercent * 100).toInt()}% (${autoAim.reason}, pause=${autoAim.pauseForManualChoice})"
                } else {
                    "none"
                },
            )
            appendLine("A11y loop running: ${DialogSkipAccessibilityService.loopRunning.value}")
            appendLine("A11y last foreground pkg: ${DialogSkipAccessibilityService.lastForegroundPackage ?: "unknown"}")
            appendLine("Overlay permission: ${Settings.canDrawOverlays(context)}")
            appendLine("Overlay running: ${OverlayService.isRunning.value}")
            appendLine("Overlay collapsed: ${OverlayService.isCollapsed.value}")
            appendLine("Overlay hidden: ${OverlayService.isOverlayHidden.value}")
            appendLine("Overlay panel open: ${OverlayService.isSettingsPanelOpen.get()}")
            appendLine("Target edit mode: ${OverlayService.isTargetEditMode.get()}")
            appendLine()
            appendLine("--- Screen & Coordinates ---")
            appendLine("Screen (ScreenMetricsHelper): ${screen.summary()} density=${screen.density}")
            appendLine("Screen (resources.displayMetrics): ${resDm.widthPixels}x${resDm.heightPixels} density=${resDm.density}")
            appendLine("Configured tap: X=${(settings.coordXPercent * 100).toInt()}% Y=${(settings.coordYPercent * 100).toInt()}% -> (${tapX.toInt()}, ${tapY.toInt()}) px")
            appendLine()
            appendLine("--- Settings ---")
            appendLine("enabled=${settings.enabled}")
            appendLine("autoDetectDialogue=${settings.autoDetectDialogue}")
            appendLine("autoAdaptTapPoint=${settings.autoAdaptTapPoint}")
            appendLine("clickDelayMs=${settings.clickDelayMs}")
            appendLine("gestureDurationMs=${settings.gestureDurationMs}")
            appendLine("useMultiPointProbe=${settings.useMultiPointProbe}")
            appendLine("showTargetMarker=${settings.showTargetMarker}")
            appendLine("onlyInGenshin=${settings.onlyInGenshin}")
            appendLine("useTextDetect=${settings.useTextDetect}")
            appendLine("useCoordFallback=${settings.useCoordFallback}")
            appendLine("choiceMode=${settings.choiceMode}")
            appendLine("showOverlay=${settings.showOverlay}")
            appendLine("restoreOnBoot=${settings.restoreOnBoot}")
            appendLine()
            appendLine("--- Click Stats ---")
            appendLine("dispatched=${stats.dispatched}")
            appendLine("completed=${stats.completed}")
            appendLine("cancelled=${stats.cancelled}")
            appendLine("failed=${stats.failed}")
            appendLine("skipped=${stats.skipped}")
            appendLine("lastClick=(${stats.lastClickX.toInt()}, ${stats.lastClickY.toInt()}) at=${stats.lastClickAtMs}")
            appendLine("lastError=${stats.lastError ?: "none"}")
            appendLine()
            appendLine("--- Events ---")
            val events = DiagnosticLogStore.fullEventsText()
            if (events.isBlank()) {
                appendLine("(no events yet)")
            } else {
                appendLine(events)
            }
        }
    }

    fun copyReportToClipboard(context: Context, settings: ModulePrefs.Settings) {
        val report = buildReport(context, settings)
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("Luxin Dialog Skip Log", report))
        DiagnosticLogStore.log("EXPORT", "Copied diagnostic log to clipboard (${report.length} chars)")
    }

    fun exportAndShare(context: Context, settings: ModulePrefs.Settings, openShareSheet: Boolean = true): ExportResult {
        val report = buildReport(context, settings)
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "dialog_skip_log_$stamp.txt"
        val file = File(dir, fileName)
        file.writeText(report, StandardCharsets.UTF_8)
        File(dir, "latest.log").writeText(report, StandardCharsets.UTF_8)

        val downloadsPath = saveCopyToDownloads(context, fileName, report)
        DiagnosticLogStore.log(
            "EXPORT",
            "Saved ${file.name} (${file.length()} B)" +
                if (downloadsPath != null) " + Downloads/$downloadsPath" else "",
        )

        var shareLaunched = false
        if (openShareSheet) {
            shareLaunched = runCatching {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, fileName)
                    putExtra(Intent.EXTRA_TEXT, "Luxin Dialog Skip diagnostic log ($fileName)")
                    clipData = ClipData.newRawUri(fileName, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(sendIntent, "Экспорт логов").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(chooser)
                true
            }.onFailure { err ->
                DiagnosticLogStore.error("EXPORT", "Share sheet failed: ${err.message}")
            }.getOrDefault(false)
        }

        return ExportResult(file = file, downloadsPath = downloadsPath, shareLaunched = shareLaunched)
    }

    private fun saveCopyToDownloads(context: Context, fileName: String, content: String): String? {
        return runCatching {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/LuxinDialogSkip"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                out.write(content.toByteArray(StandardCharsets.UTF_8))
                out.flush()
            }
            val done = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(uri, done, null, null)
            "LuxinDialogSkip/$fileName"
        }.onFailure { err ->
            DiagnosticLogStore.warn("EXPORT", "MediaStore Downloads copy skipped: ${err.message}")
        }.getOrNull()
    }
}
