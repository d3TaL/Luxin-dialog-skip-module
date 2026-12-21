package io.github.d3tal.luxin.dialogskip.vision

import android.graphics.Bitmap
import android.os.SystemClock
import io.github.d3tal.luxin.dialogskip.macro.DefaultSectors
import io.github.d3tal.luxin.dialogskip.macro.ScreenSector
import io.github.d3tal.luxin.dialogskip.macro.SectorGroup
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-pixel, resolution-independent UI landmark detector for one-tap in-game sector calibration.
 * Recognizes common game HUD/Map/Menu buttons via API 30+ AccessibilityService screenshots and
 * computes device safe-area insets to adapt the entire layout across different phones.
 */
object ScreenSectorDetector {

    data class DetectionSummary(
        val detectedSectors: Map<String, Pair<Float, Float>>,
        val detectedHeights: Map<String, Float> = emptyMap(),
        val detectedNames: List<String>,
        val measuredLeftInsetPct: Float?,
        val measuredRightInsetPct: Float?,
        val elapsedMs: Float,
    )

    data class ZoomThumbMatch(
        val xPct: Float,
        val yPct: Float,
        val targetTopYPct: Float,
        val alreadyAtMax: Boolean,
    )

    /**
     * Locates the live movable white diamond thumb (`◆`) on a vertical map zoom slider sector
     * so dragging starts directly on the icon regardless of current map zoom level.
     */
    fun findZoomThumbInSlider(bitmap: Bitmap, slider: ScreenSector): ZoomThumbMatch? {
        val w = bitmap.width
        val h = bitmap.height
        val x0 = (w * (slider.cx - max(slider.w * 0.65f, 0.030f))).toInt().coerceIn(0, w - 2)
        val x1 = (w * (slider.cx + max(slider.w * 0.65f, 0.030f))).toInt().coerceIn(x0 + 2, w)
        val y0 = (h * (slider.cy - slider.h * 0.50f)).toInt().coerceIn(0, h - 2)
        val y1 = (h * (slider.cy + slider.h * 0.50f)).toInt().coerceIn(y0 + 2, h)
        val roiW = x1 - x0
        val roiH = y1 - y0
        if (roiW < 10 || roiH < 30) return null
        val roiPixels = IntArray(roiW * roiH)
        bitmap.getPixels(roiPixels, 0, roiW, x0, y0, roiW, roiH)
        return findZoomThumbFromRoi(roiPixels, x0, y0, roiW, roiH, w, h, slider)
    }

