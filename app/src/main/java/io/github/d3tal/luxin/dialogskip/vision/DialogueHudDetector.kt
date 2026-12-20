package io.github.d3tal.luxin.dialogskip.vision

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-pixel detector for Genshin Impact's top-left dialogue HUD bar:
 *   [▶ Play] "Авто" [≡ Log] [👁 Hide] [🔊 Speaker]
 *
 * Calibrated from real 1560x720 screenshots:
 * - Each button is a bright neutral white circle (diameter ~4.3% of screen height, Y ~5.4% H)
 *   with a dark interior glyph and dark vignette outside the circle.
 * - During plain dialogue: Play (▶) has bright ring + right-pointing dark triangle (dkL > dkR)
 *   plus companion buttons to the right at the same Y.
 * - During dialogue choices: Play (▶) dims to ~35% opacity, while the companion buttons
 *   (Log, Eye, Speaker) remain 100% bright white at uniform horizontal pitch ~8.6% H.
 */
object DialogueHudDetector {

    data class DetectedIcon(
        val cx: Int,
        val cy: Int,
        val ringBright: Float,
        val coreDark: Float,
        val coreBright: Float,
        val outerBright: Float,
        val darkLeft: Int,
        val darkRight: Int,
    ) {
        val isPlayShape: Boolean
            get() = ringBright >= 0.78f &&
                coreDark in 0.24f..0.64f &&
                coreBright in 0.28f..0.74f &&
                outerBright <= 0.35f &&
                darkLeft > darkRight * 1.35f

        val score: Float
            get() = ringBright - outerBright + if (isPlayShape) 0.2f else 0f
    }

    data class DetectionResult(
        val dialogueDetected: Boolean,
        val playWithCompanion: Boolean,
        val companionChainLength: Int,
        val totalIconsFound: Int,
        val icons: List<DetectedIcon>,
        val width: Int,
        val height: Int,
        val elapsedMs: Float,
        val note: String,
    ) {
        fun shortSummary(): String =
            "detected=$dialogueDetected play=$playWithCompanion chain=$companionChainLength " +
                "icons=$totalIconsFound ${width}x${height} ${"%.1f".format(elapsedMs)}ms ($note)"
    }

    /**
     * Extracts ONLY the top-left ROI from [bitmap] (must be non-HARDWARE, e.g. ARGB_8888)
     * and analyzes it for the Genshin Impact dialogue HUD.
     */
    fun detect(bitmap: Bitmap, startMode: Boolean): DetectionResult {
        val t0 = System.nanoTime()
        val fullW = bitmap.width
        val fullH = bitmap.height
        if (fullW <= 0 || fullH <= 0) {
            return emptyResult(fullW, fullH, t0, "empty_bitmap")
        }
        if (fullW < fullH) {
            return emptyResult(fullW, fullH, t0, "portrait")
        }

        val r = max(8, (fullH * 0.0215f).roundToInt())
        val outerR = (r * 1.40f).roundToInt() + 2
        val scanXStart = max(outerR, (fullW * 0.02f).toInt())
        val scanXEnd = min(fullW - outerR - 1, (fullW * 0.42f).toInt())
        val scanYStart = max(outerR, (fullH * 0.02f).toInt())
        val scanYEnd = min(fullH - outerR - 1, (fullH * 0.12f).toInt())

        if (scanXEnd <= scanXStart || scanYEnd <= scanYStart) {
            return emptyResult(fullW, fullH, t0, "roi_too_small")
        }

        val roiX = (scanXStart - outerR).coerceAtLeast(0)
        val roiY = (scanYStart - outerR).coerceAtLeast(0)
        val roiW = (scanXEnd + outerR + 1 - roiX).coerceAtMost(fullW - roiX)
        val roiH = (scanYEnd + outerR + 1 - roiY).coerceAtMost(fullH - roiY)
        if (roiW <= 0 || roiH <= 0) {
            return emptyResult(fullW, fullH, t0, "invalid_roi")
        }

        val pixels = IntArray(roiW * roiH)
        bitmap.getPixels(pixels, 0, roiW, roiX, roiY, roiW, roiH)
        return detectFromRoi(
            pixels = pixels,
            roiX = roiX,
            roiY = roiY,
            roiW = roiW,
            roiH = roiH,
            fullW = fullW,
            fullH = fullH,
            startMode = startMode,
            startNano = t0,
        )
    }

