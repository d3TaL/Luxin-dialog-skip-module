package io.github.d3tal.luxin.dialogskip.macro

import android.content.Context
import io.github.d3tal.luxin.dialogskip.diagnostics.DiagnosticLogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Persists user automation presets (tap/hold/swipe/wait sequences) in app storage as JSON.
 * Thread-safe singleton backed by StateFlow so MainActivity, OverlayService, and AccessibilityService
 * stay synchronized in real time.
 */
object MacroStore {

    private const val FILE_NAME = "macros_v1.json"
    private val lock = Any()

    @Volatile
    private var initialized = false
    private var storageFile: File? = null

    private val _presets = MutableStateFlow<List<MacroPreset>>(emptyList())
    val presets: StateFlow<List<MacroPreset>> = _presets.asStateFlow()

    private val _selectedPresetId = MutableStateFlow<String?>(null)
    val selectedPresetId: StateFlow<String?> = _selectedPresetId.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val file = File(context.applicationContext.filesDir, FILE_NAME)
            storageFile = file
            val loaded = if (file.isFile) {
                runCatching { parseStorageJson(file.readText(StandardCharsets.UTF_8)) }
                    .onFailure { DiagnosticLogStore.warn("MACRO", "Failed to read presets: ${it.message}") }
                    .getOrNull()
            } else {
                null
            }
            if (loaded == null || loaded.first.isEmpty()) {
                val starter = listOf(DefaultPresets.dailyRoutePreset())
                _presets.value = starter
                _selectedPresetId.value = starter.first().id
                persistLocked()
            } else {
                _presets.value = loaded.first
                val sel = loaded.second?.takeIf { id -> loaded.first.any { it.id == id } }
                    ?: loaded.first.firstOrNull()?.id
                _selectedPresetId.value = sel
            }
            initialized = true
        }
    }

    fun getSelectedPreset(): MacroPreset? {
        val list = _presets.value
        val id = _selectedPresetId.value
        return list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    fun getPresetById(id: String?): MacroPreset? = _presets.value.firstOrNull { it.id == id }

    fun selectPreset(id: String) {
        synchronized(lock) {
            if (_presets.value.any { it.id == id }) {
                _selectedPresetId.value = id
                persistLocked()
            }
        }
    }

    fun upsertPreset(preset: MacroPreset) {
        synchronized(lock) {
            val current = _presets.value.toMutableList()
            val idx = current.indexOfFirst { it.id == preset.id }
            if (idx >= 0) {
                current[idx] = preset
            } else {
                current.add(preset)
            }
            _presets.value = current
            if (_selectedPresetId.value == null) {
                _selectedPresetId.value = preset.id
            }
            persistLocked()
        }
    }

    fun deletePreset(id: String) {
        synchronized(lock) {
            val next = _presets.value.filterNot { it.id == id }
            _presets.value = next
            if (_selectedPresetId.value == id) {
                _selectedPresetId.value = next.firstOrNull()?.id
            }
            persistLocked()
        }
    }

    fun appendStep(presetId: String, step: MacroStep) {
        synchronized(lock) {
            val current = _presets.value.toMutableList()
            val idx = current.indexOfFirst { it.id == presetId }
            if (idx >= 0) {
                val p = current[idx]
                current[idx] = p.copy(steps = p.steps + step)
                _presets.value = current
                persistLocked()
            }
        }
    }

    fun restoreDefaultPreset() {
        synchronized(lock) {
            val defaultPreset = DefaultPresets.dailyRoutePreset()
            val current = _presets.value.toMutableList()
            val idx = current.indexOfFirst { it.id == defaultPreset.id }
            if (idx >= 0) current[idx] = defaultPreset else current.add(0, defaultPreset)
            _presets.value = current
            _selectedPresetId.value = defaultPreset.id
            persistLocked()
        }
    }

    fun exportPresetToJson(preset: MacroPreset): String = preset.toJson().toString(2)

    fun importPresetFromJson(jsonText: String): MacroPreset {
        val obj = JSONObject(jsonText.trim())
        val parsed = MacroPreset.fromJson(obj)
        val fresh = parsed.copy(id = java.util.UUID.randomUUID().toString())
        upsertPreset(fresh)
        selectPreset(fresh.id)
        return fresh
    }

    internal fun serializeStorageJson(presets: List<MacroPreset>, selectedId: String?): String {
        val root = JSONObject()
        root.put("version", 1)
        if (selectedId != null) root.put("selectedId", selectedId)
        val arr = JSONArray()
        presets.forEach { arr.put(it.toJson()) }
        root.put("presets", arr)
        return root.toString(2)
    }

    internal fun parseStorageJson(raw: String): Pair<List<MacroPreset>, String?> {
        val root = JSONObject(raw)
        val selectedId = root.optString("selectedId").takeIf { it.isNotBlank() }
        val arr = root.optJSONArray("presets") ?: JSONArray()
        val list = ArrayList<MacroPreset>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(MacroPreset.fromJson(obj))
        }
        return list to selectedId
    }

    private fun persistLocked() {
        val file = storageFile ?: return
        runCatching {
            val text = serializeStorageJson(_presets.value, _selectedPresetId.value)
            file.writeText(text, StandardCharsets.UTF_8)
        }.onFailure {
            DiagnosticLogStore.error("MACRO", "Failed to save presets: ${it.message}")
        }
    }
}
