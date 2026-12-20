package io.github.d3tal.luxin.dialogskip.vision

import android.graphics.Bitmap
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Resolution- and aspect-ratio-independent detector for Genshin Impact dialogue / cutscene / popup UI.
 *
 * Uses strictly relative proportions (scaled by screen height H and width W):
 * 1. Top-left dialogue HUD bar: [▶ Play] "Авто" [≡ Log] [👁 Hide] [🔊 Speaker]
 *    (handles both plain dialogue and choice screens where ▶ dims while companion buttons remain white).
 * 2. Bottom-center continue diamond (◆): solid inverted chevron ▼ (YELLOW for dialogues/cutscenes,
 *    CYAN for tutorial popups & tips) with hollow interior above and clean sides.
 * 3. Bottom dialogue bar height & right-side choice pills auto-aiming:
 *    - Detects choice pill speech bubbles directly and aims at the exact pill matching ChoiceMode.
 *    - Detects the horizontal gold speaker divider bar under the NPC name and adapts tap Y
 *      proportionally above it (goldBarY - 0.11 H) for 1–5 line dialogues at any resolution.
 *    - For diamond-only cutscenes/popups, aims cleanly at the detected bottom diamond center.
 */
object DialogueHudDetector {

    enum class DiamondColor {
        YELLOW,
        CYAN,
    }

    enum class MatchSource {
        NONE,
        TOP_LEFT_HUD,
        BOTTOM_DIAMOND_YELLOW,
        BOTTOM_DIAMOND_CYAN,
        HUD_AND_DIAMOND,
    }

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

    data class DetectedDiamond(
        val color: DiamondColor,
        val cxPercent: Float,
        val cyPercent: Float,
        val fillRatio: Float,
        val symmetry: Float,
    )

    data class ChoicePill(
        val iconXPercent: Float,
        val centerYPercent: Float,
    )

    data class AutoTapTarget(
        val xPercent: Float,
        val yPercent: Float,
        val pauseForManualChoice: Boolean = false,
        val reason: String,
    )

    data class DetectionResult(
        val dialogueDetected: Boolean,
        val matchSource: MatchSource,
        val playWithCompanion: Boolean,
        val companionChainLength: Int,
        val totalIconsFound: Int,
        val icons: List<DetectedIcon>,
        val bottomDiamond: DetectedDiamond?,
        val choicePills: List<ChoicePill>,
        val goldBarYPercent: Float?,
        val autoTapTarget: AutoTapTarget?,
        val width: Int,
        val height: Int,
        val elapsedMs: Float,
        val note: String,
    ) {
        fun shortSummary(): String = buildString {
            append("detected=$dialogueDetected src=$matchSource ")
            append("play=$playWithCompanion chain=$companionChainLength ")
            if (bottomDiamond != null) {
                append("diamond=${bottomDiamond.color}@(${(bottomDiamond.cxPercent * 100).toInt()}%,${(bottomDiamond.cyPercent * 100).toInt()}%) ")
            }
            if (choicePills.isNotEmpty()) {
                append("choices=${choicePills.size} ")
            }
            if (goldBarYPercent != null) {
                append("goldBar=${(goldBarYPercent * 100).toInt()}% ")
            }
            if (autoTapTarget != null) {
                append("aim=(${(autoTapTarget.xPercent * 100).toInt()}%,${(autoTapTarget.yPercent * 100).toInt()}%:${autoTapTarget.reason}) ")
            }
            append("${width}x${height} ${"%.1f".format(elapsedMs)}ms ($note)")
        }
    }