    /**
     * Pure JVM pixel-array detector (testable without Android Bitmap).
     */
    fun detectFromRoi(
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        fullW: Int,
        fullH: Int,
        startMode: Boolean,
        startNano: Long = System.nanoTime(),
    ): DetectionResult {
        if (fullW < fullH || roiW <= 0 || roiH <= 0 || pixels.size < roiW * roiH) {
            return emptyResult(fullW, fullH, startNano, "invalid_input")
        }

        val r = max(8, (fullH * 0.0215f).roundToInt())
        val outerR = (r * 1.38f).roundToInt()
        val scanStep = max(2, r / 4)
        val innerStep = max(1, r / 8)
        val ringProbe = (r * 0.78f).roundToInt()

        val scanXStart = max(roiX + outerR, (fullW * 0.02f).toInt())
        val scanXEnd = min(roiX + roiW - outerR - 1, (fullW * 0.42f).toInt())
        val scanYStart = max(roiY + outerR, (fullH * 0.02f).toInt())
        val scanYEnd = min(roiY + roiH - outerR - 1, (fullH * 0.12f).toInt())

        val raw = ArrayList<DetectedIcon>(16)

        fun pixelAt(gx: Int, gy: Int): Int {
            return pixels[(gy - roiY) * roiW + (gx - roiX)]
        }

        var cy = scanYStart
        while (cy <= scanYEnd) {
            var cx = scanXStart
            while (cx <= scanXEnd) {
                // Fast 4-point ring rejection
                if (isBrightNeutral(pixelAt(cx - ringProbe, cy)) &&
                    isBrightNeutral(pixelAt(cx + ringProbe, cy)) &&
                    isBrightNeutral(pixelAt(cx, cy - ringProbe)) &&
                    isBrightNeutral(pixelAt(cx, cy + ringProbe))
                ) {
                    var ringTotal = 0
                    var ringBright = 0
                    var coreTotal = 0
                    var coreDark = 0
                    var coreBright = 0
                    var outerTotal = 0
                    var outerBright = 0
                    var dkL = 0
                    var dkR = 0

                    val coreLimit = r * 0.58f
                    val ringLimit = r * 0.96f
                    val outerMin = r * 1.15f
                    val outerMax = r * 1.38f

                    var dy = -outerR
                    while (dy <= outerR) {
                        val yy = cy + dy
                        var dx = -outerR
                        while (dx <= outerR) {
                            val d = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                            if (d <= outerMax) {
                                val rgb = pixelAt(cx + dx, yy)
                                val l = lum(rgb)
                                val s = sat(rgb)
                                val bn = l >= 195 && s <= 40
                                val dk = l <= 140
                                when {
                                    d <= coreLimit -> {
                                        coreTotal++
                                        if (dk) {
                                            coreDark++
                                            if (dx <= 0) dkL++ else dkR++
                                        }
                                        if (bn) coreBright++
                                    }
                                    d <= ringLimit -> {
                                        ringTotal++
                                        if (bn) ringBright++
                                    }
                                    d >= outerMin -> {
                                        outerTotal++
                                        if (bn) outerBright++
                                    }
                                }
                            }
                            dx += innerStep
                        }
                        dy += innerStep
                    }

                    val rBr = ringBright.toFloat() / max(1, ringTotal)
                    val cDk = coreDark.toFloat() / max(1, coreTotal)
                    val cBr = coreBright.toFloat() / max(1, coreTotal)
                    val oBr = outerBright.toFloat() / max(1, outerTotal)

                    if (rBr >= 0.72f && cDk in 0.18f..0.65f && cBr >= 0.12f && oBr <= 0.35f) {
                        raw.add(
                            DetectedIcon(
                                cx = cx,
                                cy = cy,
                                ringBright = rBr,
                                coreDark = cDk,
                                coreBright = cBr,
                                outerBright = oBr,
                                darkLeft = dkL,
                                darkRight = dkR,
                            ),
                        )
                    }
                }
                cx += scanStep
            }
            cy += scanStep
        }

        // Non-maximum suppression
        raw.sortByDescending { it.score }
        val kept = ArrayList<DetectedIcon>(8)
        val nmsDist = r * 1.6f
        for (c in raw) {
            val overlaps = kept.any { k -> hypot((c.cx - k.cx).toDouble(), (c.cy - k.cy).toDouble()) < nmsDist }
            if (!overlaps) kept.add(c)
        }
        kept.sortBy { it.cx }

        // Evaluate horizontal dialogue button row
        val minPitch = fullH * 0.065f
        val maxPitch = fullH * 0.115f
        val minPlayCompanionDx = fullH * 0.10f
        val maxPlayCompanionDx = fullH * 0.36f
        val maxRowDy = r * 0.75f

        var playWithCompanion = false
        var maxCompanionChain = 0

        for (c in kept) {
            if (c.isPlayShape) {
                val hasCompanion = kept.any { o ->
                    if (o === c) return@any false
                    val dx = o.cx - c.cx
                    val dy = abs(o.cy - c.cy)
                    dy <= maxRowDy && dx >= minPlayCompanionDx && dx <= maxPlayCompanionDx
                }
                if (hasCompanion) {
                    playWithCompanion = true
                }
            }

            var chain = 1
            var cur = c
            while (true) {
                val next = kept.firstOrNull { o ->
                    val dx = o.cx - cur.cx
                    val dy = abs(o.cy - cur.cy)
                    dy <= maxRowDy && dx >= minPitch && dx <= maxPitch
                } ?: break
                chain++
                cur = next
            }
            if (chain > maxCompanionChain) {
                maxCompanionChain = chain
            }
        }

        // Start requires Play+companion (plain dialogue) OR >=3 uniform dialogue buttons (choices screen).
        // Keep requires Play+companion OR >=2 uniform dialogue buttons (handles unvoiced choice screens).
        val matched = if (startMode) {
            playWithCompanion || maxCompanionChain >= 3
        } else {
            playWithCompanion || maxCompanionChain >= 2
        }

        val note = when {
            playWithCompanion -> "play+hud"
            maxCompanionChain >= 3 -> "hud_chain_$maxCompanionChain"
            maxCompanionChain == 2 && !startMode -> "keep_chain_2"
            kept.isNotEmpty() -> "partial_icons_${kept.size}"
            else -> "no_hud"
        }

        val elapsedMs = (System.nanoTime() - startNano) / 1_000_000f
        return DetectionResult(
            dialogueDetected = matched,
            playWithCompanion = playWithCompanion,
            companionChainLength = maxCompanionChain,
            totalIconsFound = kept.size,
            icons = kept,
            width = fullW,
            height = fullH,
            elapsedMs = elapsedMs,
            note = note,
        )
    }

    private fun emptyResult(w: Int, h: Int, startNano: Long, note: String): DetectionResult =
        DetectionResult(
            dialogueDetected = false,
            playWithCompanion = false,
            companionChainLength = 0,
            totalIconsFound = 0,
            icons = emptyList(),
            width = w,
            height = h,
            elapsedMs = (System.nanoTime() - startNano) / 1_000_000f,
            note = note,
        )

    private fun lum(rgb: Int): Int {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    private fun sat(rgb: Int): Int {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return max(max(r, g), b) - min(min(r, g), b)
    }

    private fun isBrightNeutral(rgb: Int): Boolean = lum(rgb) >= 195 && sat(rgb) <= 40
}
