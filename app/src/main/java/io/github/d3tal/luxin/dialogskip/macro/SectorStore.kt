package io.github.d3tal.luxin.dialogskip.macro

import android.content.Context
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetricsHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Persists phone-specific calibrated UI sectors (`filesDir/sectors_v1.json`) and exposes
 * live lookup for AccessibilityService, OverlayService, and Compose UI.
 */
object SectorStore {

    private const val FILE_NAME = "sectors_v1.json"
    private val lock = Any()

    @Volatile
    private var initialized = false
    private var storageFile: File? = null

    private val _sectors = MutableStateFlow<List<ScreenSector>>(DefaultSectors.referenceSectors())
    val sectors: StateFlow<List<ScreenSector>> = _sectors.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            storageFile = file
            val screen = ScreenMetricsHelper.getScreenMetrics(context.applicationContext)
            val defaults = DefaultSectors.adaptedDefaults(screen)

            val loaded = if (file.isFile) {
                runCatching { parseStorageJson(file.readText(StandardCharsets.UTF_8)) }
                    .onFailure { DiagnosticLogStore.warn("SECTOR", "Failed to read sectors: ${it.message}") }
                    .getOrNull()
            } else {
                null
            }

            if (loaded.isNullOrEmpty()) {
                _sectors.value = defaults
                persistLocked()
            } else {
                // Merge any newly added default sectors while preserving saved calibrated ones
                val byId = loaded.associateBy { it.id }
                val merged = defaults.map { def -> byId[def.id] ?: def } +
                    loaded.filter { s -> defaults.none { it.id == s.id } }
                _sectors.value = merged
                if (merged.size != loaded.size) {
                    persistLocked()
                }
            }
            initialized = true
        }
    }

    fun getSector(id: String?): ScreenSector? {
        if (id.isNullOrBlank()) return null
        return _sectors.value.firstOrNull { it.id == id }
    }

    fun getSectorsForGroup(group: SectorGroup): List<ScreenSector> =
        _sectors.value.filter { it.group == group }

    fun calibratedCount(): Int = _sectors.value.count { it.calibrated }

    fun addCustomSector(
        name: String,
        group: SectorGroup,
        style: SectorVisualStyle = SectorVisualStyle.BOX,
        cx: Float = 0.50f,
        cy: Float = 0.50f,
    ): ScreenSector {
        synchronized(lock) {
            val customNum = _sectors.value.count { it.isCustom } + 1
            val finalName = name.trim().ifBlank { "Зона #$customNum" }
            val sector = ScreenSector(
                id = "custom_${java.util.UUID.randomUUID().toString().take(8)}",
                name = finalName,
                group = group,
                anchor = SectorAnchor.CENTER,
                cx = cx.coerceIn(0.05f, 0.95f),
                cy = cy.coerceIn(0.08f, 0.92f),
                w = if (style == SectorVisualStyle.SLIDER_V) 0.06f else 0.11f,
                h = if (style == SectorVisualStyle.SLIDER_V) 0.28f else 0.08f,
                style = style,
                calibrated = true,
                isCustom = true,
            )
            _sectors.value = _sectors.value + sector
            persistLocked()
            return sector
        }
    }

    fun renameSector(id: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        synchronized(lock) {
            _sectors.value = _sectors.value.map { s ->
                if (s.id == id) s.copy(name = trimmed) else s
            }
            persistLocked()
        }
    }

    fun deleteCustomSector(id: String) {
        synchronized(lock) {
            val next = _sectors.value.filterNot { it.id == id && it.isCustom }
            if (next.size != _sectors.value.size) {
                _sectors.value = next
                persistLocked()
            }
        }
    }

    fun updateSectorPosition(id: String, cx: Float, cy: Float, markCalibrated: Boolean = true) {
        synchronized(lock) {
            val next = _sectors.value.map { s ->
                if (s.id == id) {
                    s.copy(
                        cx = cx.coerceIn(0.02f, 0.98f),
                        cy = cy.coerceIn(0.02f, 0.98f),
                        calibrated = if (markCalibrated) true else s.calibrated,
                    )
                } else {
                    s
                }
            }
            _sectors.value = next
            persistLocked()
        }
    }

    fun updateSectorGeometry(id: String, cx: Float, cy: Float, h: Float? = null, markCalibrated: Boolean = true) {
        synchronized(lock) {
            val next = _sectors.value.map { s ->
                if (s.id == id) {
                    s.copy(
                        cx = cx.coerceIn(0.02f, 0.98f),
                        cy = cy.coerceIn(0.02f, 0.98f),
                        h = h?.coerceIn(0.05f, 0.60f) ?: s.h,
                        calibrated = if (markCalibrated) true else s.calibrated,
                    )
                } else {
                    s
                }
            }
            _sectors.value = next
            persistLocked()
        }
    }

    fun applyBatchUpdates(
        updates: Map<String, Pair<Float, Float>>,
        heightUpdates: Map<String, Float> = emptyMap(),
        markCalibrated: Boolean = true,
    ) {
        if (updates.isEmpty() && heightUpdates.isEmpty()) return
        synchronized(lock) {
            val next = _sectors.value.map { s ->
                val pos = updates[s.id]
                val newH = heightUpdates[s.id]
                if (pos != null || newH != null) {
                    s.copy(
                        cx = pos?.first?.coerceIn(0.02f, 0.98f) ?: s.cx,
                        cy = pos?.second?.coerceIn(0.02f, 0.98f) ?: s.cy,
                        h = newH?.coerceIn(0.05f, 0.60f) ?: s.h,
                        calibrated = if (markCalibrated) true else s.calibrated,
                    )
                } else {
                    s
                }
            }
            _sectors.value = next
            persistLocked()
        }
    }

    /**
     * Re-adapts either one [group] (or all groups if null) using the device's current screen
     * dimensions and display cutout insets.
     */
    fun autoAdaptForScreen(metrics: ScreenMetrics, group: SectorGroup? = null) {
        synchronized(lock) {
            val adaptedById = DefaultSectors.adaptedDefaults(metrics).associateBy { it.id }
            val next = _sectors.value.map { s ->
                if (group == null || s.group == group) {
                    adaptedById[s.id] ?: s
                } else {
                    s
                }
            }
            _sectors.value = next
            persistLocked()
        }
    }

    /**
     * Shifts all uncalibrated LEFT/RIGHT sectors horizontally when auto-recognition measures
     * the true safe-area edge on a phone (for example via top-right `X` or left minimap/zoom bar).
     */
    fun propagateMeasuredInset(
        measuredLeftInsetPct: Float? = null,
        measuredRightInsetPct: Float? = null,
        screenWidth: Int,
        screenHeight: Int,
    ) {
        if (measuredLeftInsetPct == null && measuredRightInsetPct == null) return
        val leftPx = ((measuredLeftInsetPct ?: 0f) * screenWidth).toInt().coerceAtLeast(0)
        val rightPx = ((measuredRightInsetPct ?: 0f) * screenWidth).toInt().coerceAtLeast(0)
        synchronized(lock) {
            val refsById = DefaultSectors.referenceSectors().associateBy { it.id }
            val next = _sectors.value.map { s ->
                if (s.calibrated) {
                    s
                } else {
                    val ref = refsById[s.id] ?: return@map s
                    val shouldUpdate = (s.anchor == SectorAnchor.LEFT && measuredLeftInsetPct != null) ||
                        (s.anchor == SectorAnchor.RIGHT && measuredRightInsetPct != null)
                    if (shouldUpdate) {
                        val adapted = DefaultSectors.adaptForDisplay(ref, screenWidth, screenHeight, leftPx, rightPx)
                        s.copy(cx = adapted.cx, w = adapted.w)
                    } else {
                        s
                    }
                }
            }
            _sectors.value = next
            persistLocked()
        }
    }

    internal fun serializeStorageJson(sectors: List<ScreenSector>): String {
        val root = JSONObject()
        root.put("version", 1)
        val arr = JSONArray()
        sectors.forEach { arr.put(it.toJson()) }
        root.put("sectors", arr)
        return root.toString(2)
    }

    internal fun parseStorageJson(raw: String): List<ScreenSector> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("sectors") ?: JSONArray()
        val list = ArrayList<ScreenSector>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(ScreenSector.fromJson(obj))
        }
        return list
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            file.writeText(serializeStorageJson(_sectors.value), StandardCharsets.UTF_8)
        }.onFailure {
            DiagnosticLogStore.error("SECTOR", "Failed to save sectors: ${it.message}")
        }
    }
}