    internal fun findZoomThumbFromRoi(
        roiPixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        fullW: Int,
        fullH: Int,
        slider: ScreenSector,
    ): ZoomThumbMatch? {
        // Search strictly between `+` (top 14%) and `-` (bottom 14%) so static icons never match
        val padY = (roiH * 0.14f).roundToInt().coerceAtLeast(6)
        val searchY0 = padY
        val searchY1 = (roiH - padY).coerceAtLeast(searchY0 + 1)
        val r = (fullH * 0.011f).roundToInt().coerceIn(5, 18)
        val step = (r / 3).coerceAtLeast(2)

        var bestScore = 0f
        var bestAbsX = -1
        var bestAbsY = -1

        var ly = searchY0
        while (ly <= searchY1) {
            var lx = r
            while (lx <= roiW - r - 1) {
                var brightCore = 0
                var coreTotal = 0
                for (dy in -r..r step 2) {
                    val py = ly + dy
                    if (py !in 0 until roiH) continue
                    val span = r - abs(dy)
                    for (dx in -span..span step 2) {
                        val px = lx + dx
                        if (px in 0 until roiW) {
                            coreTotal++
                            if (isNeutralBright(roiPixels[py * roiW + px], 200)) brightCore++
                        }
                    }
                }
                val coreFill = if (coreTotal > 0) brightCore.toFloat() / coreTotal else 0f
                if (coreFill >= 0.42f) {
                    // Check darker border left/right outside the diamond (rejects flat bright snow)
                    var sideDark = 0
                    val sideOff = (r * 2.0f).roundToInt()
                    for (dy in listOf(-r / 2, 0, r / 2)) {
                        val py = (ly + dy).coerceIn(0, roiH - 1)
                        val leftX = lx - sideOff
                        val rightX = lx + sideOff
                        if (leftX in 0 until roiW && luma(roiPixels[py * roiW + leftX]) < 175) sideDark++
                        if (rightX in 0 until roiW && luma(roiPixels[py * roiW + rightX]) < 175) sideDark++
                    }
                    // Check dark vertical track above or below along the same column
                    var trackHits = 0
                    val trackOffStart = (r * 1.7f).roundToInt()
                    val trackOffEnd = (r * 4.5f).roundToInt()
                    for (off in trackOffStart..trackOffEnd step 3) {
                        val ay = ly - off
                        val by = ly + off
                        if (ay in searchY0 until roiH && luma(roiPixels[ay * roiW + lx]) < 110) trackHits++
                        if (by in 0 until searchY1 && luma(roiPixels[by * roiW + lx]) < 110) trackHits++
                    }
                    if (sideDark >= 3 && trackHits >= 2) {
                        val absX = roiX + lx
                        val distFromCenterX = abs(absX.toFloat() / fullW - slider.cx)
                        val score = coreFill * 25f + sideDark * 2.5f + trackHits * 2f - distFromCenterX * 150f
                        if (score > bestScore) {
                            bestScore = score
                            bestAbsX = absX
                            bestAbsY = roiY + ly
                        }
                    }
                }
                lx += step
            }
            ly += step
        }

        if (bestAbsX < 0) return null
        val xPct = (bestAbsX.toFloat() / fullW).coerceIn(0.02f, 0.98f)
        val yPct = (bestAbsY.toFloat() / fullH).coerceIn(0.02f, 0.98f)
        val targetTopY = (slider.cy - slider.h * 0.36f).coerceIn(0.05f, 0.90f)
        val alreadyAtMax = yPct <= (targetTopY + slider.h * 0.08f)
        return ZoomThumbMatch(
            xPct = xPct,
            yPct = yPct,
            targetTopYPct = targetTopY,
            alreadyAtMax = alreadyAtMax,
        )
    }

    fun detectForGroup(bitmap: Bitmap, group: SectorGroup): DetectionSummary {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val result = detectFromPixels(pixels, w, h, group)
        val elapsed = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
        return result.copy(elapsedMs = elapsed)
    }

