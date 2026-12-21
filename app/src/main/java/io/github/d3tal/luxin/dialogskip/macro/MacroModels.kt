package io.github.d3tal.luxin.dialogskip.macro

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class StepType {
    TAP,
    HOLD,
    SWIPE,
    PINCH,
    WAIT,
}

/**
 * Extra waypoint appended to a continuous SWIPE gesture without lifting the finger
 * (for smooth joystick steering mid-walk).
 */
data class PathSegment(
    val x: Float,
    val y: Float,
    val moveMs: Int = 120,
    val holdMs: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("moveMs", moveMs)
        put("holdMs", holdMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): PathSegment = PathSegment(
            x = obj.optDouble("x", 0.50).toFloat().coerceIn(0.02f, 0.98f),
            y = obj.optDouble("y", 0.50).toFloat().coerceIn(0.02f, 0.98f),
            moveMs = obj.optInt("moveMs", 120).coerceIn(0, 10_000),
            holdMs = obj.optInt("holdMs", 0).coerceIn(0, 30_000),
        )
    }
}

/**
 * Simultaneous 2nd-finger tap dispatched at [atMs] relative to the start of a SWIPE/HOLD step
 * (for example tapping Jump or Dash while continuously holding the joystick).
 * Optional [sectorId] dynamically resolves coordinates from [SectorStore].
 */
data class OverlayTap(
    val atMs: Int,
    val x: Float,
    val y: Float,
    val durationMs: Int = 60,
    val sectorId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("atMs", atMs)
        put("x", x.toDouble())
        put("y", y.toDouble())
        put("durationMs", durationMs)
        if (!sectorId.isNullOrBlank()) put("sectorId", sectorId)
    }

    companion object {
        fun fromJson(obj: JSONObject): OverlayTap = OverlayTap(
            atMs = obj.optInt("atMs", 0).coerceIn(0, 55_000),
            x = obj.optDouble("x", 0.50).toFloat().coerceIn(0.02f, 0.98f),
            y = obj.optDouble("y", 0.50).toFloat().coerceIn(0.02f, 0.98f),
            durationMs = obj.optInt("durationMs", 60).coerceIn(20, 400),
            sectorId = obj.optString("sectorId").takeIf { it.isNotBlank() },
        )
    }
}

