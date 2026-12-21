package io.github.d3tal.luxin.dialogskip.macro

import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import org.json.JSONObject

/**
 * Logical screen layer for organizing UI sectors so in-game markup only displays
 * the controls relevant to the screen currently open.
 */
enum class SectorGroup(val title: String) {
    HUD("Экран"),
    MAP("Карта"),
    MENU("Меню"),
    CLAIM("Сбор"),
}

/**
 * Horizontal UI anchoring mode (Unity CanvasScaler Match-Height behavior across phone aspect ratios).
 */
enum class SectorAnchor {
    LEFT,
    CENTER,
    RIGHT,
}

enum class SectorVisualStyle {
    BOX,
    JOYSTICK,
    SLIDER_V,
    PINCH_ZONE,
}

/**
 * Named, phone-adaptable screen sector that preset steps can reference instead of brittle raw pixels.
 */
data class ScreenSector(
    val id: String,
    val name: String,
    val group: SectorGroup,
    val anchor: SectorAnchor,
    val cx: Float,
    val cy: Float,
    val w: Float = 0.09f,
    val h: Float = 0.08f,
    val style: SectorVisualStyle = SectorVisualStyle.BOX,
    val calibrated: Boolean = false,
    val isCustom: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("group", group.name)
        put("anchor", anchor.name)
        put("cx", cx.toDouble())
        put("cy", cy.toDouble())
        put("w", w.toDouble())
        put("h", h.toDouble())
        put("style", style.name)
        put("calibrated", calibrated)
        if (isCustom) put("isCustom", true)
    }

    companion object {
        fun fromJson(obj: JSONObject): ScreenSector {
            val group = runCatching { SectorGroup.valueOf(obj.optString("group", SectorGroup.HUD.name)) }
                .getOrDefault(SectorGroup.HUD)
            val anchor = runCatching { SectorAnchor.valueOf(obj.optString("anchor", SectorAnchor.CENTER.name)) }
                .getOrDefault(SectorAnchor.CENTER)
            val style = runCatching { SectorVisualStyle.valueOf(obj.optString("style", SectorVisualStyle.BOX.name)) }
                .getOrDefault(SectorVisualStyle.BOX)
            return ScreenSector(
                id = obj.optString("id").ifBlank { "sector" },
                name = obj.optString("name", "Сектор").ifBlank { "Сектор" },
                group = group,
                anchor = anchor,
                cx = obj.optDouble("cx", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                cy = obj.optDouble("cy", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                w = obj.optDouble("w", 0.09).toFloat().coerceIn(0.03f, 0.60f),
                h = obj.optDouble("h", 0.08).toFloat().coerceIn(0.03f, 0.60f),
                style = style,
                calibrated = obj.optBoolean("calibrated", false),
                isCustom = obj.optBoolean("isCustom", false),
            )
        }
    }
}

/**
 * Reference 2340x1080 (19.5:9) sector layout + automatic height-proportional adaptation
 * to any phone aspect ratio (16:9 .. 21:9) and display cutout / notch inset.
 */
object DefaultSectors {

    // Reference phone geometry from the 2340x1080 recording (symmetric ~3.5% UI safe margin)
    const val REF_ASPECT_RATIO = 2340f / 1080f
    const val REF_LEFT_SAFE_PCT = 0.035f
    const val REF_RIGHT_SAFE_PCT = 0.035f

    // Sector IDs
    const val HUD_MINIMAP = "hud_minimap"
    const val HUD_JOYSTICK = "hud_joystick"
    const val HUD_INTERACT = "hud_interact"
    const val HUD_JUMP = "hud_jump"
    const val HUD_DASH = "hud_dash"
    const val HUD_BP = "hud_bp"

    const val MAP_REGIONS = "map_regions"
    const val MAP_REGION_TARGET = "map_region_1"
    const val MAP_ZOOM_SLIDER = "map_zoom_slider"
    const val MAP_ZOOM_AREA = "map_zoom_area"
    const val MAP_WAYPOINT = "map_waypoint"
    const val MAP_WAYPOINT_ROW = "map_waypoint_row"
    const val MAP_TELEPORT_BTN = "map_teleport_btn"

    const val UI_CLOSE = "ui_close"
    const val UI_PRIMARY_BTN = "ui_primary_btn"
    const val UI_CONFIRM = "ui_confirm"
    const val UI_DIALOG_TAP = "ui_dialog_tap"
    const val UI_CHOICE_1 = "ui_choice_1"
    const val UI_CHOICE_3 = "ui_choice_3"
    const val UI_POPUP_OK = "ui_popup_ok"

    const val EXP_CLAIM_ALL = "exp_claim_all"
    const val EXP_REPEAT = "exp_repeat"
    const val BP_TAB_TASKS = "bp_tab_tasks"

    fun referenceSectors(): List<ScreenSector> = listOf(
        // Group 1: Main gameplay HUD
        ScreenSector(HUD_MINIMAP, "Карта", SectorGroup.HUD, SectorAnchor.LEFT, 0.090f, 0.140f, 0.10f, 0.17f),
        ScreenSector(HUD_JOYSTICK, "Джойстик", SectorGroup.HUD, SectorAnchor.LEFT, 0.145f, 0.770f, 0.14f, 0.28f, SectorVisualStyle.JOYSTICK),
        ScreenSector(HUD_INTERACT, "Действие", SectorGroup.HUD, SectorAnchor.CENTER, 0.658f, 0.515f, 0.14f, 0.065f),
        ScreenSector(HUD_JUMP, "Прыжок", SectorGroup.HUD, SectorAnchor.RIGHT, 0.895f, 0.675f, 0.065f, 0.12f),
        ScreenSector(HUD_DASH, "Рывок", SectorGroup.HUD, SectorAnchor.RIGHT, 0.875f, 0.825f, 0.070f, 0.13f),
        ScreenSector(HUD_BP, "Пропуск (БП)", SectorGroup.HUD, SectorAnchor.RIGHT, 0.755f, 0.065f, 0.050f, 0.085f),

        // Group 2: Map
        ScreenSector(MAP_REGIONS, "Регионы", SectorGroup.MAP, SectorAnchor.RIGHT, 0.870f, 0.920f, 0.15f, 0.075f),
        ScreenSector(MAP_REGION_TARGET, "Мондштадт", SectorGroup.MAP, SectorAnchor.RIGHT, 0.700f, 0.210f, 0.14f, 0.065f),
        ScreenSector(MAP_ZOOM_SLIDER, "Слайдер зума", SectorGroup.MAP, SectorAnchor.LEFT, 0.054f, 0.523f, 0.055f, 0.310f, SectorVisualStyle.SLIDER_V),
        ScreenSector(MAP_ZOOM_AREA, "Зона зума", SectorGroup.MAP, SectorAnchor.CENTER, 0.440f, 0.440f, 0.24f, 0.18f, SectorVisualStyle.PINCH_ZONE),
        ScreenSector(MAP_WAYPOINT, "Телепорт", SectorGroup.MAP, SectorAnchor.CENTER, 0.550f, 0.720f, 0.065f, 0.10f),
        ScreenSector(MAP_WAYPOINT_ROW, "Строка телеп.", SectorGroup.MAP, SectorAnchor.CENTER, 0.700f, 0.735f, 0.18f, 0.060f),
        ScreenSector(MAP_TELEPORT_BTN, "Кн. Телепорт", SectorGroup.MAP, SectorAnchor.RIGHT, 0.850f, 0.920f, 0.16f, 0.070f),

        // Group 3: Menus / Crafting / NPC
        ScreenSector(UI_CLOSE, "Закрыть ✕", SectorGroup.MENU, SectorAnchor.RIGHT, 0.920f, 0.065f, 0.050f, 0.085f),
        ScreenSector(UI_PRIMARY_BTN, "Создать / Все", SectorGroup.MENU, SectorAnchor.RIGHT, 0.860f, 0.930f, 0.14f, 0.065f),
        ScreenSector(UI_CONFIRM, "Подтвердить", SectorGroup.MENU, SectorAnchor.CENTER, 0.500f, 0.895f, 0.15f, 0.065f),
        ScreenSector(UI_DIALOG_TAP, "Пропуск", SectorGroup.MENU, SectorAnchor.CENTER, 0.725f, 0.845f, 0.14f, 0.080f),
        ScreenSector(UI_CHOICE_1, "Пункт 1", SectorGroup.MENU, SectorAnchor.CENTER, 0.710f, 0.225f, 0.20f, 0.055f),
        ScreenSector(UI_CHOICE_3, "Пункт 3", SectorGroup.MENU, SectorAnchor.CENTER, 0.710f, 0.355f, 0.20f, 0.055f),
        ScreenSector(UI_POPUP_OK, "Окно: ОК", SectorGroup.MENU, SectorAnchor.CENTER, 0.620f, 0.745f, 0.14f, 0.065f),

        // Group 4: Claim & Side Tabs
        ScreenSector(EXP_CLAIM_ALL, "Получить все", SectorGroup.CLAIM, SectorAnchor.LEFT, 0.145f, 0.935f, 0.14f, 0.065f),
        ScreenSector(EXP_REPEAT, "Повтор", SectorGroup.CLAIM, SectorAnchor.CENTER, 0.585f, 0.870f, 0.13f, 0.065f),
        ScreenSector(BP_TAB_TASKS, "Вкладка БП", SectorGroup.CLAIM, SectorAnchor.LEFT, 0.075f, 0.305f, 0.060f, 0.10f),
    )

    /**
     * Adapts a reference sector to any target landscape display using Unity Match-Height scaling
     * and the device's actual cutout safe insets.
     */
    fun adaptForDisplay(
        ref: ScreenSector,
        width: Int,
        height: Int,
        safeInsetLeftPx: Int = 0,
        safeInsetRightPx: Int = 0,
    ): ScreenSector {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val targetAr = w.toFloat() / h.toFloat()
        // Only apply landscape anchor scaling when screen is landscape; otherwise keep ref
        if (targetAr < 1.15f) return ref

        val scaleRatio = REF_ASPECT_RATIO / targetAr
        val actualLeftSafe = (safeInsetLeftPx.toFloat() / w).coerceIn(0f, 0.10f)
        val actualRightSafe = (safeInsetRightPx.toFloat() / w).coerceIn(0f, 0.10f)
        // Games with cutout padding apply at least the real cutout or symmetric safe padding
        val effLeft = maxOf(actualLeftSafe, if (actualLeftSafe == 0f && actualRightSafe == 0f) REF_LEFT_SAFE_PCT * scaleRatio else actualLeftSafe)
        val effRight = maxOf(actualRightSafe, if (actualLeftSafe == 0f && actualRightSafe == 0f) REF_RIGHT_SAFE_PCT * scaleRatio else actualRightSafe)

        val adaptedCx = when (ref.anchor) {
            SectorAnchor.CENTER -> 0.50f + (ref.cx - 0.50f) * scaleRatio
            SectorAnchor.LEFT -> effLeft + (ref.cx - REF_LEFT_SAFE_PCT) * scaleRatio
            SectorAnchor.RIGHT -> (1f - effRight) - ((1f - REF_RIGHT_SAFE_PCT) - ref.cx) * scaleRatio
        }.coerceIn(0.02f, 0.98f)

        val adaptedW = (ref.w * scaleRatio).coerceIn(0.03f, 0.60f)
        return ref.copy(cx = adaptedCx, w = adaptedW)
    }

    fun adaptedDefaults(metrics: ScreenMetrics): List<ScreenSector> =
        referenceSectors().map {
            adaptForDisplay(
                ref = it,
                width = metrics.width,
                height = metrics.height,
                safeInsetLeftPx = metrics.safeInsetLeft,
                safeInsetRightPx = metrics.safeInsetRight,
            )
        }
}