    internal fun detectFromPixels(
        pixels: IntArray,
        w: Int,
        h: Int,
        group: SectorGroup,
    ): DetectionSummary {
        if (w < 100 || h < 100 || pixels.size < w * h) {
            return DetectionSummary(emptyMap(), emptyMap(), emptyList(), null, null, 0f)
        }
        val detected = LinkedHashMap<String, Pair<Float, Float>>()
        val detectedHeights = LinkedHashMap<String, Float>()
        val names = ArrayList<String>()
        var measuredLeftInset: Float? = null
        var measuredRightInset: Float? = null

        val ar = w.toFloat() / h.toFloat()
        val scaleRatio = if (ar >= 1.15f) DefaultSectors.REF_ASPECT_RATIO / ar else 1f

        fun record(id: String, name: String, cx: Float, cy: Float) {
            detected[id] = cx.coerceIn(0.02f, 0.98f) to cy.coerceIn(0.02f, 0.98f)
            names.add(name)
        }

        // Top-right close `X` circle appears on Map, Menu, and Claim screens
        if (group == SectorGroup.MAP || group == SectorGroup.MENU || group == SectorGroup.CLAIM) {
            findTopRightCloseButton(pixels, w, h)?.let { (cx, cy) ->
                if (group == SectorGroup.MENU) {
                    record(DefaultSectors.UI_CLOSE, "Закрыть ✕", cx, cy)
                }
                val distFromRightSafe = ((1f - DefaultSectors.REF_RIGHT_SAFE_PCT) - 0.920f) * scaleRatio
                measuredRightInset = ((1f - cx) - distFromRightSafe).coerceIn(0f, 0.10f)
            }
        }

        when (group) {
            SectorGroup.HUD -> {
                findMinimapCircle(pixels, w, h)?.let { (cx, cy) ->
                    record(DefaultSectors.HUD_MINIMAP, "Карта", cx, cy)
                    val distFromLeftSafe = (0.090f - DefaultSectors.REF_LEFT_SAFE_PCT) * scaleRatio
                    measuredLeftInset = (cx - distFromLeftSafe).coerceIn(0f, 0.10f)
                }
                findTopRightHudIcons(pixels, w, h)?.let { (bpX, bpY, rightEdgeX) ->
                    record(DefaultSectors.HUD_BP, "Пропуск (БП)", bpX, bpY)
                    val distFromRightSafe = ((1f - DefaultSectors.REF_RIGHT_SAFE_PCT) - 0.935f) * scaleRatio
                    measuredRightInset = ((1f - rightEdgeX) - distFromRightSafe).coerceIn(0f, 0.10f)
                }
                findBrightIconCluster(pixels, w, h, 0.83f, 0.58f, 0.96f, 0.74f)?.let { (cx, cy) ->
                    record(DefaultSectors.HUD_JUMP, "Прыжок", cx, cy)
                }
                findBrightIconCluster(pixels, w, h, 0.80f, 0.75f, 0.95f, 0.90f)?.let { (cx, cy) ->
                    record(DefaultSectors.HUD_DASH, "Рывок", cx, cy)
                }
                findInteractPill(pixels, w, h)?.let { (cx, cy) ->
                    record(DefaultSectors.HUD_INTERACT, "Действие", cx, cy)
                }
            }

            SectorGroup.MAP -> {
                findLeftZoomBar(pixels, w, h)?.let { (barX, barCy, barH) ->
                    record(DefaultSectors.MAP_ZOOM_SLIDER, "Слайдер зума", barX, barCy)
                    detectedHeights[DefaultSectors.MAP_ZOOM_SLIDER] = barH
                    val distFromLeftSafe = (0.054f - DefaultSectors.REF_LEFT_SAFE_PCT) * scaleRatio
                    measuredLeftInset = (barX - distFromLeftSafe).coerceIn(0f, 0.10f)
                }
                // Check if bottom-right Teleport cream button is visible (drawer open)
                findCreamPillButton(pixels, w, h, 0.72f, 0.85f, 0.97f, 0.97f)?.let { (cx, cy) ->
                    record(DefaultSectors.MAP_TELEPORT_BTN, "Кн. Телепорт", cx, cy)
                } ?: run {
                    // Otherwise detect bottom-right region compass icon
                    findBrightIconCluster(pixels, w, h, 0.88f, 0.86f, 0.98f, 0.97f)?.let { (starX, starY) ->
                        val regX = (starX - 0.06f * scaleRatio).coerceIn(0.74f, 0.94f)
                        record(DefaultSectors.MAP_REGIONS, "Регионы", regX, starY)
                    }
                }
                // Blue teleport waypoint crystal in lower-center of zoomed map
                findBlueWaypointCrystal(pixels, w, h)?.let { (cx, cy) ->
                    record(DefaultSectors.MAP_WAYPOINT, "Телепорт", cx, cy)
                }
            }

            SectorGroup.MENU -> {
                findCreamPillButton(pixels, w, h, 0.74f, 0.86f, 0.97f, 0.97f)?.let { (cx, cy) ->
                    record(DefaultSectors.UI_PRIMARY_BTN, "Создать / Все", cx, cy)
                }
                findCreamPillButton(pixels, w, h, 0.36f, 0.83f, 0.64f, 0.96f)?.let { (cx, cy) ->
                    record(DefaultSectors.UI_CONFIRM, "Подтвердить", cx, cy)
                }
                findCreamPillButton(pixels, w, h, 0.50f, 0.68f, 0.75f, 0.82f)?.let { (cx, cy) ->
                    record(DefaultSectors.UI_POPUP_OK, "Окно: ОК", cx, cy)
                }
                val choicePills = findDialogueOptionPills(pixels, w, h)
                if (choicePills.isNotEmpty()) {
                    val first = choicePills.first()
                    record(DefaultSectors.UI_CHOICE_1, "Пункт 1", first.first, first.second)
                    if (choicePills.size >= 3) {
                        val third = choicePills[2]
                        record(DefaultSectors.UI_CHOICE_3, "Пункт 3", third.first, third.second)
                    }
                }
            }

            SectorGroup.CLAIM -> {
                findCreamPillButton(pixels, w, h, 0.04f, 0.86f, 0.28f, 0.98f)?.let { (cx, cy) ->
                    record(DefaultSectors.EXP_CLAIM_ALL, "Получить все", cx, cy)
                }
                findCreamPillButton(pixels, w, h, 0.48f, 0.80f, 0.72f, 0.93f)?.let { (cx, cy) ->
                    record(DefaultSectors.EXP_REPEAT, "Повтор", cx, cy)
                }
                findBrightIconCluster(pixels, w, h, 0.03f, 0.24f, 0.13f, 0.38f)?.let { (cx, cy) ->
                    record(DefaultSectors.BP_TAB_TASKS, "Вкладка БП", cx, cy)
                }
            }
        }

        return DetectionSummary(
            detectedSectors = detected,
            detectedHeights = detectedHeights,
            detectedNames = names,
            measuredLeftInsetPct = measuredLeftInset,
            measuredRightInsetPct = measuredRightInset,
            elapsedMs = 0f,
        )
    }

