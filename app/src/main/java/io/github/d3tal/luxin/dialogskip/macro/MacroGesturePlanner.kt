package io.github.d3tal.luxin.dialogskip.macro

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/**
 * Pure, platform-independent gesture timeline planner that compiles a Swipe+Hold,
 * multi-segment joystick walk, or slider drag into ONE SINGLE atomic constant-speed polyline
 * plus optional simultaneous 2nd-finger overlay taps.
 *
 * Why atomic single-stroke instead of `continueStroke`?
 * On newer Android/Samsung builds, `continueStroke` across IPC callbacks can drop or cancel
 * virtual touches (causing a brief swipe with no hold). Encoding hold time via exact-length
 * sub-5px micro-oscillations at the held point keeps the entire walk + simultaneous Jump/Dash
 * inside a single `GestureDescription` executed natively by system_server with zero drift.
 */
object MacroGesturePlanner {

    data class PathPoint(
        val x: Float,
        val y: Float,
    )

    data class OverlayTapPlan(
        val startTimeMs: Int,
        val durationMs: Int,
        val xPx: Float,
        val yPx: Float,
    )

    data class AtomicGesturePlan(
        val points: List<PathPoint>,
        val totalDurationMs: Int,
        val overlayTaps: List<OverlayTapPlan>,
    )

    private data class FingerPhase(
        val startMs: Int,
        val endMs: Int,
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
    ) {
        val durationMs: Int get() = (endMs - startMs).coerceAtLeast(1)
        val distancePx: Float get() = hypot((toX - fromX).toDouble(), (toY - fromY).toDouble()).toFloat()
    }