    /**
     * Full frame analysis on an ARGB_8888 software Bitmap.
     * Extracts ONLY the small ROIs needed (top-left HUD, bottom-center diamond, and choice/bar layout).
     */
    fun detect(
        bitmap: Bitmap,
        startMode: Boolean,
        choiceMode: ModulePrefs.ChoiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
    ): DetectionResult {
        val t0 = System.nanoTime()
        val fullW = bitmap.width
        val fullH = bitmap.height
        if (fullW <= 0 || fullH <= 0) {
            return emptyResult(fullW, fullH, t0, "empty_bitmap")
        }
        if (fullW < fullH) {
            return emptyResult(fullW, fullH, t0, "portrait")
        }

        // 1) Top-left dialogue HUD ROI
        val hudRoi = extractRoi(bitmap, 0.00f, 0.00f, 0.45f, 0.16f)
        val hud = analyzeTopLeftHud(
            pixels = hudRoi.pixels,
            roiX = hudRoi.x,
            roiY = hudRoi.y,
            roiW = hudRoi.w,
            roiH = hudRoi.h,
            fullW = fullW,
            fullH = fullH,
            startMode = startMode,
        )

        // 2) Bottom-center yellow/cyan continue diamond ROI (covers cutscenes, letterbox & popups)
        val diaRoi = extractRoi(bitmap, 0.475f, 0.780f, 0.525f, 0.990f)
        val diamond = detectBottomDiamondFromRoi(
            pixels = diaRoi.pixels,
            roiX = diaRoi.x,
            roiY = diaRoi.y,
            roiW = diaRoi.w,
            roiH = diaRoi.h,
            fullW = fullW,
            fullH = fullH,
        )

        val hudMatched = hud.matched
        val diaMatched = diamond != null

        // 3) Analyze bottom bar & right-side choice pills when HUD matched OR partial HUD icon found
        var choices: List<ChoicePill> = emptyList()
        var goldBarY: Float? = null
        var autoTarget: AutoTapTarget? = null

        val shouldScanLayout = hudMatched || hud.icons.isNotEmpty()
        if (shouldScanLayout) {
            val layoutRoi = extractRoi(bitmap, 0.24f, 0.22f, 0.90f, 0.86f)
            val layout = analyzeDialogueLayoutFromRoi(
                pixels = layoutRoi.pixels,
                roiX = layoutRoi.x,
                roiY = layoutRoi.y,
                roiW = layoutRoi.w,
                roiH = layoutRoi.h,
                fullW = fullW,
                fullH = fullH,
            )
            choices = layout.choices
            goldBarY = layout.goldBarYPercent
        }

        // Secondary dialogue match: >=1 top-left HUD circle + visible right-side choice pill(s) or gold bar
        val partialHudPlusLayout = !hudMatched && hud.icons.isNotEmpty() &&
            (choices.isNotEmpty() || goldBarY != null)

        val effectiveHudMatched = hudMatched || partialHudPlusLayout
        val finalDialogueDetected = effectiveHudMatched || diaMatched
        val finalMatchSource = when {
            effectiveHudMatched && diaMatched -> MatchSource.HUD_AND_DIAMOND
            effectiveHudMatched -> MatchSource.TOP_LEFT_HUD
            diamond?.color == DiamondColor.YELLOW -> MatchSource.BOTTOM_DIAMOND_YELLOW
            diamond?.color == DiamondColor.CYAN -> MatchSource.BOTTOM_DIAMOND_CYAN
            else -> MatchSource.NONE
        }

        if (finalDialogueDetected) {
            autoTarget = computeAutoTapTarget(
                fullW = fullW,
                fullH = fullH,
                hudMatched = effectiveHudMatched,
                diamond = diamond,
                choices = choices,
                goldBarYPercent = goldBarY,
                choiceMode = choiceMode,
            )
        }

        val note = when {
            effectiveHudMatched && choices.isNotEmpty() -> "hud+choices_${choices.size}"
            effectiveHudMatched && diamond != null -> "hud+diamond_${diamond.color.name.lowercase()}"
            partialHudPlusLayout -> "hud_partial+bar"
            hudMatched -> hud.note
            diamond != null -> "cutscene_diamond_${diamond.color.name.lowercase()}"
            else -> hud.note
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000f
        return DetectionResult(
            dialogueDetected = finalDialogueDetected,
            matchSource = finalMatchSource,
            playWithCompanion = hud.playWithCompanion,
            companionChainLength = hud.maxCompanionChain,
            totalIconsFound = hud.icons.size,
            icons = hud.icons,
            bottomDiamond = diamond,
            choicePills = choices,
            goldBarYPercent = goldBarY,
            autoTapTarget = autoTarget,
            width = fullW,
            height = fullH,
            elapsedMs = elapsedMs,
            note = note,
        )
    }

    /**
     * Computes the optimal relative tap coordinates (xPercent, yPercent) from detected scene geometry.
     * 100% relative to screen width W and height H so it adapts across resolutions & aspect ratios.
     */
    fun computeAutoTapTarget(
        fullW: Int,
        fullH: Int,
        hudMatched: Boolean,
        diamond: DetectedDiamond?,
        choices: List<ChoicePill>,
        goldBarYPercent: Float?,
        choiceMode: ModulePrefs.ChoiceMode,
    ): AutoTapTarget? {
        val safeW = fullW.coerceAtLeast(1).toFloat()
        val safeH = fullH.coerceAtLeast(1).toFloat()

        // Priority 1: Visible choice pills on the right -> aim directly at the chosen pill
        if (choices.isNotEmpty()) {
            if (choiceMode == ModulePrefs.ChoiceMode.IGNORE) {
                return AutoTapTarget(
                    xPercent = 0.50f,
                    yPercent = diamond?.cyPercent ?: 0.94f,
                    pauseForManualChoice = true,
                    reason = "choice_ignore",
                )
            }
            val picked = when (choiceMode) {
                ModulePrefs.ChoiceMode.PICK_FIRST -> choices.first()
                ModulePrefs.ChoiceMode.PICK_LAST,
                ModulePrefs.ChoiceMode.IGNORE,
                -> choices.last()
            }
            // Shift +16% of screen height rightward from the white speech bubble into the pill center
            val tapX = (picked.iconXPercent + (0.16f * safeH / safeW)).coerceIn(0.55f, 0.88f)
            val tapY = picked.centerYPercent.coerceIn(0.25f, 0.85f)
            return AutoTapTarget(
                xPercent = tapX,
                yPercent = tapY,
                reason = if (choiceMode == ModulePrefs.ChoiceMode.PICK_FIRST) "choice_first" else "choice_last",
            )
        }

        // Priority 2: Plain dialogue with detected gold speaker divider bar ->
        // adapt relative Y directly above the bottom bar (goldBarY - 11% H), pre-aimed for choices too!
        if (goldBarYPercent != null) {
            val tapX = (0.50f + (0.42f * safeH / safeW)).coerceIn(0.64f, 0.80f)
            val tapY = (goldBarYPercent - 0.11f).coerceIn(0.35f, 0.82f)
            return AutoTapTarget(
                xPercent = tapX,
                yPercent = tapY,
                reason = "above_gold_bar",
            )
        }

        // Priority 3: Cutscene / tutorial popup with bottom diamond (yellow or cyan) ->
        // tap right on the detected diamond at bottom center (never hits bottom-right combat skills!)
        if (diamond != null) {
            return AutoTapTarget(
                xPercent = diamond.cxPercent.coerceIn(0.45f, 0.55f),
                yPercent = diamond.cyPercent.coerceIn(0.84f, 0.97f),
                reason = "diamond_${diamond.color.name.lowercase()}",
            )
        }

        // Fallback when only top-left HUD matched (e.g. speakerless dialogue)
        if (hudMatched) {
            val tapX = (0.50f + (0.42f * safeH / safeW)).coerceIn(0.64f, 0.80f)
            return AutoTapTarget(
                xPercent = tapX,
                yPercent = 0.64f,
                reason = "hud_default",
            )
        }

        return null
    }

    // ------------------------------------------------------------------
    // 1. Top-Left Dialogue HUD Analyzer (pure JVM testable)
    // ------------------------------------------------------------------

    internal data class HudAnalysis(
        val matched: Boolean,
        val playWithCompanion: Boolean,
        val maxCompanionChain: Int,
        val icons: List<DetectedIcon>,
        val note: String,
    )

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
        val hud = analyzeTopLeftHud(pixels, roiX, roiY, roiW, roiH, fullW, fullH, startMode)
        val elapsedMs = (System.nanoTime() - startNano) / 1_000_000f
        return DetectionResult(
            dialogueDetected = hud.matched,
            matchSource = if (hud.matched) MatchSource.TOP_LEFT_HUD else MatchSource.NONE,
            playWithCompanion = hud.playWithCompanion,
            companionChainLength = hud.maxCompanionChain,
            totalIconsFound = hud.icons.size,
            icons = hud.icons,
            bottomDiamond = null,
            choicePills = emptyList(),
            goldBarYPercent = null,
            autoTapTarget = if (hud.matched) {
                computeAutoTapTarget(fullW, fullH, true, null, emptyList(), null, ModulePrefs.ChoiceMode.PICK_LAST)
            } else {
                null
            },
            width = fullW,
            height = fullH,
            elapsedMs = elapsedMs,
            note = hud.note,
        )
    }