    /**
     * Detects the top-right white circular Close `X` button (bright white ring + dark X core).
     */
    private fun findTopRightCloseButton(pixels: IntArray, w: Int, h: Int): Pair<Float, Float>? {
        val xStart = (w * 0.82f).toInt()
        val xEnd = (w * 0.97f).toInt()
        val yStart = (h * 0.025f).toInt()
        val yEnd = (h * 0.115f).toInt()
        val r = (h * 0.020f).roundToInt().coerceIn(8, 32)
        val step = (r / 4).coerceAtLeast(2)

        var bestScore = 0f
        var bestX = -1
        var bestY = -1

        var cy = yStart + r
        while (cy <= yEnd - r) {
            var cx = xStart + r
            while (cx <= xEnd - r) {
                var ringBright = 0
                var ringTotal = 0
                val ringR = (r * 0.78f).roundToInt().coerceAtLeast(4)
                for (i in 0 until 12) {
                    val ang = i * (Math.PI * 2.0 / 12.0)
                    val px = cx + (kotlin.math.cos(ang) * ringR).roundToInt()
                    val py = cy + (kotlin.math.sin(ang) * ringR).roundToInt()
                    if (px in 0 until w && py in 0 until h) {
                        ringTotal++
                        if (isNeutralBright(pixels[py * w + px], 200)) ringBright++
                    }
                }
                if (ringTotal >= 10 && ringBright >= 9) {
                    var coreDark = 0
                    var coreTotal = 0
                    val cr = (r * 0.35f).roundToInt().coerceAtLeast(2)
                    for (dy in -cr..cr step 2) {
                        for (dx in -cr..cr step 2) {
                            val px = cx + dx
                            val py = cy + dy
                            if (px in 0 until w && py in 0 until h) {
                                coreTotal++
                                if (luma(pixels[py * w + px]) < 145) coreDark++
                            }
                        }
                    }
                    // Outer surround should be noticeably darker than the white circle
                    var outerDark = 0
                    val outerR = (r * 1.45f).roundToInt()
                    for (i in 0 until 8) {
                        val ang = i * (Math.PI * 2.0 / 8.0)
                        val px = cx + (kotlin.math.cos(ang) * outerR).roundToInt()
                        val py = cy + (kotlin.math.sin(ang) * outerR).roundToInt()
                        if (px in 0 until w && py in 0 until h && luma(pixels[py * w + px]) < 185) {
                            outerDark++
                        }
                    }
                    val coreRatio = if (coreTotal > 0) coreDark.toFloat() / coreTotal else 0f
                    if (coreRatio in 0.15f..0.85f && outerDark >= 5) {
                        val score = ringBright + outerDark * 0.8f + (1f - abs(coreRatio - 0.45f)) * 4f
                        if (score > bestScore) {
                            bestScore = score
                            bestX = cx
                            bestY = cy
                        }
                    }
                }
                cx += step
            }
            cy += step
        }
        return if (bestX >= 0) (bestX.toFloat() / w) to (bestY.toFloat() / h) else null
    }