    fun toPixel(xPct: Float, yPct: Float, width: Int, height: Int): Pair<Float, Float> {
        val safeW = width.coerceAtLeast(2)
        val safeH = height.coerceAtLeast(2)
        val x = (safeW * xPct.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeW - 1).toFloat())
        val y = (safeH * yPct.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeH - 1).toFloat())
        return x to y
    }

    /**
     * Builds a single constant-speed polyline [AtomicGesturePlan] covering all moves, holds,
     * and optional [startDwellMs] (e.g. 60ms press lock on a slider thumb before dragging).
     */
    fun buildAtomicPlan(
        step: MacroStep,
        screenWidth: Int,
        screenHeight: Int,
        startDwellMs: Int = 0,
    ): AtomicGesturePlan {
        val safeW = screenWidth.coerceAtLeast(2)
        val safeH = screenHeight.coerceAtLeast(2)
        val phases = ArrayList<FingerPhase>()
        var curT = 0
        var (curX, curY) = toPixel(step.x1, step.y1, safeW, safeH)
        val (x2Px, y2Px) = toPixel(step.x2, step.y2, safeW, safeH)

        if (step.type == StepType.HOLD) {
            val dur = step.durationMs.coerceIn(40, 55_000)
            phases.add(FingerPhase(0, dur, curX, curY, curX, curY))
            curT = dur
        } else {
            val dwell = startDwellMs.coerceIn(0, 2000)
            if (dwell >= 15) {
                phases.add(FingerPhase(curT, curT + dwell, curX, curY, curX, curY))
                curT += dwell
            }

            val move0 = step.durationMs.coerceIn(20, 10_000)
            phases.add(FingerPhase(curT, curT + move0, curX, curY, x2Px, y2Px))
            curT += move0
            curX = x2Px
            curY = y2Px

            val hold0 = step.holdEndMs.coerceIn(0, 30_000)
            if (hold0 >= 10) {
                phases.add(FingerPhase(curT, curT + hold0, curX, curY, curX, curY))
                curT += hold0
            }

            for (seg in step.extraSegments) {
                val (nx, ny) = toPixel(seg.x, seg.y, safeW, safeH)
                val segMove = seg.moveMs.coerceIn(0, 10_000)
                if (segMove >= 10) {
                    phases.add(FingerPhase(curT, curT + segMove, curX, curY, nx, ny))
                    curT += segMove
                    curX = nx
                    curY = ny
                } else {
                    curX = nx
                    curY = ny
                }
                val segHold = seg.holdMs.coerceIn(0, 30_000)
                if (segHold >= 10) {
                    phases.add(FingerPhase(curT, curT + segHold, curX, curY, curX, curY))
                    curT += segHold
                }
            }
        }

        val totalMs = curT.coerceIn(20, 58_000)
        if (phases.isEmpty()) {
            return AtomicGesturePlan(
                points = listOf(PathPoint(curX, curY), PathPoint((curX + 1f).coerceAtMost(safeW - 1f), curY)),
                totalDurationMs = totalMs,
                overlayTaps = emptyList(),
            )
        }

        // Uniform arc-length speed so Android's PathMeasure reaches every phase transition at exact ms
        var vMax = 0.08f // px/ms minimum so pure holds still produce a valid non-zero path
        for (p in phases) {
            val v = p.distancePx / p.durationMs.toFloat()
            if (v > vMax) vMax = v
        }

        val pts = ArrayList<PathPoint>(256)
        pts.add(PathPoint(phases.first().fromX, phases.first().fromY))

        val baseAmp = (safeH * 0.0042f).coerceIn(2.5f, 6.0f)

        for (p in phases) {
            val targetLen = vMax * p.durationMs.toFloat()
            val moveLen = p.distancePx
            if (moveLen >= 0.5f) {
                pts.add(PathPoint(p.toX, p.toY))
            }
            val holdLen = (targetLen - moveLen).coerceAtLeast(0f)
            if (holdLen >= 0.5f) {
                appendMicroHold(pts, p.toX, p.toY, holdLen, baseAmp, safeW, safeH)
            }
        }

        // Ensure path always has at least 2 points and non-zero length
        if (pts.size < 2) {
            val p0 = pts.first()
            pts.add(PathPoint((p0.x + 1.5f).coerceAtMost(safeW - 1f), p0.y))
        }

        val taps = step.overlayTaps
            .sortedBy { it.atMs }
            .mapNotNull { tap ->
                val dur = tap.durationMs.coerceIn(25, 400)
                val start = (tap.atMs + startDwellMs).coerceIn(15, (totalMs - dur - 10).coerceAtLeast(15))
                if (start + dur > totalMs) {
                    null
                } else {
                    val (tx, ty) = toPixel(tap.x, tap.y, safeW, safeH)
                    OverlayTapPlan(
                        startTimeMs = start,
                        durationMs = dur,
                        xPx = tx,
                        yPx = ty,
                    )
                }
            }

        return AtomicGesturePlan(
            points = pts,
            totalDurationMs = totalMs,
            overlayTaps = taps,
        )
    }

    /**
     * Appends tiny symmetric micro-oscillations centered at ([cx], [cy]) whose total Euclidean
     * arc length matches [lengthPx] accurately while keeping the pointer locked on the target.
     */
    private fun appendMicroHold(
        out: MutableList<PathPoint>,
        cx: Float,
        cy: Float,
        lengthPx: Float,
        baseAmp: Float,
        screenW: Int,
        screenH: Int,
    ) {
        val maxLegs = 220
        val amp = max(baseAmp, lengthPx / (maxLegs * 2f)).coerceAtMost(10f)
        val xPlus = (cx + amp).coerceIn(2f, (screenW - 2).toFloat())
        val xMinus = (cx - amp).coerceIn(2f, (screenW - 2).toFloat())
        val spanX = abs(xPlus - xMinus)

        // Fallback to vertical micro-oscillation if clamped against horizontal screen edge
        val useVertical = spanX < 1.0f
        val yPlus = (cy + amp).coerceIn(2f, (screenH - 2).toFloat())
        val yMinus = (cy - amp).coerceIn(2f, (screenH - 2).toFloat())

        var rem = lengthPx
        var curX = cx
        var curY = cy
        var toggle = true

        // Maximum iterations guard
        val maxIter = ceil(lengthPx / 1.0f).toInt().coerceAtMost(1200)
        var iter = 0
        while (rem > 0.5f && iter < maxIter) {
            iter++
            val nextX = if (useVertical) cx else if (toggle) xPlus else xMinus
            val nextY = if (useVertical) (if (toggle) yPlus else yMinus) else cy
            val segDist = hypot((nextX - curX).toDouble(), (nextY - curY).toDouble()).toFloat()
            if (segDist < 0.2f) break

            if (rem <= segDist) {
                val frac = (rem / segDist).coerceIn(0f, 1f)
                val fx = curX + (nextX - curX) * frac
                val fy = curY + (nextY - curY) * frac
                out.add(PathPoint(fx, fy))
                curX = fx
                curY = fy
                rem = 0f
            } else {
                out.add(PathPoint(nextX, nextY))
                curX = nextX
                curY = nextY
                rem -= segDist
                toggle = !toggle
            }
        }
        // Return cleanly to exact anchor point if within tiny distance
        if (hypot((cx - curX).toDouble(), (cy - curY).toDouble()) > 0.2) {
            out.add(PathPoint(cx, cy))
        }
    }

    /** Computes total Euclidean path length of a planned point list (used in unit tests). */
    internal fun computePolylineLength(points: List<PathPoint>): Float {
        var total = 0f
        for (i in 1 until points.size) {
            total += hypot(
                (points[i].x - points[i - 1].x).toDouble(),
                (points[i].y - points[i - 1].y).toDouble(),
            ).toFloat()
        }
        return total
    }

    /** Samples position along [points] at fraction [fraction] in 0..1 (mirrors Android PathMeasure). */
    internal fun sampleAtFraction(points: List<PathPoint>, fraction: Float): PathPoint {
        if (points.isEmpty()) return PathPoint(0f, 0f)
        if (points.size == 1) return points.first()
        val total = computePolylineLength(points)
        if (total <= 0.001f) return points.first()
        val target = total * fraction.coerceIn(0f, 1f)
        var acc = 0f
        for (i in 1 until points.size) {
            val seg = hypot(
                (points[i].x - points[i - 1].x).toDouble(),
                (points[i].y - points[i - 1].y).toDouble(),
            ).toFloat()
            if (acc + seg >= target && seg > 0.0001f) {
                val f = ((target - acc) / seg).coerceIn(0f, 1f)
                return PathPoint(
                    points[i - 1].x + (points[i].x - points[i - 1].x) * f,
                    points[i - 1].y + (points[i].y - points[i - 1].y) * f,
                )
            }
            acc += seg
        }
        return points.last()
    }
}
