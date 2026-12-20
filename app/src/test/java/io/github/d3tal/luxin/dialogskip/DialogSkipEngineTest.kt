package io.github.d3tal.luxin.dialogskip

import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.vision.DialogueHudDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class DialogSkipEngineTest {

    @Test
    fun defaultIntervalIs100msAndAutoDetectEnabledByDefault() {
        val defaults = ModulePrefs.defaultSettings()
        assertEquals(100, defaults.clickDelayMs)
        assertEquals(25, defaults.gestureDurationMs)
        assertEquals(0.72f, defaults.coordXPercent, 0.001f)
        assertEquals(0.64f, defaults.coordYPercent, 0.001f)
        assertTrue(defaults.autoDetectDialogue)
        assertTrue(defaults.useMultiPointProbe)
        assertTrue(defaults.showTargetMarker)
    }

    @Test
    fun probeYAlternatesBetween66And62ForDefault64() {
        val y0 = DialogSkipAccessibilityService.resolveProbeY(0.64f, useMultiPointProbe = true, probeIndex = 0)
        val y1 = DialogSkipAccessibilityService.resolveProbeY(0.64f, useMultiPointProbe = true, probeIndex = 1)
        val y2 = DialogSkipAccessibilityService.resolveProbeY(0.64f, useMultiPointProbe = true, probeIndex = 2)

        assertEquals(0.66f, y0, 0.001f)
        assertEquals(0.62f, y1, 0.001f)
        assertEquals(0.66f, y2, 0.001f)
    }

    @Test
    fun probeDisabledUsesExactBaseY() {
        val y = DialogSkipAccessibilityService.resolveProbeY(0.95f, useMultiPointProbe = false, probeIndex = 1)
        assertEquals(0.95f, y, 0.001f)
    }

    @Test
    fun strokeDurationAlwaysFitsInsideClickInterval() {
        assertEquals(25L, DialogSkipAccessibilityService.resolveStrokeDurationMs(requestedStrokeMs = 25, intervalMs = 100))
        assertEquals(35L, DialogSkipAccessibilityService.resolveStrokeDurationMs(requestedStrokeMs = 80, intervalMs = 50))
        assertEquals(10L, DialogSkipAccessibilityService.resolveStrokeDurationMs(requestedStrokeMs = 1, intervalMs = 100))
    }

    @Test
    fun screenMetricsToTapPointMapsLandscape1560x720Accurately() {
        val landscape = ScreenMetrics(width = 1560, height = 720, rotation = 1, density = 2f, source = "test")
        val (x, y) = landscape.toTapPoint(0.72f, 0.64f)
        assertEquals(1123.2f, x, 0.5f)
        assertEquals(460.8f, y, 0.5f)
        assertTrue(landscape.isLandscape)
    }

    @Test
    fun hudDetectorMatchesPlainDialogueWithPlayIconAndCompanions() {
        val fullW = 1560
        val fullH = 720
        val roiW = 680
        val roiH = 110
        val pixels = IntArray(roiW * roiH) { 0xFF3A4554.toInt() }

        // Draw synthetic Genshin top-left HUD at exact real coordinates (1560x720)
        drawCircleButton(pixels, roiW, roiH, cx = 180, cy = 39, r = 15, playTriangle = true)
        drawCircleButton(pixels, roiW, roiH, cx = 301, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 363, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 425, cy = 39, r = 15, playTriangle = false)

        val res = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = true)
        assertTrue("Expected dialogue start match: ${res.shortSummary()}", res.dialogueDetected)
        assertTrue("Expected Play+companion match", res.playWithCompanion)
        assertEquals(3, res.companionChainLength)
    }

    @Test
    fun hudDetectorMatchesChoiceScreenWhenPlayIconIsDimmed() {
        val fullW = 1560
        val fullH = 720
        val roiW = 680
        val roiH = 110
        val pixels = IntArray(roiW * roiH) { 0xFF425063.toInt() }

        // Play icon dimmed (not bright), while Log + Eye + Speaker remain bright white
        drawCircleButton(pixels, roiW, roiH, cx = 301, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 363, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 425, cy = 39, r = 15, playTriangle = false)

        val startRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = true)
        val keepRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = false)
        assertTrue("Expected choice screen start match: ${startRes.shortSummary()}", startRes.dialogueDetected)
        assertTrue("Expected choice screen keep match: ${keepRes.shortSummary()}", keepRes.dialogueDetected)
        assertFalse(startRes.playWithCompanion)
        assertEquals(3, startRes.companionChainLength)
    }

    @Test
    fun hudDetectorRejectsUniformSnowAndDarkGameplayScreens() {
        val fullW = 1560
        val fullH = 720
        val roiW = 680
        val roiH = 110

        val dark = IntArray(roiW * roiH) { 0xFF1F2430.toInt() }
        val snow = IntArray(roiW * roiH) { 0xFFF4F6FA.toInt() }

        assertFalse(DialogueHudDetector.detectFromRoi(dark, 0, 0, roiW, roiH, fullW, fullH, startMode = true).dialogueDetected)
        assertFalse(DialogueHudDetector.detectFromRoi(snow, 0, 0, roiW, roiH, fullW, fullH, startMode = true).dialogueDetected)
    }

    @Test
    fun hudDetectorKeepsActiveOnTwoCompanionButtonsButDoesNotFalseStart() {
        val fullW = 1560
        val fullH = 720
        val roiW = 680
        val roiH = 110
        val pixels = IntArray(roiW * roiH) { 0xFF2D3644.toInt() }

        drawCircleButton(pixels, roiW, roiH, cx = 301, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 363, cy = 39, r = 15, playTriangle = false)

        val startRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = true)
        val keepRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = false)
        assertFalse("2 companions without Play should not false-start", startRes.dialogueDetected)
        assertTrue("2 companions should keep an already-active unvoiced dialogue going", keepRes.dialogueDetected)
    }

    private fun drawCircleButton(
        pixels: IntArray,
        roiW: Int,
        roiH: Int,
        cx: Int,
        cy: Int,
        r: Int,
        playTriangle: Boolean,
    ) {
        val white = 0xFFF2F0EA.toInt()
        val darkGlyph = 0xFF3E4554.toInt()
        for (dy in -r..r) {
            val y = cy + dy
            if (y !in 0 until roiH) continue
            for (dx in -r..r) {
                val x = cx + dx
                if (x !in 0 until roiW) continue
                val d = hypot(dx.toDouble(), dy.toDouble())
                if (d <= r) {
                    val isGlyph = if (playTriangle) {
                        // Right-pointing triangle ▶ (heavier on left side dx <= 0)
                        dx in -5..5 && abs(dy) <= ((5 - dx) * 0.65).toInt()
                    } else {
                        // Symmetric inner icon (3 horizontal bars like ≡)
                        dx in -6..6 && (abs(dy) <= 1 || abs(dy) in 4..5)
                    }
                    pixels[y * roiW + x] = if (isGlyph) darkGlyph else white
                }
            }
        }
    }
}
