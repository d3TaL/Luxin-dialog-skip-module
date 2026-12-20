package io.github.d3tal.luxin.dialogskip

import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogSkipEngineTest {

    @Test
    fun defaultIntervalIs100msAndDefaultTargetMatchesGenshinChoiceZone() {
        val defaults = ModulePrefs.defaultSettings()
        assertEquals(100, defaults.clickDelayMs)
        assertEquals(25, defaults.gestureDurationMs)
        assertEquals(0.72f, defaults.coordXPercent, 0.001f)
        assertEquals(0.64f, defaults.coordYPercent, 0.001f)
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
    fun screenMetricsToTapPointClampsOutOfRangeValues() {
        val screen = ScreenMetrics(width = 1560, height = 720, rotation = 1, density = 2f, source = "test")
        val (xMin, yMin) = screen.toTapPoint(-1f, -1f)
        val (xMax, yMax) = screen.toTapPoint(2f, 2f)
        assertTrue(xMin >= 1f && xMin <= screen.width * 0.03f)
        assertTrue(yMin >= 1f && yMin <= screen.height * 0.03f)
        assertTrue(xMax >= screen.width * 0.97f && xMax <= screen.width - 1f)
        assertTrue(yMax >= screen.height * 0.97f && yMax <= screen.height - 1f)
    }
}
