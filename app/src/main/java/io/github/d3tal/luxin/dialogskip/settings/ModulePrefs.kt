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
        val SHOW_OVERLAY = booleanPreferencesKey("show_overlay")
        val USE_TEXT_DETECT = booleanPreferencesKey("use_text_detect")
        val USE_COORD_FALLBACK = booleanPreferencesKey("use_coord_fallback")
        val CLICK_DELAY_MS = intPreferencesKey("click_delay_ms")
        val COORD_X_PERCENT = floatPreferencesKey("coord_x_percent")
        val COORD_Y_PERCENT = floatPreferencesKey("coord_y_percent")
        val CHOICE_MODE = stringPreferencesKey("choice_mode")
        val RESTORE_ON_BOOT = booleanPreferencesKey("restore_on_boot")
    }

    val settingsFlow: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            enabled = p[Keys.ENABLED] ?: false,
            showOverlay = p[Keys.SHOW_OVERLAY] ?: true,
            useTextDetect = p[Keys.USE_TEXT_DETECT] ?: true,
            useCoordFallback = p[Keys.USE_COORD_FALLBACK] ?: true,
            clickDelayMs = p[Keys.CLICK_DELAY_MS] ?: 450,
            // Default under the yellow diamond (bottom center), not bottom-right
            coordXPercent = p[Keys.COORD_X_PERCENT] ?: 0.50f,
            coordYPercent = p[Keys.COORD_Y_PERCENT] ?: 0.91f,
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
        context.dataStore.edit { it[Keys.CLICK_DELAY_MS] = value.coerceIn(150, 3000) }
    }

    suspend fun setCoordXPercent(value: Float) {
        context.dataStore.edit { it[Keys.COORD_X_PERCENT] = value.coerceIn(0.30f, 0.70f) }
    }

    suspend fun setCoordYPercent(value: Float) {
        context.dataStore.edit { it[Keys.COORD_Y_PERCENT] = value.coerceIn(0.70f, 0.98f) }
    }

    suspend fun setChoiceMode(value: ChoiceMode) {
        context.dataStore.edit { it[Keys.CHOICE_MODE] = value.name }
    }

    suspend fun setRestoreOnBoot(value: Boolean) {
        context.dataStore.edit { it[Keys.RESTORE_ON_BOOT] = value }
    }

    data class Settings(
        val enabled: Boolean,
        val showOverlay: Boolean,
        val useTextDetect: Boolean,
        val useCoordFallback: Boolean,
        val clickDelayMs: Int,
        val coordXPercent: Float,
        val coordYPercent: Float,
        val choiceMode: ChoiceMode,
        val restoreOnBoot: Boolean,
    )
}