    /**
     * Detects warm cream/off-white rectangular pill buttons (`Создать`, `Подтвердить`, `Телепорт`,
     * `Получить все`, `Повтор`, `Собрать все`) inside a relative ROI.
     */
    private fun findCreamPillButton(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0Pct: Float,
        y0Pct: Float,
        x1Pct: Float,
        y1Pct: Float,
    ): Pair<Float, Float>? {
        val x0 = (w * x0Pct).toInt().coerceIn(0, w - 1)
        val y0 = (h * y0Pct).toInt().coerceIn(0, h - 1)
        val x1 = (w * x1Pct).toInt().coerceIn(x0 + 1, w)
        val y1 = (h * y1Pct).toInt().coerceIn(y0 + 1, h)

        val stepX = (w / 320).coerceAtLeast(2)
        val stepY = (h / 240).coerceAtLeast(2)
        val minRowCream = ((w * 0.055f) / stepX).toInt().coerceAtLeast(6)

        var sumX = 0L
        var sumY = 0L
        var count = 0
        var minYHit = Int.MAX_VALUE
        var maxYHit = -1
        var minXHit = Int.MAX_VALUE
        var maxXHit = -1

        var y = y0
        while (y < y1) {
            var runStart = -1
            var bestRunStart = -1
            var bestRunLen = 0
            var x = x0
            while (x < x1) {
                val c = pixels[y * w + x]
                if (isCreamButtonPixel(c)) {
                    if (runStart < 0) runStart = x
                } else {
                    if (runStart >= 0) {
                        val len = (x - runStart) / stepX
                        if (len > bestRunLen) {
                            bestRunLen = len
                            bestRunStart = runStart
                        }
                        runStart = -1
                    }
                }
                x += stepX
            }
            if (runStart >= 0) {
                val len = (x1 - runStart) / stepX
                if (len > bestRunLen) {
                    bestRunLen = len
                    bestRunStart = runStart
                }
            }
            if (bestRunLen >= minRowCream) {
                val runEnd = bestRunStart + bestRunLen * stepX
                val midX = (bestRunStart + runEnd) / 2
                sumX += midX
                sumY += y
                count++
                if (y < minYHit) minYHit = y
                if (y > maxYHit) maxYHit = y
                if (bestRunStart < minXHit) minXHit = bestRunStart
                if (runEnd > maxXHit) maxXHit = runEnd
            }
            y += stepY
        }

        if (count < 4) return null
        val boxW = (maxXHit - minXHit).toFloat() / w
        val boxH = (maxYHit - minYHit).toFloat() / h
        if (boxW !in 0.055f..0.28f || boxH !in 0.022f..0.095f) return null

        // Verify dark surround immediately above or below the pill so solid light backgrounds don't false-match
        val cx = (sumX / count).toInt()
        val cy = (sumY / count).toInt()
        val checkAboveY = (minYHit - (h * 0.015f).toInt()).coerceIn(0, h - 1)
        val checkBelowY = (maxYHit + (h * 0.015f).toInt()).coerceIn(0, h - 1)
        val lumaPill = luma(pixels[cy * w + cx])
        val lumaAbove = luma(pixels[checkAboveY * w + cx])
        val lumaBelow = luma(pixels[checkBelowY * w + cx])
        if (lumaPill - min(lumaAbove, lumaBelow) < 35) return null

        return (cx.toFloat() / w) to (cy.toFloat() / h)
    }

