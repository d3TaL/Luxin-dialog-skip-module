package io.github.d3tal.luxin.dialogskip.macro

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class StepType {
    TAP,
    HOLD,
    SWIPE,
    WAIT,
}

data class MacroStep(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val type: StepType = StepType.TAP,
    val x1: Float = 0.50f,
    val y1: Float = 0.50f,
    val x2: Float = 0.50f,
    val y2: Float = 0.50f,
    val durationMs: Int = 40,
    val holdEndMs: Int = 0,
    val delayAfterMs: Int = 400,
    val repeatCount: Int = 1,
) {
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
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroStep {
            val type = runCatching { StepType.valueOf(obj.optString("type", StepType.TAP.name)) }
                .getOrDefault(StepType.TAP)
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
