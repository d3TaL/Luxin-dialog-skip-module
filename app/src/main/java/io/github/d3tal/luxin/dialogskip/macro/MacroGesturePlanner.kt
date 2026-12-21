package io.github.d3tal.luxin.dialogskip.macro

import kotlin.math.abs

/**
 * Pure, platform-independent gesture timeline planner for continuous multi-segment swipes/walks
 * with optional simultaneous 2nd-finger overlay taps (e.g. Jump or Dash while holding joystick).
 */
object MacroGesturePlanner {

    data class OverlayTapInSlice(
        val offsetMs: Int,
        val xPx: Float,
        val yPx: Float,
        val durationMs: Int,
    )

    data class GestureSlice(
        val startMs: Int,
        val endMs: Int,
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
        val tap: OverlayTapInSlice? = null,
    ) {
        val durationMs: Int get() = (endMs - startMs).coerceAtLeast(10)
        val isHold: Boolean get() = abs(toX - fromX) < 0.5f && abs(toY - fromY) < 0.5f
    }

    private data class FingerPhase(
        val startMs: Int,
        val endMs: Int,
        val fromX: Float,
        val fromY: Float,
        val toX: Float,
        val toY: Float,
    ) {
        fun positionAt(tMs: Int): Pair<Float, Float> {
            val span = (endMs - startMs).coerceAtLeast(1)
            val f = ((tMs - startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
            return (fromX + (toX - fromX) * f) to (fromY + (toY - fromY) * f)
        }
    }

    private data class TapWindow(
        val winStart: Int,
        val winEnd: Int,
        val tapAt: Int,
        val xPx: Float,
        val yPx: Float,
        val tapDur: Int,
    )

    fun toPixel(xPct: Float, yPct: Float, width: Int, height: Int): Pair<Float, Float> {
        val safeW = width.coerceAtLeast(2)
        val safeH = height.coerceAtLeast(2)
        val x = (safeW * xPct.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeW - 1).toFloat())
        val y = (safeH * yPct.coerceIn(0.02f, 0.98f)).coerceIn(1f, (safeH - 1).toFloat())
        return x to y
    }

    fun buildSlices(step: MacroStep, screenWidth: Int, screenHeight: Int): List<GestureSlice> {
        val phases = ArrayList<FingerPhase>()
        var curT = 0
        var (curX, curY) = toPixel(step.x1, step.y1, screenWidth, screenHeight)
        val (x2Px, y2Px) = toPixel(step.x2, step.y2, screenWidth, screenHeight)

        if (step.type == StepType.HOLD) {
            val dur = step.durationMs.coerceIn(40, 55_000)
            phases.add(FingerPhase(0, dur, curX, curY, curX, curY))
            curT = dur
        } else {
            val move0 = step.durationMs.coerceIn(20, 10_000)
            phases.add(FingerPhase(curT, curT + move0, curX, curY, x2Px, y2Px))
            curT += move0
            curX = x2Px
            curY = y2Px

            val hold0 = step.holdEndMs.coerceIn(0, 30_000)
            if (hold0 > 0) {
                phases.add(FingerPhase(curT, curT + hold0, curX, curY, curX, curY))
                curT += hold0
            }

            for (seg in step.extraSegments) {
                val (nx, ny) = toPixel(seg.x, seg.y, screenWidth, screenHeight)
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

        val totalMs = curT.coerceAtLeast(20)
        if (phases.isEmpty()) {
            return listOf(GestureSlice(0, totalMs, curX, curY, curX, curY, null))
        }

        fun posAt(tMs: Int): Pair<Float, Float> {
            val clamped = tMs.coerceIn(0, totalMs)
            val phase = phases.firstOrNull { clamped in it.startMs..it.endMs } ?: phases.last()
            return phase.positionAt(clamped)
        }

        // Build non-overlapping overlay tap windows (each window becomes 1 multi-touch GestureSlice)
        val tapWindows = ArrayList<TapWindow>()
        val pad = 15
        var minAllowedStart = 20
        for (tap in step.overlayTaps.sortedBy { it.atMs }) {
            val tapDur = tap.durationMs.coerceIn(20, 400)
            val maxStart = totalMs - tapDur - pad
            if (maxStart < minAllowedStart) continue
            val rawStart = (tap.atMs - pad).coerceIn(minAllowedStart, maxStart)
            val rawEnd = (rawStart + pad + tapDur + pad).coerceAtMost(totalMs)
            val actualTapAt = (rawStart + pad).coerceAtMost(rawEnd - tapDur)
            if (rawEnd - rawStart >= tapDur + 10) {
                val (tx, ty) = toPixel(tap.x, tap.y, screenWidth, screenHeight)
                tapWindows.add(
                    TapWindow(
                        winStart = rawStart,
                        winEnd = rawEnd,
                        tapAt = actualTapAt,
                        xPx = tx,
                        yPx = ty,
                        tapDur = tapDur,
                    ),
                )
                minAllowedStart = rawEnd + 10
            }
        }

        // Collect all split points (keeping tap windows atomic so no phase boundary splits a tap window)
        val rawCuts = sortedSetOf(0, totalMs)
        for (p in phases) {
            if (tapWindows.none { p.startMs > it.winStart && p.startMs < it.winEnd }) {
                rawCuts.add(p.startMs)
            }
            if (tapWindows.none { p.endMs > it.winStart && p.endMs < it.winEnd }) {
                rawCuts.add(p.endMs)
            }
        }
        for (tw in tapWindows) {
            rawCuts.add(tw.winStart)
            rawCuts.add(tw.winEnd)
        }

        // Filter out tiny <10ms slivers adjacent to tap boundaries without breaking tap windows
        val protectedCuts = HashSet<Int>().apply {
            add(0)
            add(totalMs)
            for (tw in tapWindows) {
                add(tw.winStart)
                add(tw.winEnd)
            }
        }
        val cuts = ArrayList<Int>()
        for (c in rawCuts) {
            if (cuts.isEmpty()) {
                cuts.add(c)
            } else {
                val prev = cuts.last()
                if (c - prev < 10) {
                    if (c in protectedCuts && prev !in protectedCuts) {
                        cuts[cuts.lastIndex] = c
                    }
                    // otherwise drop the non-protected near-duplicate
                } else {
                    cuts.add(c)
                }
            }
        }
        if (cuts.last() != totalMs) {
            if (totalMs - cuts.last() < 10 && cuts.size > 1 && cuts.last() !in protectedCuts) {
                cuts[cuts.lastIndex] = totalMs
            } else if (totalMs > cuts.last()) {
                cuts.add(totalMs)
            }
        }

        val slices = ArrayList<GestureSlice>(cuts.size)
        for (i in 0 until cuts.size - 1) {
            val s = cuts[i]
            val e = cuts[i + 1]
            if (e - s < 10) continue
            val (fx, fy) = posAt(s)
            val (tx, ty) = posAt(e)
            val matchingTap = tapWindows.firstOrNull { it.winStart == s && it.winEnd == e }
            val overlay = matchingTap?.let { tw ->
                OverlayTapInSlice(
                    offsetMs = (tw.tapAt - s).coerceIn(5, (e - s - tw.tapDur).coerceAtLeast(5)),
                    xPx = tw.xPx,
                    yPx = tw.yPx,
                    durationMs = tw.tapDur,
                )
            }
            slices.add(GestureSlice(s, e, fx, fy, tx, ty, overlay))
        }
        return slices
    }
}
