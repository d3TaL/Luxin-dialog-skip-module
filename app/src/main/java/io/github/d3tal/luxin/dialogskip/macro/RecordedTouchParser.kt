package io.github.d3tal.luxin.dialogskip.macro

import android.view.Surface
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure, JVM-testable Linux `getevent` multi-touch parser & macro compiler.
 * Converts raw Shizuku `getevent -lp` / `getevent -lt` streams into exact relative-coordinate
 * [MacroStep] sequences (TAP, HOLD, SWIPE+HOLD, multi-segment joystick walks, simultaneous
 * 2nd-finger overlay taps, and 2-finger PINCH gestures).
 */
object RecordedTouchParser {

    data class TouchDeviceInfo(
        val path: String,
        val name: String,
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int,
        val isDirect: Boolean,
    )

    data class TimedPoint(
        val tMs: Long,
        val xPct: Float,
        val yPct: Float,
    )

    data class FingerTrace(
        val startMs: Long,
        val endMs: Long,
        val points: List<TimedPoint>,
    ) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
    }

    private val DEVICE_HEADER_REGEX = Regex("""add device \d+:\s*(/dev/input/event\d+)""")
    private val DEVICE_NAME_REGEX = Regex("""name:\s*"([^"]*)"""")
    private val AXIS_X_REGEX = Regex("""(?:ABS_MT_POSITION_X|0035)\s*:\s*.*min\s+(-?\d+),\s*max\s+(-?\d+)""")
    private val AXIS_Y_REGEX = Regex("""(?:ABS_MT_POSITION_Y|0036)\s*:\s*.*min\s+(-?\d+),\s*max\s+(-?\d+)""")

    /**
     * Parses `getevent -lp` output and selects the primary finger touchscreen device
     * (deprioritizing S-Pen / stylus / virtual / fingerprint input nodes).
     */
    fun pickBestTouchDevice(geteventLpOutput: String): TouchDeviceInfo? {
        val candidates = ArrayList<TouchDeviceInfo>()
        var curPath: String? = null
        var curName = ""
        var minX = 0
        var maxX = -1
        var minY = 0
        var maxY = -1
        var direct = false

        fun flush() {
            val p = curPath ?: return
            if (maxX > minX + 50 && maxY > minY + 50) {
                candidates.add(TouchDeviceInfo(p, curName, minX, maxX, minY, maxY, direct))
            }
        }

        for (rawLine in geteventLpOutput.lineSequence()) {
            val line = rawLine.trim()
            val devMatch = DEVICE_HEADER_REGEX.find(line)
            if (devMatch != null) {
                flush()
                curPath = devMatch.groupValues[1]
                curName = ""
                minX = 0
                maxX = -1
                minY = 0
                maxY = -1
                direct = false
                continue
            }
            if (curPath == null) continue

            DEVICE_NAME_REGEX.find(line)?.let { curName = it.groupValues[1] }
            if (line.contains("INPUT_PROP_DIRECT") || line.contains("DIRECT")) {
                direct = true
            }
            AXIS_X_REGEX.find(line)?.let { m ->
                minX = m.groupValues[1].toIntOrNull() ?: 0
                maxX = m.groupValues[2].toIntOrNull() ?: -1
            }
            AXIS_Y_REGEX.find(line)?.let { m ->
                minY = m.groupValues[1].toIntOrNull() ?: 0
                maxY = m.groupValues[2].toIntOrNull() ?: -1
            }
        }
        flush()

        if (candidates.isEmpty()) return null
        return candidates.maxByOrNull { dev ->
            val lower = dev.name.lowercase()
            var score = 0
            if (dev.isDirect) score += 40
            if (lower.contains("touch") || lower.contains("fts") || lower.contains("goodix") ||
                lower.contains("synaptics") || lower.contains("novatek") || lower.contains("himax") ||
                lower.contains("ilitek") || lower.contains("atmel")
            ) {
                score += 100
            }
            if (lower.contains("sec_touchscreen")) score += 40
            if (lower.contains("pen") || lower.contains("stylus") || lower.contains("wacom") ||
                lower.contains("fingerprint") || lower.contains("uinput") || lower.contains("virtual")
            ) {
                score -= 120
            }
            score
        }
    }

    /**
     * Transforms raw portrait hardware coordinates into current display-rotation normalized (0..1) coords.
     */
    fun mapRawToScreenPercent(
        rawX: Int,
        rawY: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
        rotation: Int,
    ): Pair<Float, Float> {
        val spanX = (maxX - minX).coerceAtLeast(1).toFloat()
        val spanY = (maxY - minY).coerceAtLeast(1).toFloat()
        val nx = ((rawX - minX).toFloat() / spanX).coerceIn(0f, 1f)
        val ny = ((rawY - minY).toFloat() / spanY).coerceIn(0f, 1f)

        val (sx, sy) = when (rotation) {
            Surface.ROTATION_90 -> ny to (1f - nx)
            Surface.ROTATION_180 -> (1f - nx) to (1f - ny)
            Surface.ROTATION_270 -> (1f - ny) to nx
            else -> nx to ny
        }
        return sx.coerceIn(0.02f, 0.98f) to sy.coerceIn(0.02f, 0.98f)
    }

    /**
     * Stateful Linux Multi-Touch Protocol B stream assembler (`getevent -lt`).
     * Thread-safe for live streaming from Binder callbacks while UI reads live gesture count.
     */
    class LiveTouchAssembler(
        private val minX: Int,
        private val maxX: Int,
        private val minY: Int,
        private val maxY: Int,
        private val rotationProvider: () -> Int,
    ) {
        private val lock = Any()
        private var currentSlot = 0
        private var lastTimestampMs = 0L

        private class ActiveSlot(
            val trackingId: Int,
            val startMs: Long,
            var rawX: Int,
            var rawY: Int,
            var hasX: Boolean,
            var hasY: Boolean,
            var dirty: Boolean,
            val points: MutableList<TimedPoint>,
        )

        private val activeSlots = HashMap<Int, ActiveSlot>()
        private val lastSlotRawX = HashMap<Int, Int>()
        private val lastSlotRawY = HashMap<Int, Int>()
        private val completedTraces = ArrayList<FingerTrace>()

        private val LINE_REGEX = Regex("""\[\s*(\d+)\.(\d+)\]\s+\S+\s+(\S+)\s+([0-9a-fA-F]+)""")

        val completedCount: Int
            get() = synchronized(lock) { completedTraces.size }

        fun feedLine(line: String) {
            val m = LINE_REGEX.find(line) ?: return
            val sec = m.groupValues[1].toLongOrNull() ?: return
            val usecStr = m.groupValues[2].padEnd(6, '0').take(6)
            val usec = usecStr.toLongOrNull() ?: 0L
            val tMs = sec * 1000L + usec / 1000L
            val code = m.groupValues[3]
            val hexVal = m.groupValues[4]
            val value = hexVal.toLongOrNull(16)?.toInt() ?: return

            synchronized(lock) {
                lastTimestampMs = tMs
                when (code) {
                    "ABS_MT_SLOT", "002f" -> {
                        currentSlot = value.coerceIn(0, 15)
                    }
                    "ABS_MT_TRACKING_ID", "0039" -> {
                        if (value == -1 || hexVal.equals("ffffffff", ignoreCase = true)) {
                            // Finger lifted on currentSlot
                            finishSlotLocked(currentSlot, tMs)
                        } else {
                            // New finger down on currentSlot (preserve kernel-cached slot X/Y per MT Protocol B)
                            finishSlotLocked(currentSlot, tMs)
                            val prevX = lastSlotRawX[currentSlot]
                            val prevY = lastSlotRawY[currentSlot]
                            activeSlots[currentSlot] = ActiveSlot(
                                trackingId = value,
                                startMs = tMs,
                                rawX = prevX ?: minX,
                                rawY = prevY ?: minY,
                                hasX = prevX != null,
                                hasY = prevY != null,
                                dirty = true,
                                points = ArrayList(32),
                            )
                        }
                    }
                    "ABS_MT_POSITION_X", "0035" -> {
                        lastSlotRawX[currentSlot] = value
                        val slot = activeSlots.getOrPut(currentSlot) {
                            val prevY = lastSlotRawY[currentSlot]
                            ActiveSlot(0, tMs, value, prevY ?: minY, true, prevY != null, true, ArrayList(32))
                        }
                        slot.rawX = value
                        slot.hasX = true
                        slot.dirty = true
                    }
                    "ABS_MT_POSITION_Y", "0036" -> {
                        lastSlotRawY[currentSlot] = value
                        val slot = activeSlots.getOrPut(currentSlot) {
                            val prevX = lastSlotRawX[currentSlot]
                            ActiveSlot(0, tMs, prevX ?: minX, value, prevX != null, true, true, ArrayList(32))
                        }
                        slot.rawY = value
                        slot.hasY = true
                        slot.dirty = true
                    }
                    "SYN_REPORT", "0000" -> {
                        val rot = rotationProvider()
                        for (slot in activeSlots.values) {
                            if (slot.hasX && slot.hasY && (slot.dirty || slot.points.isEmpty())) {
                                val (sx, sy) = mapRawToScreenPercent(
                                    slot.rawX, slot.rawY, minX, maxX, minY, maxY, rot,
                                )
                                val last = slot.points.lastOrNull()
                                if (last == null || tMs - last.tMs >= 20L || hypot((sx - last.xPct).toDouble(), (sy - last.yPct).toDouble()) >= 0.008) {
                                    slot.points.add(TimedPoint(tMs, sx, sy))
                                }
                                slot.dirty = false
                            }
                        }
                    }
                }
            }
        }

        private fun finishSlotLocked(slotId: Int, endMs: Long) {
            val slot = activeSlots.remove(slotId) ?: return
            if (slot.hasX && slot.hasY) {
                val rot = rotationProvider()
                val (sx, sy) = mapRawToScreenPercent(slot.rawX, slot.rawY, minX, maxX, minY, maxY, rot)
                val last = slot.points.lastOrNull()
                if (last == null || endMs > last.tMs) {
                    slot.points.add(TimedPoint(endMs, sx, sy))
                }
            }
            if (slot.points.isNotEmpty()) {
                val start = slot.points.first().tMs
                val end = max(endMs, slot.points.last().tMs)
                completedTraces.add(FingerTrace(start, end, slot.points.toList()))
            }
        }

        /**
         * Closes any remaining traces, strips out the tap on the floating Stop pill (if any),
         * and compiles everything into replay-ready [MacroStep]s.
         */
        fun finishAndCompile(
            ignoreTopControlZone: Boolean = true,
            labelPrefix: String = "Запись",
        ): List<MacroStep> {
            val snapshot = synchronized(lock) {
                val remainingKeys = activeSlots.keys.toList()
                for (k in remainingKeys) {
                    // Ignore a freshly pressed finger on the Stop button (< 220ms before stop)
                    val s = activeSlots[k]
                    if (s != null && lastTimestampMs - s.startMs < 220L && ignoreTopControlZone) {
                        activeSlots.remove(k)
                    } else {
                        finishSlotLocked(k, lastTimestampMs)
                    }
                }
                completedTraces.toList()
            }
            return compileTracesToSteps(
                traces = snapshot,
                ignoreTopControlZone = ignoreTopControlZone,
                labelPrefix = labelPrefix,
            )
        }
    }

    /**
     * Compiles recorded finger traces into clean [MacroStep]s, automatically recognizing:
     * - Short stationary contacts -> TAP
     * - Long stationary contacts -> HOLD
     * - Single-finger drags / joystick walks -> SWIPE + exact holdEndMs + extraSegments
     * - Concurrent primary walk + short 2nd-finger taps -> SWIPE + OverlayTaps (Jump/Dash!)
     * - Concurrent opposite-moving 2 fingers -> PINCH
     */
    fun compileTracesToSteps(
        traces: List<FingerTrace>,
        ignoreTopControlZone: Boolean = true,
        labelPrefix: String = "Запись",
    ): List<MacroStep> {
        val sorted = traces
            .filter { it.points.isNotEmpty() }
            .sortedBy { it.startMs }
            .toMutableList()

        // Strip trailing tap on the top-center floating Stop/Save pill
        if (ignoreTopControlZone && sorted.isNotEmpty()) {
            val last = sorted.last()
            val p0 = last.points.first()
            val move = maxDisplacement(last.points)
            if (last.durationMs < 450L && move < 0.04f && p0.xPct in 0.22f..0.78f && p0.yPct <= 0.14f) {
                sorted.removeAt(sorted.lastIndex)
            }
        }
        if (sorted.isEmpty()) return emptyList()

        // Group temporally overlapping traces into multi-touch gesture clusters
        val clusters = ArrayList<MutableList<FingerTrace>>()
        for (tr in sorted) {
            val cur = clusters.lastOrNull()
            if (cur == null) {
                clusters.add(mutableListOf(tr))
            } else {
                val clusterEnd = cur.maxOf { it.endMs }
                if (tr.startMs < clusterEnd) {
                    cur.add(tr)
                } else {
                    clusters.add(mutableListOf(tr))
                }
            }
        }

        val steps = ArrayList<MacroStep>(clusters.size)
        for (i in clusters.indices) {
            val cluster = clusters[i]
            val clusterEnd = cluster.maxOf { it.endMs }
            val nextStart = clusters.getOrNull(i + 1)?.minOf { it.startMs }
            val delayAfter = if (nextStart != null) {
                (nextStart - clusterEnd).coerceIn(50L, 25_000L).toInt()
            } else {
                400
            }
            val stepNum = i + 1
            val compiled = compileCluster(cluster, delayAfter, "$labelPrefix #$stepNum")
            steps.add(compiled)
        }
        return steps
    }

    private fun compileCluster(
        cluster: List<FingerTrace>,
        delayAfterMs: Int,
        defaultLabel: String,
    ): MacroStep {
        if (cluster.size == 1) {
            return compileSingleTrace(cluster.first(), emptyList(), delayAfterMs, defaultLabel)
        }

        // Check for 2-finger pinch (2 simultaneous moving traces with diverging/converging distance)
        if (cluster.size == 2) {
            val a = cluster[0]
            val b = cluster[1]
            val startGap = abs(a.startMs - b.startMs)
            val dispA = maxDisplacement(a.points)
            val dispB = maxDisplacement(b.points)
            if (startGap <= 280L && dispA >= 0.04f && dispB >= 0.04f) {
                val a0 = a.points.first()
                val a1 = a.points.last()
                val b0 = b.points.first()
                val b1 = b.points.last()
                val d0 = hypot((a0.xPct - b0.xPct).toDouble(), (a0.yPct - b0.yPct).toDouble()).toFloat()
                val d1 = hypot((a1.xPct - b1.xPct).toDouble(), (a1.yPct - b1.yPct).toDouble()).toFloat()
                if (abs(d1 - d0) >= 0.06f) {
                    val cx = ((a0.xPct + b0.xPct) * 0.5f).coerceIn(0.05f, 0.95f)
                    val cy = ((a0.yPct + b0.yPct) * 0.5f).coerceIn(0.05f, 0.95f)
                    val dur = max(a.durationMs, b.durationMs).coerceIn(150L, 4_000L).toInt()
                    return MacroStep(
                        label = "Зум (${if (d1 > d0) "+" else "−"})",
                        type = StepType.PINCH,
                        x1 = cx,
                        y1 = cy,
                        x2 = (d0 * 0.5f).coerceIn(0.03f, 0.35f),
                        y2 = (d1 * 0.5f).coerceIn(0.03f, 0.42f),
                        durationMs = dur,
                        delayAfterMs = delayAfterMs,
                    )
                }
            }
        }

        // Primary trace = longest duration (e.g. joystick walk); concurrent shorter traces = OverlayTaps (Jump/Dash!)
        val primary = cluster.maxBy { it.durationMs }
        val overlayTaps = cluster
            .filter { it !== primary }
            .mapNotNull { sub ->
                val p0 = sub.points.first()
                val offset = (sub.startMs - primary.startMs).coerceIn(15L, (primary.durationMs - 30L).coerceAtLeast(15L))
                val dur = sub.durationMs.coerceIn(30L, 350L).toInt()
                OverlayTap(
                    atMs = offset.toInt(),
                    x = p0.xPct,
                    y = p0.yPct,
                    durationMs = dur,
                )
            }
            .sortedBy { it.atMs }

        return compileSingleTrace(primary, overlayTaps, delayAfterMs, defaultLabel)
    }

    private fun compileSingleTrace(
        trace: FingerTrace,
        overlayTaps: List<OverlayTap>,
        delayAfterMs: Int,
        defaultLabel: String,
    ): MacroStep {
        val pts = trace.points
        val p0 = pts.first()
        val disp = maxDisplacement(pts)
        val totalDur = trace.durationMs.coerceIn(25L, 55_000L).toInt()

        // Stationary touch -> TAP or HOLD
        if (disp < 0.024f) {
            return if (totalDur < 220 && overlayTaps.isEmpty()) {
                MacroStep(
                    label = defaultLabel,
                    type = StepType.TAP,
                    x1 = p0.xPct,
                    y1 = p0.yPct,
                    durationMs = totalDur.coerceIn(30, 140),
                    delayAfterMs = delayAfterMs,
                )
            } else {
                MacroStep(
                    label = "Удержание (${"%.1f".format(totalDur / 1000f)}с)",
                    type = StepType.HOLD,
                    x1 = p0.xPct,
                    y1 = p0.yPct,
                    durationMs = totalDur.coerceIn(100, 30_000),
                    delayAfterMs = delayAfterMs,
                    overlayTaps = overlayTaps,
                )
            }
        }

        // Moving touch -> compress into clean (move, hold) keyframe segments
        data class KeyPhase(val x: Float, val y: Float, val moveMs: Int, val holdMs: Int)

        val phases = ArrayList<KeyPhase>()
        var anchorIdx = 0
        var i = 1
        while (i < pts.size) {
            val anchor = pts[anchorIdx]
            // Advance while moving cleanly toward a new stationary plateau or significant direction change
            var bestIdx = i
            while (bestIdx + 1 < pts.size) {
                val cur = pts[bestIdx]
                val next = pts[bestIdx + 1]
                val distFromAnchor = distNorm(anchor, cur)
                val stepDelta = distNorm(cur, next)
                val dtFromAnchor = cur.tMs - anchor.tMs
                // Break into a new keyframe when:
                // 1) finger paused (stepDelta tiny & moved away from anchor), OR
                // 2) significant time & displacement accumulated (captures smooth steering curves!)
                if (distFromAnchor >= 0.025f && stepDelta < 0.012f && (next.tMs - cur.tMs) >= 60L) {
                    break
                }
                if (distFromAnchor >= 0.055f && dtFromAnchor >= 160L) {
                    break
                }
                bestIdx++
            }

            val dest = pts[bestIdx]
            val moveDur = (dest.tMs - anchor.tMs).coerceAtLeast(20L)

            // Measure how long finger held near `dest` (within 2.2% radius)
            var holdEndIdx = bestIdx
            while (holdEndIdx + 1 < pts.size && distNorm(dest, pts[holdEndIdx + 1]) <= 0.022f) {
                holdEndIdx++
            }
            val holdDur = (pts[holdEndIdx].tMs - dest.tMs).coerceAtLeast(0L)

            phases.add(
                KeyPhase(
                    x = dest.xPct,
                    y = dest.yPct,
                    moveMs = moveDur.toInt().coerceIn(20, 10_000),
                    holdMs = if (holdDur >= 50L) holdDur.toInt().coerceIn(0, 30_000) else 0,
                ),
            )
            anchorIdx = holdEndIdx
            i = holdEndIdx + 1
        }

        if (phases.isEmpty()) {
            val pLast = pts.last()
            return MacroStep(
                label = "Свайп",
                type = StepType.SWIPE,
                x1 = p0.xPct,
                y1 = p0.yPct,
                x2 = pLast.xPct,
                y2 = pLast.yPct,
                durationMs = totalDur.coerceIn(40, 10_000),
                holdEndMs = 0,
                delayAfterMs = delayAfterMs,
                overlayTaps = overlayTaps,
            )
        }

        val first = phases.first()
        val extra = if (phases.size > 1) {
            phases.drop(1).map { kp ->
                PathSegment(x = kp.x, y = kp.y, moveMs = kp.moveMs, holdMs = kp.holdMs)
            }
        } else {
            emptyList()
        }

        val label = when {
            overlayTaps.isNotEmpty() -> "Движение ${"%.1f".format(totalDur / 1000f)}с (+${overlayTaps.size})"
            first.holdMs >= 300 || extra.isNotEmpty() -> "Движение (${"%.1f".format(totalDur / 1000f)}с)"
            else -> "Свайп (${totalDur}мс)"
        }

        return MacroStep(
            label = label,
            type = StepType.SWIPE,
            x1 = p0.xPct,
            y1 = p0.yPct,
            x2 = first.x,
            y2 = first.y,
            durationMs = first.moveMs,
            holdEndMs = first.holdMs,
            delayAfterMs = delayAfterMs,
            extraSegments = extra,
            overlayTaps = overlayTaps,
        )
    }

    private fun maxDisplacement(pts: List<TimedPoint>): Float {
        val p0 = pts.first()
        var best = 0f
        for (p in pts) {
            val d = distNorm(p0, p)
            if (d > best) best = d
        }
        return best
    }

    private fun distNorm(a: TimedPoint, b: TimedPoint): Float =
        hypot((b.xPct - a.xPct).toDouble(), (b.yPct - a.yPct).toDouble()).toFloat()
}