data class MacroStep(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val type: StepType = StepType.TAP,
    val x1: Float = 0.50f,
    val y1: Float = 0.50f,
    /** For SWIPE: end point. For PINCH: x2 = start half-spread, y2 = end half-spread (y2 > x2 = zoom IN). */
    val x2: Float = 0.50f,
    val y2: Float = 0.50f,
    val durationMs: Int = 40,
    val holdEndMs: Int = 0,
    val delayAfterMs: Int = 400,
    val repeatCount: Int = 1,
    val extraSegments: List<PathSegment> = emptyList(),
    val overlayTaps: List<OverlayTap> = emptyList(),
    /** Optional linked sector from [SectorStore] so coordinates adapt automatically per phone. */
    val sectorId: String? = null,
) {
    fun totalGestureDurationMs(): Int = when (type) {
        StepType.SWIPE -> durationMs + holdEndMs + extraSegments.sumOf { it.moveMs + it.holdMs }
        else -> durationMs
    }

    /**
     * Returns a copy of this step with coordinates resolved live against [sectorLookup].
     * - TAP / HOLD / PINCH: replaces (x1, y1) with the calibrated sector center.
     * - SWIPE: shifts (x1, y1), (x2, y2), and all extraSegments by (sector.cx - x1, sector.cy - y1)
     *   so joystick steering vectors follow the calibrated joystick center cleanly.
     * - OverlayTaps with their own sectorId also resolve live.
     */
    fun resolveWithSectors(sectorLookup: (String) -> ScreenSector?): MacroStep {
        val resolvedTaps = if (overlayTaps.any { !it.sectorId.isNullOrBlank() }) {
            overlayTaps.map { tap ->
                val target = tap.sectorId?.let(sectorLookup)
                if (target != null) tap.copy(x = target.cx, y = target.cy) else tap
            }
        } else {
            overlayTaps
        }

        val sector = sectorId?.let(sectorLookup)
        if (sector == null) {
            return if (resolvedTaps === overlayTaps) this else copy(overlayTaps = resolvedTaps)
        }

        return when (type) {
            StepType.TAP, StepType.HOLD, StepType.PINCH -> copy(
                x1 = sector.cx,
                y1 = sector.cy,
                overlayTaps = resolvedTaps,
            )
            StepType.SWIPE -> {
                if (sector.style == SectorVisualStyle.SLIDER_V) {
                    // Swipe directly along the calibrated vertical slider track (bottom thumb -> top max)
                    val swipeUp = y2 <= y1
                    val startY = if (swipeUp) sector.cy + sector.h * 0.25f else sector.cy - sector.h * 0.25f
                    val endY = if (swipeUp) sector.cy - sector.h * 0.36f else sector.cy + sector.h * 0.36f
                    copy(
                        x1 = sector.cx,
                        y1 = startY.coerceIn(0.02f, 0.98f),
                        x2 = sector.cx,
                        y2 = endY.coerceIn(0.02f, 0.98f),
                        overlayTaps = resolvedTaps,
                    )
                } else {
                    val dx = sector.cx - x1
                    val dy = sector.cy - y1
                    copy(
                        x1 = sector.cx,
                        y1 = sector.cy,
                        x2 = (x2 + dx).coerceIn(0.02f, 0.98f),
                        y2 = (y2 + dy).coerceIn(0.02f, 0.98f),
                        extraSegments = extraSegments.map { seg ->
                            seg.copy(
                                x = (seg.x + dx).coerceIn(0.02f, 0.98f),
                                y = (seg.y + dy).coerceIn(0.02f, 0.98f),
                            )
                        },
                        overlayTaps = resolvedTaps,
                    )
                }
            }
            StepType.WAIT -> this
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("type", type.name)
        put("x1", x1.toDouble())
        put("y1", y1.toDouble())
        put("x2", x2.toDouble())
        put("y2", y2.toDouble())
        put("durationMs", durationMs)
        put("holdEndMs", holdEndMs)
        put("delayAfterMs", delayAfterMs)
        put("repeatCount", repeatCount)
        if (!sectorId.isNullOrBlank()) put("sectorId", sectorId)
        if (extraSegments.isNotEmpty()) {
            put("extraSegments", JSONArray().apply { extraSegments.forEach { put(it.toJson()) } })
        }
        if (overlayTaps.isNotEmpty()) {
            put("overlayTaps", JSONArray().apply { overlayTaps.forEach { put(it.toJson()) } })
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroStep {
            val type = runCatching { StepType.valueOf(obj.optString("type", StepType.TAP.name)) }
                .getOrDefault(StepType.TAP)
            val segArr = obj.optJSONArray("extraSegments")
            val segments = if (segArr != null && segArr.length() > 0) {
                ArrayList<PathSegment>(segArr.length()).apply {
                    for (i in 0 until segArr.length()) {
                        segArr.optJSONObject(i)?.let { add(PathSegment.fromJson(it)) }
                    }
                }
            } else {
                emptyList()
            }
            val tapArr = obj.optJSONArray("overlayTaps")
            val taps = if (tapArr != null && tapArr.length() > 0) {
                ArrayList<OverlayTap>(tapArr.length()).apply {
                    for (i in 0 until tapArr.length()) {
                        tapArr.optJSONObject(i)?.let { add(OverlayTap.fromJson(it)) }
                    }
                }
            } else {
                emptyList()
            }
            return MacroStep(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                label = obj.optString("label", ""),
                type = type,
                x1 = obj.optDouble("x1", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                y1 = obj.optDouble("y1", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                x2 = obj.optDouble("x2", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                y2 = obj.optDouble("y2", 0.50).toFloat().coerceIn(0.02f, 0.98f),
                durationMs = obj.optInt("durationMs", 40).coerceIn(15, 30_000),
                holdEndMs = obj.optInt("holdEndMs", 0).coerceIn(0, 30_000),
                delayAfterMs = obj.optInt("delayAfterMs", 400).coerceIn(0, 60_000),
                repeatCount = obj.optInt("repeatCount", 1).coerceIn(1, 50),
                extraSegments = segments,
                overlayTaps = taps,
                sectorId = obj.optString("sectorId").takeIf { it.isNotBlank() },
            )
        }
    }
}

data class MacroPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    /** 1 = run once, 0 = loop indefinitely until stopped, N = repeat N times. */
    val repeatRuns: Int = 1,
    val steps: List<MacroStep> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("repeatRuns", repeatRuns)
        put("steps", JSONArray().apply { steps.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroPreset {
            val arr = obj.optJSONArray("steps") ?: JSONArray()
            val list = ArrayList<MacroStep>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                list.add(MacroStep.fromJson(item))
            }
            return MacroPreset(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = obj.optString("name", "Пресет").ifBlank { "Пресет" },
                repeatRuns = obj.optInt("repeatRuns", 1).coerceIn(0, 999),
                steps = list,
            )
        }
    }
}

data class MacroProgress(
    val presetId: String,
    val presetName: String,
    val stepIndex: Int,
    val totalSteps: Int,
    val stepLabel: String,
    val runIndex: Int,
    val totalRuns: Int,
)
