package io.github.d3tal.luxin.dialogskip.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "dialog_skip_prefs")

class ModulePrefs(private val context: Context) {

    companion object {
        const val MIN_CLICK_DELAY_MS = 50
        const val MAX_CLICK_DELAY_MS = 2000
        const val DEFAULT_CLICK_DELAY_MS = 100

        const val MIN_GESTURE_DURATION_MS = 10
        const val MAX_GESTURE_DURATION_MS = 100
        const val DEFAULT_GESTURE_DURATION_MS = 25

        const val MIN_COORD_PERCENT = 0.02f
        const val MAX_COORD_PERCENT = 0.98f
        const val DEFAULT_COORD_X_PERCENT = 0.72f
        const val DEFAULT_COORD_Y_PERCENT = 0.64f

        fun defaultSettings(): Settings = Settings(
            enabled = false,
            autoDetectDialogue = true,
            autoAdaptTapPoint = true,
            showOverlay = true,
            useTextDetect = false,
            useCoordFallback = true,
            clickDelayMs = DEFAULT_CLICK_DELAY_MS,
            gestureDurationMs = DEFAULT_GESTURE_DURATION_MS,
            coordXPercent = DEFAULT_COORD_X_PERCENT,
            coordYPercent = DEFAULT_COORD_Y_PERCENT,
            useMultiPointProbe = true,
            showTargetMarker = false,
            onlyInGenshin = false,
            choiceMode = ChoiceMode.PICK_LAST,
            restoreOnBoot = false,
        )
    }

    enum class ChoiceMode {
        /** Do not click while choice buttons are visible. */
        IGNORE,
        /** Click the last (usually «leave / no time») option. */
        PICK_LAST,
        /** Click the first option. */
        PICK_FIRST,
    }

    private object Keys {
        val ENABLED = booleanPreferencesKey("enabled")
        val AUTO_DETECT_DIALOGUE = booleanPreferencesKey("auto_detect_dialogue")
        val AUTO_ADAPT_TAP_POINT = booleanPreferencesKey("auto_adapt_tap_point")
        val SHOW_OVERLAY = booleanPreferencesKey("show_overlay")
        val USE_TEXT_DETECT = booleanPreferencesKey("use_text_detect")
        val USE_COORD_FALLBACK = booleanPreferencesKey("use_coord_fallback")
        val CLICK_DELAY_MS = intPreferencesKey("click_delay_ms")
        val GESTURE_DURATION_MS = intPreferencesKey("gesture_duration_ms")
        val COORD_X_PERCENT = floatPreferencesKey("coord_x_percent")
        val COORD_Y_PERCENT = floatPreferencesKey("coord_y_percent")
        val USE_MULTI_POINT_PROBE = booleanPreferencesKey("use_multi_point_probe")
        val SHOW_TARGET_MARKER = booleanPreferencesKey("show_target_marker")
        val ONLY_IN_GENSHIN = booleanPreferencesKey("only_in_genshin")
        val CHOICE_MODE = stringPreferencesKey("choice_mode")
        val RESTORE_ON_BOOT = booleanPreferencesKey("restore_on_boot")
    }