    internal fun analyzeTopLeftHud(
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        fullW: Int,
        fullH: Int,
        startMode: Boolean,
    ): HudAnalysis {
        if (fullW < fullH || roiW <= 0 || roiH <= 0 || pixels.size < roiW * roiH) {
            return HudAnalysis(false, false, 0, emptyList(), "invalid_input")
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

        if (scanXEnd <= scanXStart || scanYEnd <= scanYStart) {
            return HudAnalysis(false, false, 0, emptyList(), "roi_too_small")
        }

        val raw = ArrayList<DetectedIcon>(16)

        fun pixelAt(gx: Int, gy: Int): Int = pixels[(gy - roiY) * roiW + (gx - roiX)]

        var cy = scanYStart
        while (cy <= scanYEnd) {
            var cx = scanXStart
            while (cx <= scanXEnd) {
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

        raw.sortByDescending { it.score }
        val kept = ArrayList<DetectedIcon>(8)
        val nmsDist = r * 1.6f
        for (c in raw) {
            if (kept.none { k -> hypot((c.cx - k.cx).toDouble(), (c.cy - k.cy).toDouble()) < nmsDist }) {
                kept.add(c)
            }
        }
        kept.sortBy { it.cx }

        val minPitch = fullH * 0.065f
        val maxPitch = fullH * 0.115f
        val minPlayCompanionDx = fullH * 0.10f
        val maxPlayCompanionDx = fullH * 0.36f
        val maxRowDy = r * 0.75f

        var playWithCompanion = false
        var maxCompanionChain = 0
        val pitchPx = (fullH * 0.086f).roundToInt()

        for (c in kept) {
            if (c.isPlayShape) {
                val hasCompanion = kept.any { o ->
                    o !== c &&
                        abs(o.cy - c.cy) <= maxRowDy &&
                        (o.cx - c.cx) >= minPlayCompanionDx &&
                        (o.cx - c.cx) <= maxPlayCompanionDx
                }
                if (hasCompanion) playWithCompanion = true
            }

            var chain = 1
            var cur = c
            while (true) {
                val next = kept.firstOrNull { o ->
                    val dx = o.cx - cur.cx
                    abs(o.cy - cur.cy) <= maxRowDy && dx >= minPitch && dx <= maxPitch
                } ?: break
                chain++
                cur = next
            }

            // Story cutscenes with choices can dim Play, Log, AND Speaker, leaving only 1 bright button (Eye).
            // Probe exact relative Genshin pitch neighbors (±1, ±2 * 0.086 H) for dimmed translucent circles!
            if (chain < 3) {
                var dimChain = 1
                if (hasBrightOrDimmedCircle(kept, pixels, roiX, roiY, roiW, roiH, c.cx - pitchPx, c.cy, r)) {
                    dimChain++
                    if (hasBrightOrDimmedCircle(kept, pixels, roiX, roiY, roiW, roiH, c.cx - 2 * pitchPx, c.cy, r)) {
                        dimChain++
                    }
                }
                if (hasBrightOrDimmedCircle(kept, pixels, roiX, roiY, roiW, roiH, c.cx + pitchPx, c.cy, r)) {
                    dimChain++
                    if (hasBrightOrDimmedCircle(kept, pixels, roiX, roiY, roiW, roiH, c.cx + 2 * pitchPx, c.cy, r)) {
                        dimChain++
                    }
                }
                if (dimChain > chain) chain = dimChain
            }

            if (chain > maxCompanionChain) maxCompanionChain = chain
        }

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

        return HudAnalysis(matched, playWithCompanion, maxCompanionChain, kept, note)
    }

    private fun hasBrightOrDimmedCircle(
        brightIcons: List<DetectedIcon>,
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        cx: Int,
        cy: Int,
        r: Int,
    ): Boolean {
        if (brightIcons.any { hypot((it.cx - cx).toDouble(), (it.cy - cy).toDouble()) < r * 1.4 }) {
            return true
        }
        return isDimmedHudCircle(pixels, roiX, roiY, roiW, roiH, cx, cy, r)
    }

    /**
     * Detects a translucent/dimmed Genshin top-left HUD button (e.g. Play, Log, Speaker during
     * cutscene choices) by checking circular ring luminance lift (+18 over surrounding background)
     * across >=3 cardinal quadrants plus a darker interior glyph.
     */
    private fun isDimmedHudCircle(
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        cx: Int,
        cy: Int,
        r: Int,
    ): Boolean {
        val outerR = (r * 1.40f).roundToInt()
        if (cx - outerR < roiX || cx + outerR >= roiX + roiW || cy - outerR < roiY || cy + outerR >= roiY + roiH) {
            return false
        }
        fun pixelAt(gx: Int, gy: Int): Int = pixels[(gy - roiY) * roiW + (gx - roiX)]

        val p = (r * 0.78f).roundToInt()
        val o = (r * 1.28f).roundToInt()
        var quadLift = 0
        if (lum(pixelAt(cx - p, cy)) - lum(pixelAt(cx - o, cy)) >= 12) quadLift++
        if (lum(pixelAt(cx + p, cy)) - lum(pixelAt(cx + o, cy)) >= 12) quadLift++
        if (lum(pixelAt(cx, cy - p)) - lum(pixelAt(cx, cy - o)) >= 12) quadLift++
        if (lum(pixelAt(cx, cy + p)) - lum(pixelAt(cx, cy + o)) >= 12) quadLift++
        if (quadLift < 3) return false

        val step = max(1, r / 6)
        var ringSum = 0L
        var ringN = 0
        var outSum = 0L
        var outN = 0
        var dy = -outerR
        while (dy <= outerR) {
            var dx = -outerR
            while (dx <= outerR) {
                val d = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (d > r * 0.58f && d <= r * 0.96f) {
                    ringSum += lum(pixelAt(cx + dx, cy + dy))
                    ringN++
                } else if (d >= r * 1.15f && d <= r * 1.40f) {
                    outSum += lum(pixelAt(cx + dx, cy + dy))
                    outN++
                }
                dx += step
            }
            dy += step
        }
        if (ringN == 0 || outN == 0) return false
        val ringAvg = ringSum.toFloat() / ringN
        val outAvg = outSum.toFloat() / outN
        if (ringAvg - outAvg < 18f) return false

        val coreLim = (r * 0.55f).roundToInt()
        var coreN = 0
        var coreGlyph = 0
        var cdy = -coreLim
        while (cdy <= coreLim) {
            var cdx = -coreLim
            while (cdx <= coreLim) {
                if (hypot(cdx.toDouble(), cdy.toDouble()) <= coreLim) {
                    coreN++
                    if (ringAvg - lum(pixelAt(cx + cdx, cy + cdy)) >= 14f) coreGlyph++
                }
                cdx += step
            }
            cdy += step
        }
        val glyphRatio = coreGlyph.toFloat() / max(1, coreN)
        return glyphRatio in 0.14f..0.75f
    }

    // ------------------------------------------------------------------
    // 2. Bottom-Center Continue Diamond Detector (YELLOW + CYAN, 100% relative)
    // ------------------------------------------------------------------

    fun detectBottomDiamondFromRoi(
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        fullW: Int,
        fullH: Int,
    ): DetectedDiamond? {
        if (fullW < fullH || roiW <= 0 || roiH <= 0 || pixels.size < roiW * roiH) return null

        val hh = fullH.toFloat() * fullH.toFloat()
        val minRelArea = 0.000025f
        val maxRelArea = 0.00055f

        val mask = BooleanArray(roiW * roiH)
        val vis = BooleanArray(roiW * roiH)
        val qx = IntArray(roiW * roiH)
        val qy = IntArray(roiW * roiH)
        val dxs = intArrayOf(-1, 1, 0, 0)
        val dys = intArrayOf(0, 0, -1, 1)

        for (color in arrayOf(DiamondColor.YELLOW, DiamondColor.CYAN)) {
            val isYellow = color == DiamondColor.YELLOW
            var anyMarked = false
            for (i in 0 until roiW * roiH) {
                val matched = if (isYellow) isYellowChevron(pixels[i]) else isCyanChevron(pixels[i])
                mask[i] = matched
                vis[i] = false
                if (matched) anyMarked = true
            }
            if (!anyMarked) continue

            for (y in 0 until roiH) {
                for (x in 0 until roiW) {
                    val startIdx = y * roiW + x
                    if (!mask[startIdx] || vis[startIdx]) continue

                    var head = 0
                    var tail = 0
                    qx[tail] = x
                    qy[tail] = y
                    tail++
                    vis[startIdx] = true

                    var minX = x
                    var maxX = x
                    var minY = y
                    var maxY = y
                    var sumX = 0L
                    var sumY = 0L

                    while (head < tail) {
                        val cx = qx[head]
                        val cy = qy[head]
                        head++
                        sumX += cx
                        sumY += cy
                        if (cx < minX) minX = cx
                        if (cx > maxX) maxX = cx
                        if (cy < minY) minY = cy
                        if (cy > maxY) maxY = cy

                        for (k in 0 until 4) {
                            val nx = cx + dxs[k]
                            val ny = cy + dys[k]
                            if (nx in 0 until roiW && ny in 0 until roiH) {
                                val ni = ny * roiW + nx
                                if (mask[ni] && !vis[ni]) {
                                    vis[ni] = true
                                    qx[tail] = nx
                                    qy[tail] = ny
                                    tail++
                                }
                            }
                        }
                    }

                    val count = tail
                    val relArea = count / hh
                    if (relArea < minRelArea || relArea > maxRelArea) continue

                    val bw = maxX - minX + 1
                    val bh = maxY - minY + 1
                    val relW = bw.toFloat() / fullH
                    val relH = bh.toFloat() / fullH
                    if (relW !in 0.007f..0.036f || relH !in 0.004f..0.026f || bw < bh * 1.05f) continue

                    val relCx = (roiX + sumX.toFloat() / count) / fullW
                    val relCy = (roiY + sumY.toFloat() / count) / fullH
                    if (abs(relCx - 0.50f) > 0.018f) continue

                    val fill = count.toFloat() / (bw * bh)
                    if (fill !in 0.35f..0.88f) continue

                    // Inverted triangle ▼ check: top half significantly denser than bottom half, symmetric left/right
                    val midY = minY + bh / 2
                    val midX = (minX + maxX) / 2f
                    var topCnt = 0
                    var botCnt = 0
                    var leftCnt = 0
                    var rightCnt = 0
                    for (i in 0 until count) {
                        if (qy[i] < midY) topCnt++ else if (qy[i] > midY) botCnt++
                        if (qx[i] < midX) leftCnt++ else if (qx[i] > midX) rightCnt++
                    }
                    if (topCnt < botCnt * 1.25f) continue
                    val sym = min(leftCnt, rightCnt).toFloat() / max(1, max(leftCnt, rightCnt))
                    if (sym < 0.50f) continue

                    // Hollow interior directly above the downward chevron
                    val mxi = midX.roundToInt()
                    val aboveY0 = (minY - max(3, (fullH * 0.012f).roundToInt())).coerceAtLeast(0)
                    val aboveY1 = (minY - max(1, (fullH * 0.003f).roundToInt())).coerceAtLeast(0)
                    val coreHalfW = max(2, (bw * 0.35f).roundToInt())
                    var coreTot = 0
                    var coreHit = 0
                    for (yy in aboveY0..aboveY1) {
                        for (xx in (mxi - coreHalfW).coerceAtLeast(0)..(mxi + coreHalfW).coerceAtMost(roiW - 1)) {
                            coreTot++
                            if (mask[yy * roiW + xx]) coreHit++
                        }
                    }
                    val coreRatio = coreHit.toFloat() / max(1, coreTot)
                    if (coreRatio > 0.16f) continue

                    // Clean isolated sides outside the diamond
                    var sideTot = 0
                    var sideHit = 0
                    val offStart = (bw * 0.85f).roundToInt()
                    val offEnd = (bw * 1.50f).roundToInt()
                    for (yy in minY..maxY) {
                        for (dir in intArrayOf(-1, 1)) {
                            for (off in offStart..offEnd) {
                                val xx = mxi + dir * off
                                if (xx in 0 until roiW) {
                                    sideTot++
                                    if (mask[yy * roiW + xx]) sideHit++
                                }
                            }
                        }
                    }
                    val sideRatio = sideHit.toFloat() / max(1, sideTot)
                    if (sideRatio > 0.12f) continue

                    return DetectedDiamond(
                        color = color,
                        cxPercent = relCx,
                        cyPercent = relCy,
                        fillRatio = fill,
                        symmetry = sym,
                    )
                }
            }
        }
        return null
    }

    // ------------------------------------------------------------------
    // 3. Relative Choice-Pill & Gold Bottom-Bar Layout Analyzer
    // ------------------------------------------------------------------

    internal data class LayoutAnalysis(
        val choices: List<ChoicePill>,
        val goldBarYPercent: Float?,
    )

    internal fun analyzeDialogueLayoutFromRoi(
        pixels: IntArray,
        roiX: Int,
        roiY: Int,
        roiW: Int,
        roiH: Int,
        fullW: Int,
        fullH: Int,
    ): LayoutAnalysis {
        if (fullW < fullH || roiW <= 0 || roiH <= 0 || pixels.size < roiW * roiH) {
            return LayoutAnalysis(emptyList(), null)
        }

        fun pixelAt(gx: Int, gy: Int): Int = pixels[(gy - roiY) * roiW + (gx - roiX)]

        // 3a) Detect choice pill white speech-bubble icons on right side (relative to center + H!)
        val r = max(6, (fullH * 0.016f).roundToInt())
        val step = max(2, r / 3)
        val probe = (r * 0.65f).roundToInt()
        val padY = (r * 1.15f).roundToInt()
        val xStart = max(roiX + r + 2, (fullW * 0.50f + fullH * 0.19f).roundToInt())
        val xEnd = min(roiX + roiW - r - 3, (fullW * 0.50f + fullH * 0.36f).roundToInt())
        val yStart = max(roiY + padY + 2, (fullH * 0.24f).toInt())
        val yEnd = min(roiY + roiH - padY - 3, (fullH * 0.82f).toInt())

        val rawChoices = ArrayList<Pair<Int, Int>>(8)
        val pillSpanX = (fullH * 0.28f).roundToInt()
        val pillStepX = max(3, r / 2)
        val textStep = max(2, r / 4)

        var cy = yStart
        while (cy <= yEnd) {
            var cx = xStart
            while (cx <= xEnd) {
                if (isChoiceBubbleWhite(pixelAt(cx - probe, cy)) &&
                    isChoiceBubbleWhite(pixelAt(cx + probe, cy)) &&
                    isChoiceBubbleWhite(pixelAt(cx, cy - probe)) &&
                    isChoiceBubbleWhite(pixelAt(cx, cy + probe))
                ) {
                    var diskTot = 0
                    var diskBr = 0
                    var coreTot = 0
                    var coreDk = 0
                    val innerStep = max(2, r / 5)
                    var dy = -r
                    while (dy <= r) {
                        var dx = -r
                        while (dx <= r) {
                            val dist = hypot(dx.toDouble(), dy.toDouble())
                            if (dist <= r * 0.90) {
                                val rgb = pixelAt(cx + dx, cy + dy)
                                val l = lum(rgb)
                                val s = sat(rgb)
                                diskTot++
                                if (l >= 210 && s <= 35) diskBr++
                                if (dist <= r * 0.50) {
                                    coreTot++
                                    if (l <= 145) coreDk++
                                }
                            }
                            dx += innerStep
                        }
                        dy += innerStep
                    }
                    val dBr = diskBr.toFloat() / max(1, diskTot)
                    val cDk = coreDk.toFloat() / max(1, coreTot)
                    if (dBr >= 0.65f && cDk in 0.08f..0.48f) {
                        // Verify dark rounded choice pill + white option text extending rightward
                        var surroundTot = 0
                        var surroundDark = 0
                        val sxStart = max(roiX, cx - (r * 1.35f).roundToInt())
                        val sxEnd = min(roiX + roiW - 1, cx + pillSpanX)
                        var sx = sxStart
                        while (sx <= sxEnd) {
                            val topY = cy - padY
                            val botY = cy + padY
                            if (topY >= roiY && topY < roiY + roiH) {
                                surroundTot++
                                if (lum(pixelAt(sx, topY)) <= 145) surroundDark++
                            }
                            if (botY >= roiY && botY < roiY + roiH) {
                                surroundTot++
                                if (lum(pixelAt(sx, botY)) <= 145) surroundDark++
                            }
                            sx += pillStepX
                        }
                        val sDk = surroundDark.toFloat() / max(1, surroundTot)

                        var bodyTot = 0
                        var bodyBright = 0
                        var bodyDark = 0
                        val txStart = min(roiX + roiW - 1, cx + (r * 1.5f).roundToInt())
                        val txEnd = min(roiX + roiW - 1, cx + pillSpanX)
                        val tyHalf = (r * 0.55f).roundToInt()
                        var tx = txStart
                        while (tx <= txEnd) {
                            var tdy = -tyHalf
                            while (tdy <= tyHalf) {
                                val yy = cy + tdy
                                if (yy >= roiY && yy < roiY + roiH) {
                                    val rgb = pixelAt(tx, yy)
                                    val l = lum(rgb)
                                    bodyTot++
                                    if (l >= 195 && sat(rgb) <= 45) bodyBright++
                                    else if (l <= 140) bodyDark++
                                }
                                tdy += textStep
                            }
                            tx += textStep
                        }
                        val brightRatio = bodyBright.toFloat() / max(1, bodyTot)
                        val darkRatio = bodyDark.toFloat() / max(1, bodyTot)
                        if (sDk >= 0.55f && brightRatio >= 0.03f && darkRatio >= 0.20f) {
                            rawChoices.add(cx to cy)
                        }
                    }
                }
                cx += step
            }
            cy += step
        }

        // NMS on choice bubbles and keep vertically aligned column
        val kept = ArrayList<Pair<Int, Int>>(6)
        val nmsDist = r * 2.5f
        for (ic in rawChoices) {
            if (kept.none { k -> hypot((ic.first - k.first).toDouble(), (ic.second - k.second).toDouble()) < nmsDist }) {
                kept.add(ic)
            }
        }
        kept.sortBy { it.second }

        val choicePills = kept.map { (x, y) ->
            ChoicePill(
                iconXPercent = x.toFloat() / fullW,
                centerYPercent = y.toFloat() / fullH,
            )
        }

        // 3b) Detect horizontal gold speaker divider bar (X 25%..75% W, Y 55%..85% H)
        val gx0 = max(roiX, (fullW * 0.25f).toInt())
        val gx1 = min(roiX + roiW - 1, (fullW * 0.75f).toInt())
        val gy0 = max(roiY, (fullH * 0.55f).toInt())
        val gy1 = min(roiY + roiH - 1, (fullH * 0.85f).toInt())
        val gStepX = max(2, fullW / 390)

        var bestGoldY = -1
        var bestGoldCnt = 0
        var totalSamplesPerRow = 1
        if (gx1 > gx0 && gy1 > gy0) {
            totalSamplesPerRow = max(1, (gx1 - gx0) / gStepX)
            for (y in gy0..gy1) {
                var cnt = 0
                var x = gx0
                while (x < gx1) {
                    if (isGoldDividerPixel(pixelAt(x, y))) cnt++
                    x += gStepX
                }
                if (cnt > bestGoldCnt) {
                    bestGoldCnt = cnt
                    bestGoldY = y
                }
            }
        }
        val goldCoverage = bestGoldCnt.toFloat() / totalSamplesPerRow
        val goldBarYPercent = if (bestGoldY >= 0 && goldCoverage >= 0.25f) {
            bestGoldY.toFloat() / fullH
        } else {
            null
        }

        return LayoutAnalysis(choices = choicePills, goldBarYPercent = goldBarYPercent)
    }

    // ------------------------------------------------------------------
    // ROI extraction & color helpers
    // ------------------------------------------------------------------

    private class RoiSlice(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val pixels: IntArray,
    )

    private fun extractRoi(
        bitmap: Bitmap,
        x0Pct: Float,
        y0Pct: Float,
        x1Pct: Float,
        y1Pct: Float,
    ): RoiSlice {
        val fw = bitmap.width
        val fh = bitmap.height
        val x0 = (fw * x0Pct).toInt().coerceIn(0, fw - 1)
        val y0 = (fh * y0Pct).toInt().coerceIn(0, fh - 1)
        val x1 = (fw * x1Pct).toInt().coerceIn(x0 + 1, fw)
        val y1 = (fh * y1Pct).toInt().coerceIn(y0 + 1, fh)
        val rw = x1 - x0
        val rh = y1 - y0
        val pixels = IntArray(rw * rh)
        bitmap.getPixels(pixels, 0, rw, x0, y0, rw, rh)
        return RoiSlice(x0, y0, rw, rh, pixels)
    }

    private fun emptyResult(w: Int, h: Int, startNano: Long, note: String): DetectionResult =
        DetectionResult(
            dialogueDetected = false,
            matchSource = MatchSource.NONE,
            playWithCompanion = false,
            companionChainLength = 0,
            totalIconsFound = 0,
            icons = emptyList(),
            bottomDiamond = null,
            choicePills = emptyList(),
            goldBarYPercent = null,
            autoTapTarget = null,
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

    private fun isChoiceBubbleWhite(rgb: Int): Boolean = lum(rgb) >= 210 && sat(rgb) <= 35

    private fun isYellowChevron(rgb: Int): Boolean {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return r >= 190 && g >= 125 && b <= 125 && (r - b) >= 105 && (r - g) <= 105
    }

    private fun isCyanChevron(rgb: Int): Boolean {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return b >= 170 && g >= 140 && r <= 155 && (b - r) >= 75 && (g - r) >= 45
    }

    private fun isGoldDividerPixel(rgb: Int): Boolean {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return r >= 135 && g >= 110 && b <= 95 && (r - b) >= 45 && abs(r - g) <= 55
    }
}