    /**
     * Detects the vertical map zoom bar on the left (`X 2..14%`, `Y 30..75%`):
     * bright `+` diamond near top, bright `-` diamond near bottom, dark track in between.
     * Returns (cxPct, cyPct, heightPct) covering from `+` to `-`.
     */
    private fun findLeftZoomBar(pixels: IntArray, w: Int, h: Int): Triple<Float, Float, Float>? {
        val x0 = (w * 0.020f).toInt()
        val x1 = (w * 0.140f).toInt()
        val topY0 = (h * 0.30f).toInt()
        val topY1 = (h * 0.44f).toInt()
        val botY0 = (h * 0.60f).toInt()
        val botY1 = (h * 0.76f).toInt()
        val midY0 = (h * 0.45f).toInt()
        val midY1 = (h * 0.60f).toInt()

        var bestScore = 0
        var bestX = -1
        var bestTopY = 0f
        var bestBotY = 0f
        for (x in x0..x1 step 2) {
            var topBright = 0
            var topYSum = 0L
            for (y in topY0..topY1 step 2) {
                if (isNeutralBright(pixels[y * w + x], 195)) {
                    topBright++
                    topYSum += y
                }
            }
            if (topBright < 3) continue

            var botBright = 0
            var botYSum = 0L
            for (y in botY0..botY1 step 2) {
                if (isNeutralBright(pixels[y * w + x], 195)) {
                    botBright++
                    botYSum += y
                }
            }
            if (botBright < 3) continue

            var trackDark = 0
            var trackTotal = 0
            for (y in midY0..midY1 step 3) {
                trackTotal++
                if (luma(pixels[y * w + x]) < 95) trackDark++
            }
            if (trackTotal > 0 && trackDark * 100 / trackTotal >= 35) {
                val score = topBright + botBright + trackDark
                if (score > bestScore) {
                    bestScore = score
                    bestX = x
                    bestTopY = topYSum.toFloat() / topBright
                    bestBotY = botYSum.toFloat() / botBright
                }
            }
        }
        if (bestX < 0) return null
        val cyPct = ((bestTopY + bestBotY) * 0.5f / h).coerceIn(0.25f, 0.75f)
        val hPct = ((bestBotY - bestTopY) / h).coerceIn(0.18f, 0.46f)
        return Triple(bestX.toFloat() / w, cyPct, hPct)
    }

    /**
     * Detects the circular minimap in the top-left HUD via its circular light-grey/gold rim.
     */
    private fun findMinimapCircle(pixels: IntArray, w: Int, h: Int): Pair<Float, Float>? {
        val x0 = (w * 0.04f).toInt()
        val x1 = (w * 0.16f).toInt()
        val y0 = (h * 0.07f).toInt()
        val y1 = (h * 0.22f).toInt()
        val r = (h * 0.088f).roundToInt().coerceIn(28, 120)
        val step = (r / 10).coerceAtLeast(3)

        var bestScore = 0f
        var bestX = -1
        var bestY = -1
        var cy = y0
        while (cy <= y1) {
            var cx = x0
            while (cx <= x1) {
                var rimHits = 0
                var contrastSum = 0f
                for (i in 0 until 16) {
                    val ang = i * (Math.PI * 2.0 / 16.0)
                    val rx = cx + (kotlin.math.cos(ang) * r).roundToInt()
                    val ry = cy + (kotlin.math.sin(ang) * r).roundToInt()
                    val ix = cx + (kotlin.math.cos(ang) * (r * 0.80f)).roundToInt()
                    val iy = cy + (kotlin.math.sin(ang) * (r * 0.80f)).roundToInt()
                    if (rx in 0 until w && ry in 0 until h && ix in 0 until w && iy in 0 until h) {
                        val lRim = luma(pixels[ry * w + rx])
                        val lIn = luma(pixels[iy * w + ix])
                        if (lRim >= 145 && abs(lRim - lIn) >= 25) {
                            rimHits++
                            contrastSum += abs(lRim - lIn)
                        }
                    }
                }
                if (rimHits >= 10) {
                    val score = rimHits * 10f + contrastSum / 16f
                    if (score > bestScore) {
                        bestScore = score
                        bestX = cx
                        bestY = cy
                    }
                }
                cx += step
            }
            cy += step
        }
        return if (bestX >= 0) (bestX.toFloat() / w) to (bestY.toFloat() / h) else null
    }