    val settingsFlow: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            enabled = p[Keys.ENABLED] ?: false,
            autoDetectDialogue = p[Keys.AUTO_DETECT_DIALOGUE] ?: true,
            autoAdaptTapPoint = p[Keys.AUTO_ADAPT_TAP_POINT] ?: true,
            showOverlay = p[Keys.SHOW_OVERLAY] ?: true,
            useTextDetect = p[Keys.USE_TEXT_DETECT] ?: false,
            useCoordFallback = p[Keys.USE_COORD_FALLBACK] ?: true,
            clickDelayMs = (p[Keys.CLICK_DELAY_MS] ?: DEFAULT_CLICK_DELAY_MS)
                .coerceIn(MIN_CLICK_DELAY_MS, MAX_CLICK_DELAY_MS),
            gestureDurationMs = (p[Keys.GESTURE_DURATION_MS] ?: DEFAULT_GESTURE_DURATION_MS)
                .coerceIn(MIN_GESTURE_DURATION_MS, MAX_GESTURE_DURATION_MS),
            coordXPercent = (p[Keys.COORD_X_PERCENT] ?: DEFAULT_COORD_X_PERCENT)
                .coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT),
            coordYPercent = (p[Keys.COORD_Y_PERCENT] ?: DEFAULT_COORD_Y_PERCENT)
                .coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT),
            useMultiPointProbe = p[Keys.USE_MULTI_POINT_PROBE] ?: true,
            showTargetMarker = p[Keys.SHOW_TARGET_MARKER] ?: false,
            onlyInGenshin = p[Keys.ONLY_IN_GENSHIN] ?: false,
            choiceMode = runCatching {
                ChoiceMode.valueOf(p[Keys.CHOICE_MODE] ?: ChoiceMode.PICK_LAST.name)
            }.getOrDefault(ChoiceMode.PICK_LAST),
            restoreOnBoot = p[Keys.RESTORE_ON_BOOT] ?: false,
        )
    }

    suspend fun get(): Settings = settingsFlow.first()

    suspend fun setEnabled(value: Boolean) {
        context.dataStore.edit { it[Keys.ENABLED] = value }
    }

    suspend fun setAutoDetectDialogue(value: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_DETECT_DIALOGUE] = value }
    }

    suspend fun setAutoAdaptTapPoint(value: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_ADAPT_TAP_POINT] = value }
    }

    suspend fun setShowOverlay(value: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_OVERLAY] = value }
    }

    suspend fun setUseTextDetect(value: Boolean) {
        context.dataStore.edit { it[Keys.USE_TEXT_DETECT] = value }
    }

    suspend fun setUseCoordFallback(value: Boolean) {
        context.dataStore.edit { it[Keys.USE_COORD_FALLBACK] = value }
    }

    suspend fun setClickDelayMs(value: Int) {
        context.dataStore.edit {
            it[Keys.CLICK_DELAY_MS] = value.coerceIn(MIN_CLICK_DELAY_MS, MAX_CLICK_DELAY_MS)
        }
    }

    suspend fun setGestureDurationMs(value: Int) {
        context.dataStore.edit {
            it[Keys.GESTURE_DURATION_MS] = value.coerceIn(MIN_GESTURE_DURATION_MS, MAX_GESTURE_DURATION_MS)
        }
    }

    suspend fun setCoordXPercent(value: Float) {
        context.dataStore.edit {
            it[Keys.COORD_X_PERCENT] = value.coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT)
        }
    }

    suspend fun setCoordYPercent(value: Float) {
        context.dataStore.edit {
            it[Keys.COORD_Y_PERCENT] = value.coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT)
        }
    }

    suspend fun setCoords(xPercent: Float, yPercent: Float) {
        context.dataStore.edit {
            it[Keys.COORD_X_PERCENT] = xPercent.coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT)
            it[Keys.COORD_Y_PERCENT] = yPercent.coerceIn(MIN_COORD_PERCENT, MAX_COORD_PERCENT)
        }
    }

    suspend fun setUseMultiPointProbe(value: Boolean) {
        context.dataStore.edit { it[Keys.USE_MULTI_POINT_PROBE] = value }
    }

    suspend fun setShowTargetMarker(value: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_TARGET_MARKER] = value }
    }

    suspend fun setOnlyInGenshin(value: Boolean) {
        context.dataStore.edit { it[Keys.ONLY_IN_GENSHIN] = value }
    }

    suspend fun setChoiceMode(value: ChoiceMode) {
        context.dataStore.edit { it[Keys.CHOICE_MODE] = value.name }
    }

    suspend fun setRestoreOnBoot(value: Boolean) {
        context.dataStore.edit { it[Keys.RESTORE_ON_BOOT] = value }
    }

    data class Settings(
        val enabled: Boolean,
        val autoDetectDialogue: Boolean,
        val autoAdaptTapPoint: Boolean,
        val showOverlay: Boolean,
        val useTextDetect: Boolean,
        val useCoordFallback: Boolean,
        val clickDelayMs: Int,
        val gestureDurationMs: Int,
        val coordXPercent: Float,
        val coordYPercent: Float,
        val useMultiPointProbe: Boolean,
        val showTargetMarker: Boolean,
        val onlyInGenshin: Boolean,
        val choiceMode: ChoiceMode,
        val restoreOnBoot: Boolean,
    )
}