    /**
     * Detects the horizontal row of bright white HUD icons at top-right (`Y 3..10%`),
     * returning (battlePassX, rowY, rightmostIconX).
     */
    private fun findTopRightHudIcons(pixels: IntArray, w: Int, h: Int): Triple<Float, Float, Float>? {
        val x0 = (w * 0.62f).toInt()
        val x1 = (w * 0.97f).toInt()
        val y0 = (h * 0.030f).toInt()
        val y1 = (h * 0.105f).toInt()
        val cols = x1 - x0
        if (cols <= 20) return null

        val colEnergy = IntArray(cols)
        val colYSum = IntArray(cols)
        for (x in x0 until x1) {
            var hits = 0
            var ySum = 0
            for (y in y0 until y1 step 2) {
                if (isNeutralBright(pixels[y * w + x], 210)) {
                    hits++
                    ySum += y
                }
            }
            colEnergy[x - x0] = hits
            colYSum[x - x0] = ySum
        }

        // Find distinct bright icon peaks
        val peaks = ArrayList<Pair<Int, Int>>()
        var inPeak = false
        var peakStart = 0
        var peakYSum = 0L
        var peakCount = 0
        val minHits = ((y1 - y0) / 14).coerceAtLeast(3)
        for (i in 0 until cols) {
            if (colEnergy[i] >= minHits) {
                if (!inPeak) {
                    inPeak = true
                    peakStart = i
                    peakYSum = 0L
                    peakCount = 0
                }
                peakYSum += colYSum[i]
                peakCount += colEnergy[i]
            } else if (inPeak) {
                val widthPx = i - peakStart
                if (widthPx in (h * 0.012f).toInt()..(h * 0.075f).toInt() && peakCount > 0) {
                    peaks.add((x0 + peakStart + widthPx / 2) to (peakYSum / peakCount).toInt())
                }
                inPeak = false
            }
        }
        if (peaks.size < 4) return null

        // Battle Pass is 5th from right (Character, Bag, Handbook, Wish, BP) when >=5 icons visible
        val rightmost = peaks.last()
        val spacing = if (peaks.size >= 2) {
            val diffs = (1 until peaks.size).map { peaks[it].first - peaks[it - 1].first }.sorted()
            diffs[diffs.size / 2]
        } else {
            (w * 0.045f).toInt()
        }
        if (spacing !in (w * 0.025f).toInt()..(w * 0.085f).toInt()) return null
        val bpX = if (peaks.size >= 5) {
            peaks[peaks.size - 5].first
        } else {
            (rightmost.first - spacing * 4).coerceAtLeast((w * 0.62f).toInt())
        }
        val avgY = peaks.map { it.second }.average().toFloat()
        return Triple(bpX.toFloat() / w, avgY / h, rightmost.first.toFloat() / w)
    }

    /**
     * Detects a bright white UI glyph/circle cluster inside a compact ROI (Jump, Dash, BP tab, Compass).
     */
    private fun findBrightIconCluster(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0Pct: Float,
        y0Pct: Float,
        x1Pct: Float,
        y1Pct: Float,
    ): Pair<Float, Float>? {
        val x0 = (w * x0Pct).toInt().coerceIn(0, w - 1)
        val y0 = (h * y0Pct).toInt().coerceIn(0, h - 1)
        val x1 = (w * x1Pct).toInt().coerceIn(x0 + 1, w)
        val y1 = (h * y1Pct).toInt().coerceIn(y0 + 1, h)

        var sumX = 0L
        var sumY = 0L
        var count = 0
        var total = 0
        for (y in y0 until y1 step 2) {
            for (x in x0 until x1 step 2) {
                total++
                if (isNeutralBright(pixels[y * w + x], 208)) {
                    sumX += x
                    sumY += y
                    count++
                }
            }
        }
        if (total == 0) return null
        val ratio = count.toFloat() / total
        // Icon glyphs occupy ~3%..45% of the tight ROI; reject empty or solid white scenes
        if (count < 20 || ratio !in 0.025f..0.45f) return null
        return ((sumX.toFloat() / count) / w) to ((sumY.toFloat() / count) / h)
    }

    /**
     * Detects a blue/cyan teleport waypoint icon on the lower-center zoomed map.
     */
    private fun findBlueWaypointCrystal(pixels: IntArray, w: Int, h: Int): Pair<Float, Float>? {
        val x0 = (w * 0.44f).toInt()
        val x1 = (w * 0.66f).toInt()
        val y0 = (h * 0.60f).toInt()
        val y1 = (h * 0.82f).toInt()
        var sumX = 0L
        var sumY = 0L
        var count = 0
        for (y in y0 until y1 step 2) {
            for (x in x0 until x1 step 2) {
                val c = pixels[y * w + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (b >= 210 && g >= 175 && r <= 125 && (b - r) >= 95) {
                    sumX += x
                    sumY += y
                    count++
                }
            }
        }
        if (count !in 12..600) return null
        return ((sumX.toFloat() / count) / w) to ((sumY.toFloat() / count) / h)
    }

    /**
     * Detects an on-screen dark interact pill (`Алхимия`, `Катерина`) in the center-right area.
     */
    private fun findInteractPill(pixels: IntArray, w: Int, h: Int): Pair<Float, Float>? {
        val pills = findDarkPillsWithLeftIcon(pixels, w, h, 0.56f, 0.44f, 0.76f, 0.58f)
        return pills.firstOrNull()
    }

    /**
     * Detects dialogue option pills (e.g. Katheryne's menu list) in the right half of the screen.
     */
    private fun findDialogueOptionPills(pixels: IntArray, w: Int, h: Int): List<Pair<Float, Float>> =
        findDarkPillsWithLeftIcon(pixels, w, h, 0.58f, 0.16f, 0.86f, 0.64f)

    private fun findDarkPillsWithLeftIcon(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0Pct: Float,
        y0Pct: Float,
        x1Pct: Float,
        y1Pct: Float,
    ): List<Pair<Float, Float>> {
        val x0 = (w * x0Pct).toInt()
        val x1 = (w * x1Pct).toInt()
        val y0 = (h * y0Pct).toInt()
        val y1 = (h * y1Pct).toInt()
        val pillSpan = (w * 0.10f).toInt().coerceAtLeast(30)
        val minSpacing = (h * 0.052f).toInt().coerceAtLeast(20)

        val found = ArrayList<Pair<Float, Float>>()
        var y = y0
        while (y < y1) {
            var darkCount = 0
            var brightText = 0
            var total = 0
            var firstDarkX = -1
            for (x in x0 until x1 step 3) {
                val l = luma(pixels[y * w + x])
                total++
                if (l < 85) {
                    darkCount++
                    if (firstDarkX < 0) firstDarkX = x
                } else if (l > 190) {
                    brightText++
                }
            }
            val darkRatio = if (total > 0) darkCount.toFloat() / total else 0f
            if (firstDarkX >= 0 && darkRatio >= 0.48f && brightText >= 3) {
                val cx = (firstDarkX + pillSpan / 2).coerceAtMost(x1)
                if (found.none { abs(it.second * h - y) < minSpacing }) {
                    found.add((cx.toFloat() / w) to (y.toFloat() / h))
                }
                y += minSpacing
            } else {
                y += 4
            }
        }
        return found
    }

    private fun luma(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
    }

    private fun isNeutralBright(c: Int, minLuma: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return luma(c) >= minLuma && (maxC - minC) <= 48
    }

    private fun isCreamButtonPixel(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return r >= 210 && g >= 198 && b >= 175 && (maxC - minC) <= 44
    }
}
