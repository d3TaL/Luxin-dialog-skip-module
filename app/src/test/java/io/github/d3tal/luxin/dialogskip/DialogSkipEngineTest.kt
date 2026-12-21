package io.github.d3tal.luxin.dialogskip

import android.view.Surface
import io.github.d3tal.luxin.dialogskip.diagnostics.ScreenMetrics
import io.github.d3tal.luxin.dialogskip.macro.DefaultPresets
import io.github.d3tal.luxin.dialogskip.macro.DefaultSectors
import io.github.d3tal.luxin.dialogskip.macro.MacroGesturePlanner
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroStep
import io.github.d3tal.luxin.dialogskip.macro.MacroStore
import io.github.d3tal.luxin.dialogskip.macro.RecordedTouchParser
import io.github.d3tal.luxin.dialogskip.macro.SectorGroup
import io.github.d3tal.luxin.dialogskip.macro.SectorStore
import io.github.d3tal.luxin.dialogskip.macro.StepType
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.vision.DialogueHudDetector
import io.github.d3tal.luxin.dialogskip.vision.ScreenSectorDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class DialogSkipEngineTest {

    @Test
    fun defaultIntervalIs100msAndAutoDetectAndAutoAdaptEnabledByDefault() {
        val defaults = ModulePrefs.defaultSettings()
        assertEquals(100, defaults.clickDelayMs)
        assertEquals(25, defaults.gestureDurationMs)
        assertEquals(0.72f, defaults.coordXPercent, 0.001f)
        assertEquals(0.64f, defaults.coordYPercent, 0.001f)
        assertTrue(defaults.autoDetectDialogue)
        assertTrue(defaults.autoAdaptTapPoint)
        assertTrue(defaults.useMultiPointProbe)
        assertFalse(defaults.showTargetMarker)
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

        drawCircleButton(pixels, roiW, roiH, cx = 301, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 363, cy = 39, r = 15, playTriangle = false)
        drawCircleButton(pixels, roiW, roiH, cx = 425, cy = 39, r = 15, playTriangle = false)

        val startRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = true)
        val keepRes = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = false)
        assertTrue(startRes.dialogueDetected)
        assertTrue(keepRes.dialogueDetected)
        assertFalse(startRes.playWithCompanion)
        assertEquals(3, startRes.companionChainLength)
    }

    @Test
    fun bottomDiamondDetectsYellowAndCyanAcross720pAnd1080p() {
        for ((fullW, fullH) in listOf(1560 to 720, 2340 to 1080)) {
            val roiX = (fullW * 0.475f).toInt()
            val roiY = (fullH * 0.835f).toInt()
            val roiW = (fullW * 0.525f).toInt() - roiX
            val roiH = (fullH * 0.990f).toInt() - roiY

            // Yellow cutscene diamond at (50%, 94.8%)
            val yellowPixels = IntArray(roiW * roiH) { 0xFF282D36.toInt() }
            drawInvertedChevron(
                pixels = yellowPixels,
                roiW = roiW,
                roiH = roiH,
                cx = fullW / 2 - roiX,
                topY = (fullH * 0.943f).roundToInt() - roiY,
                halfW = (fullH * 0.0075f).roundToInt(),
                height = (fullH * 0.0085f).roundToInt(),
                color = 0xFFFEB807.toInt(),
            )
            val yRes = DialogueHudDetector.detectBottomDiamondFromRoi(yellowPixels, roiX, roiY, roiW, roiH, fullW, fullH)
            assertNotNull("Yellow diamond should match at ${fullW}x${fullH}", yRes)
            assertEquals(DialogueHudDetector.DiamondColor.YELLOW, yRes!!.color)
            assertEquals(0.50f, yRes.cxPercent, 0.01f)

            // Cyan popup diamond at (50%, 93.4%)
            val cyanPixels = IntArray(roiW * roiH) { 0xFF283032.toInt() }
            drawInvertedChevron(
                pixels = cyanPixels,
                roiW = roiW,
                roiH = roiH,
                cx = fullW / 2 - roiX,
                topY = (fullH * 0.930f).roundToInt() - roiY,
                halfW = (fullH * 0.0075f).roundToInt(),
                height = (fullH * 0.0080f).roundToInt(),
                color = 0xFF39F5FE.toInt(),
            )
            val cRes = DialogueHudDetector.detectBottomDiamondFromRoi(cyanPixels, roiX, roiY, roiW, roiH, fullW, fullH)
            assertNotNull("Cyan diamond should match at ${fullW}x${fullH}", cRes)
            assertEquals(DialogueHudDetector.DiamondColor.CYAN, cRes!!.color)
            assertEquals(0.50f, cRes.cxPercent, 0.01f)
        }
    }

    @Test
    fun bottomDiamondRejectsSolidColorAndHorizontalShieldBar() {
        val fullW = 1560
        val fullH = 720
        val roiX = (fullW * 0.475f).toInt()
        val roiY = (fullH * 0.835f).toInt()
        val roiW = (fullW * 0.525f).toInt() - roiX
        val roiH = (fullH * 0.990f).toInt() - roiY

        // Wide horizontal yellow bar (like shield/HP bar) must be rejected
        val barPixels = IntArray(roiW * roiH) { 0xFF202530.toInt() }
        for (y in 40..46) {
            for (x in 5 until roiW - 5) {
                barPixels[y * roiW + x] = 0xFFFEB807.toInt()
            }
        }
        assertNull(DialogueHudDetector.detectBottomDiamondFromRoi(barPixels, roiX, roiY, roiW, roiH, fullW, fullH))

        // Solid cyan water must be rejected
        val solidCyan = IntArray(roiW * roiH) { 0xFF39F5FE.toInt() }
        assertNull(DialogueHudDetector.detectBottomDiamondFromRoi(solidCyan, roiX, roiY, roiW, roiH, fullW, fullH))
    }

    @Test
    fun autoTapTargetAdaptsRelativelyToChoicesGoldBarAndCutsceneDiamond() {
        // 1) Choice pills -> aims directly at last/first choice pill, relative to aspect ratio
        val choices = listOf(
            DialogueHudDetector.ChoicePill(0.622f, 0.422f),
            DialogueHudDetector.ChoicePill(0.622f, 0.511f),
            DialogueHudDetector.ChoicePill(0.622f, 0.594f),
        )
        val lastAim = DialogueHudDetector.computeAutoTapTarget(
            fullW = 1560, fullH = 720, hudMatched = true, diamond = null,
            choices = choices, goldBarYPercent = 0.710f, choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
        )!!
        assertEquals(0.594f, lastAim.yPercent, 0.005f)
        assertTrue(lastAim.xPercent in 0.68f..0.75f)
        assertFalse(lastAim.pauseForManualChoice)

        val ignoreAim = DialogueHudDetector.computeAutoTapTarget(
            fullW = 1560, fullH = 720, hudMatched = true, diamond = null,
            choices = choices, goldBarYPercent = 0.710f, choiceMode = ModulePrefs.ChoiceMode.IGNORE,
        )!!
        assertTrue(ignoreAim.pauseForManualChoice)

        // 2) Plain dialogue with varying bottom bar height -> adapts proportionally above gold bar
        val oneLineAim = DialogueHudDetector.computeAutoTapTarget(
            fullW = 2340, fullH = 1080, hudMatched = true, diamond = null,
            choices = emptyList(), goldBarYPercent = 0.774f, choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
        )!!
        val fourLineAim = DialogueHudDetector.computeAutoTapTarget(
            fullW = 2340, fullH = 1080, hudMatched = true, diamond = null,
            choices = emptyList(), goldBarYPercent = 0.710f, choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
        )!!
        assertEquals(0.664f, oneLineAim.yPercent, 0.005f)
        assertEquals(0.600f, fourLineAim.yPercent, 0.005f)

        // 3) Cutscene / tutorial popup with cyan diamond only -> aims safely on diamond
        val cyan = DialogueHudDetector.DetectedDiamond(DialogueHudDetector.DiamondColor.CYAN, 0.50f, 0.934f, 0.60f, 1.0f)
        val popupAim = DialogueHudDetector.computeAutoTapTarget(
            fullW = 1560, fullH = 720, hudMatched = false, diamond = cyan,
            choices = emptyList(), goldBarYPercent = null, choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
        )!!
        assertEquals(0.50f, popupAim.xPercent, 0.005f)
        assertEquals(0.934f, popupAim.yPercent, 0.005f)
        assertEquals("diamond_cyan", popupAim.reason)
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
    fun hudDetectorMatchesCutsceneChoiceScreenWhenOnlyEyeIsBrightAndNeighborsAreDimmed() {
        val fullW = 1560
        val fullH = 720
        val roiW = 680
        val roiH = 110
        // Vivid blue sky background (like Screenshot_20261220_183014)
        val blueBg = 0xFF1A6BE0.toInt()
        val pixels = IntArray(roiW * roiH) { blueBg }

        // Only Eye (363,39) is bright white; Log (301,39) and Speaker (425,39) are dimmed blue-tinted translucent circles
        drawCircleButton(pixels, roiW, roiH, cx = 363, cy = 39, r = 15, playTriangle = false)
        drawDimmedCircleButton(pixels, roiW, roiH, cx = 301, cy = 39, r = 15)
        drawDimmedCircleButton(pixels, roiW, roiH, cx = 425, cy = 39, r = 15)

        val res = DialogueHudDetector.detectFromRoi(pixels, 0, 0, roiW, roiH, fullW, fullH, startMode = true)
        assertTrue("Expected dimmed-HUD cutscene match: ${res.shortSummary()}", res.dialogueDetected)
        assertEquals(3, res.companionChainLength)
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

    @Test
    fun defaultDailyRoutePresetHasValidRelativeCoordsZoomSwipeAndRoundTripsJson() {
        val preset = DefaultPresets.dailyRoutePreset()
        assertEquals(31, preset.steps.size)
        assertTrue(preset.steps.any { it.type == StepType.TAP })

        // Step 4 must be a single-stroke SWIPE up along the map zoom slider sector
        val zoomStep = preset.steps[3]
        assertEquals(StepType.SWIPE, zoomStep.type)
        assertTrue("Map slider swipe must go UP (y2 < y1)", zoomStep.y2 < zoomStep.y1)
        assertEquals(DefaultSectors.MAP_ZOOM_SLIDER, zoomStep.sectorId)
        assertEquals(0, zoomStep.holdEndMs)

        // Step 8 (Walk 1) has simultaneous Jump overlay tap + left veer segment (5200ms total)
        val walk1 = preset.steps[7]
        assertEquals(StepType.SWIPE, walk1.type)
        assertEquals(5200, walk1.totalGestureDurationMs())
        assertEquals(1, walk1.extraSegments.size)
        assertEquals(1, walk1.overlayTaps.size)

        // Step 15 (Walk 2) has 2 simultaneous Dash overlay taps + 4 steering segments (7630ms total)
        val walk2 = preset.steps[14]
        assertEquals(StepType.SWIPE, walk2.type)
        assertEquals(7630, walk2.totalGestureDurationMs())
        assertEquals(4, walk2.extraSegments.size)
        assertEquals(2, walk2.overlayTaps.size)

        for (step in preset.steps) {
            assertTrue("x1 out of range in ${step.label}", step.x1 in 0.02f..0.98f)
            assertTrue("y1 out of range in ${step.label}", step.y1 in 0.02f..0.98f)
            assertTrue("x2 out of range in ${step.label}", step.x2 in 0.02f..0.98f)
            assertTrue("y2 out of range in ${step.label}", step.y2 in 0.02f..0.98f)
            for (seg in step.extraSegments) {
                assertTrue("seg.x out of range in ${step.label}", seg.x in 0.02f..0.98f)
                assertTrue("seg.y out of range in ${step.label}", seg.y in 0.02f..0.98f)
            }
            for (tap in step.overlayTaps) {
                assertTrue("tap.x out of range in ${step.label}", tap.x in 0.02f..0.98f)
                assertTrue("tap.y out of range in ${step.label}", tap.y in 0.02f..0.98f)
            }
        }

        val json = MacroStore.serializeStorageJson(listOf(preset), preset.id)
        val (restoredList, restoredSelected) = MacroStore.parseStorageJson(json)
        assertEquals(preset.id, restoredSelected)
        assertEquals(1, restoredList.size)
        assertEquals(preset.name, restoredList.first().name)
        assertEquals(preset.steps.size, restoredList.first().steps.size)
        assertEquals(walk1.extraSegments, restoredList.first().steps[7].extraSegments)
        assertEquals(walk1.overlayTaps, restoredList.first().steps[7].overlayTaps)
        assertEquals(walk2.overlayTaps, restoredList.first().steps[14].overlayTaps)
    }

    @Test
    fun atomicGesturePlannerHoldsJoystickContinuouslyAndTimesOverlayTapsAccurately() {
        val preset = DefaultPresets.dailyRoutePreset()

        // 1. Zoom slider drag with 70ms start dwell + 60ms end hold -> single atomic stroke
        val zoomStep = preset.steps[3].copy(holdEndMs = 60)
        val zoomPlan = MacroGesturePlanner.buildAtomicPlan(zoomStep, 2340, 1080, startDwellMs = 70)
        assertEquals(70 + 380 + 60, zoomPlan.totalDurationMs)
        val zoomAtStart = MacroGesturePlanner.sampleAtFraction(zoomPlan.points, 40f / zoomPlan.totalDurationMs)
        val zoomAtEnd = MacroGesturePlanner.sampleAtFraction(zoomPlan.points, 490f / zoomPlan.totalDurationMs)
        assertEquals(2340 * 0.054f, zoomAtStart.x, 12f)
        assertEquals(1080 * 0.600f, zoomAtStart.y, 12f)
        assertEquals(1080 * 0.411f, zoomAtEnd.y, 12f)

        // 2. Walk 1 (5200ms) with simultaneous Jump at 2700ms and left veer at 4500..5200ms
        val w1Plan = MacroGesturePlanner.buildAtomicPlan(preset.steps[7], 2340, 1080)
        assertEquals(5200, w1Plan.totalDurationMs)
        assertEquals(1, w1Plan.overlayTaps.size)
        assertEquals(2700, w1Plan.overlayTaps.first().startTimeMs)
        // At t = 2500ms (deep inside hold!), pointer must remain locked right on joystick forward (0.145, 0.640)
        val w1MidHold = MacroGesturePlanner.sampleAtFraction(w1Plan.points, 2500f / 5200f)
        assertEquals(2340 * 0.145f, w1MidHold.x, 14f)
        assertEquals(1080 * 0.640f, w1MidHold.y, 14f)
        // At t = 5000ms (during final left veer), pointer must be held at (0.080, 0.710)
        val w1LeftVeer = MacroGesturePlanner.sampleAtFraction(w1Plan.points, 5000f / 5200f)
        assertEquals(2340 * 0.080f, w1LeftVeer.x, 14f)
        assertEquals(1080 * 0.710f, w1LeftVeer.y, 14f)

        // 3. Walk 2 (7630ms) with 2 simultaneous Dashes at 1500ms & 5800ms
        val w2Plan = MacroGesturePlanner.buildAtomicPlan(preset.steps[14], 1560, 720)
        assertEquals(7630, w2Plan.totalDurationMs)
        assertEquals(2, w2Plan.overlayTaps.size)
        assertEquals(1500, w2Plan.overlayTaps[0].startTimeMs)
        assertEquals(5800, w2Plan.overlayTaps[1].startTimeMs)
        for (pt in w2Plan.points) {
            assertTrue("X in bounds", pt.x in 1f..1559f)
            assertTrue("Y in bounds", pt.y in 1f..719f)
        }
    }

    @Test
    fun macroStoreAutoMigratesV1DefaultRouteWhileKeepingCustomPresets() {
        val oldDefault = MacroPreset(
            id = DefaultPresets.DAILY_ROUTE_ID,
            name = "Ежедневный маршрут",
            steps = listOf(MacroStep(label = "Old step")),
        )
        val custom = MacroPreset(
            id = "custom_1",
            name = "Мой пресет",
            steps = listOf(MacroStep(label = "Custom tap")),
        )
        val v1Json = MacroStore.serializeStorageJson(
            presets = listOf(oldDefault, custom),
            selectedId = oldDefault.id,
            defaultRouteVersion = 1,
        )
        val loaded = MacroStore.parseStorageJsonFull(v1Json)
        assertEquals(1, loaded.defaultRouteVersion)

        val migrated = MacroStore.migrateDefaultPresetIfNeeded(loaded)
        assertEquals(DefaultPresets.DAILY_ROUTE_VERSION, migrated.defaultRouteVersion)
        assertEquals(2, migrated.presets.size)
        assertEquals(31, migrated.presets[0].steps.size)
        assertEquals("Мой пресет", migrated.presets[1].name)
        assertEquals(1, migrated.presets[1].steps.size)
    }

    @Test
    fun sectorsAdaptAcrossAspectRatiosCutoutsAndResolveMacroSteps() {
        val refs = DefaultSectors.referenceSectors()
        assertEquals(23, refs.size)

        // 16:9 (1920x1080) has narrower aspect ratio than 19.5:9 -> CENTER-anchored right options shift further right
        val choiceRef = refs.first { it.id == DefaultSectors.UI_CHOICE_1 }
        val choice16by9 = DefaultSectors.adaptForDisplay(choiceRef, 1920, 1080, 0, 0)
        assertTrue("16:9 choice X (${choice16by9.cx}) should exceed 19.5:9 (${choiceRef.cx})", choice16by9.cx > choiceRef.cx + 0.03f)

        // Left punch-hole inset pushes LEFT-anchored minimap rightwards compared to zero cutout
        val minimapRef = refs.first { it.id == DefaultSectors.HUD_MINIMAP }
        val mapNoNotch = DefaultSectors.adaptForDisplay(minimapRef, 2340, 1080, 0, 90)
        val mapLeftNotch = DefaultSectors.adaptForDisplay(minimapRef, 2340, 1080, 110, 0)
        assertTrue("Left notch should shift minimap right", mapLeftNotch.cx > mapNoNotch.cx + 0.02f)

        // SectorStore JSON round-trip
        val json = SectorStore.serializeStorageJson(refs)
        val restored = SectorStore.parseStorageJson(json)
        assertEquals(refs.size, restored.size)
        assertEquals(DefaultSectors.HUD_JOYSTICK, restored[1].id)

        // Live resolution shifts joystick start, end, extraSegments, AND overlay tap
        val preset = DefaultPresets.dailyRoutePreset()
        val walk1 = preset.steps[7]
        val customJoystick = refs.first { it.id == DefaultSectors.HUD_JOYSTICK }.copy(cx = 0.180f, cy = 0.740f)
        val customJump = refs.first { it.id == DefaultSectors.HUD_JUMP }.copy(cx = 0.910f, cy = 0.650f)
        val resolved = walk1.resolveWithSectors { id ->
            when (id) {
                DefaultSectors.HUD_JOYSTICK -> customJoystick
                DefaultSectors.HUD_JUMP -> customJump
                else -> null
            }
        }
        assertEquals(0.180f, resolved.x1, 0.001f)
        assertEquals(0.740f, resolved.y1, 0.001f)
        assertEquals(0.180f, resolved.x2, 0.001f)
        assertEquals(0.610f, resolved.y2, 0.001f) // shifted up by -0.030 along with joystick
        assertEquals(0.115f, resolved.extraSegments.first().x, 0.001f) // 0.080 + 0.035
        assertEquals(0.910f, resolved.overlayTaps.first().x, 0.001f)
        assertEquals(0.650f, resolved.overlayTaps.first().y, 0.001f)

        // SLIDER_V resolution aligns swipe X and vertical range strictly along the calibrated zoom bar
        val zoomStep = preset.steps[3]
        val customSlider = refs.first { it.id == DefaultSectors.MAP_ZOOM_SLIDER }.copy(cx = 0.042f, cy = 0.500f, h = 0.300f)
        val resolvedZoom = zoomStep.resolveWithSectors { id ->
            if (id == DefaultSectors.MAP_ZOOM_SLIDER) customSlider else null
        }
        assertEquals(0.042f, resolvedZoom.x1, 0.001f)
        assertEquals(0.042f, resolvedZoom.x2, 0.001f)
        assertEquals(0.575f, resolvedZoom.y1, 0.002f) // 0.500 + 0.300 * 0.25
        assertEquals(0.392f, resolvedZoom.y2, 0.002f) // 0.500 - 0.300 * 0.36
    }

    @Test
    fun screenSectorDetectorFindsCloseButtonCreamButtonsAndZoomBar() {
        val w = 1560
        val h = 720
        val pixels = IntArray(w * h) { 0xFF28313E.toInt() }

        // Draw top-right white circle Close `X` at (92%, 6.5%)
        val closeCx = (w * 0.920f).roundToInt()
        val closeCy = (h * 0.065f).roundToInt()
        drawCircleButton(pixels, w, h, cx = closeCx, cy = closeCy, r = 15, playTriangle = false)

        // Draw cream `Создать` pill at bottom-right (86%, 93%)
        val pillX0 = (w * 0.80f).roundToInt()
        val pillX1 = (w * 0.92f).roundToInt()
        val pillY0 = (h * 0.905f).roundToInt()
        val pillY1 = (h * 0.955f).roundToInt()
        for (y in pillY0..pillY1) {
            for (x in pillX0..pillX1) {
                pixels[y * w + x] = 0xFFECE5D8.toInt()
            }
        }

        val menuRes = ScreenSectorDetector.detectFromPixels(pixels, w, h, SectorGroup.MENU)
        assertNotNull("Expected ui_close match", menuRes.detectedSectors[DefaultSectors.UI_CLOSE])
        assertNotNull("Expected ui_primary_btn match", menuRes.detectedSectors[DefaultSectors.UI_PRIMARY_BTN])
        assertEquals(0.920f, menuRes.detectedSectors[DefaultSectors.UI_CLOSE]!!.first, 0.015f)
        assertEquals(0.860f, menuRes.detectedSectors[DefaultSectors.UI_PRIMARY_BTN]!!.first, 0.015f)
        assertNotNull("Expected measured right inset", menuRes.measuredRightInsetPct)

        // Draw left vertical zoom bar (+ at 37%, dark track 45..60%, - at 68%) at X = 5.4%
        val barX = (w * 0.054f).roundToInt()
        for (y in (h * 0.44f).toInt()..(h * 0.62f).toInt()) {
            for (dx in -2..2) pixels[y * w + barX + dx] = 0xFF14181F.toInt()
        }
        for (y in (h * 0.355f).toInt()..(h * 0.385f).toInt()) {
            for (dx in -4..4) pixels[y * w + barX + dx] = 0xFFF2F0EA.toInt()
        }
        for (y in (h * 0.665f).toInt()..(h * 0.695f).toInt()) {
            for (dx in -4..4) pixels[y * w + barX + dx] = 0xFFF2F0EA.toInt()
        }
        val mapRes = ScreenSectorDetector.detectFromPixels(pixels, w, h, SectorGroup.MAP)
        assertNotNull("Expected measured left inset from zoom bar", mapRes.measuredLeftInsetPct)
        assertEquals(0.035f, mapRes.measuredLeftInsetPct!!, 0.015f)
        val sliderPos = mapRes.detectedSectors[DefaultSectors.MAP_ZOOM_SLIDER]
        assertNotNull("Expected MAP_ZOOM_SLIDER detection", sliderPos)
        assertEquals(0.054f, sliderPos!!.first, 0.010f)
        assertEquals(0.525f, sliderPos.second, 0.020f)
        val sliderH = mapRes.detectedHeights[DefaultSectors.MAP_ZOOM_SLIDER]
        assertNotNull("Expected MAP_ZOOM_SLIDER height detection", sliderH)
        assertEquals(0.310f, sliderH!!, 0.025f)
    }

    @Test
    fun zoomThumbDetectorLocatesMovableDiamondIconAlongSliderTrack() {
        val fullW = 2340
        val fullH = 1080
        val slider = DefaultSectors.referenceSectors().first { it.id == DefaultSectors.MAP_ZOOM_SLIDER }
        val roiX = (fullW * (slider.cx - 0.036f)).toInt()
        val roiY = (fullH * (slider.cy - slider.h * 0.50f)).toInt()
        val roiW = (fullW * 0.072f).toInt()
        val roiH = (fullH * slider.h).toInt()

        fun renderWithThumbAt(thumbYPct: Float): IntArray {
            val px = IntArray(roiW * roiH) { 0xFF3E6254.toInt() } // green map background
            val trackLocalX = (fullW * slider.cx).roundToInt() - roiX
            // Dark vertical slider track
            for (ly in (roiH * 0.10f).toInt()..(roiH * 0.90f).toInt()) {
                for (dx in -3..3) {
                    val lx = trackLocalX + dx
                    if (lx in 0 until roiW) px[ly * roiW + lx] = 0xFF151920.toInt()
                }
            }
            // White diamond thumb at thumbYPct
            val thumbLocalY = (fullH * thumbYPct).roundToInt() - roiY
            val r = 13
            for (dy in -r..r) {
                val ly = thumbLocalY + dy
                if (ly !in 0 until roiH) continue
                val span = r - abs(dy)
                for (dx in -span..span) {
                    val lx = trackLocalX + dx
                    if (lx in 0 until roiW) px[ly * roiW + lx] = 0xFFF4F2EC.toInt()
                }
            }
            return px
        }

        // Thumb at bottom-ish 60% -> found & not yet at max
        val match60 = ScreenSectorDetector.findZoomThumbFromRoi(
            renderWithThumbAt(0.600f), roiX, roiY, roiW, roiH, fullW, fullH, slider,
        )
        assertNotNull("Expected thumb match at 60%", match60)
        assertEquals(0.054f, match60!!.xPct, 0.008f)
        assertEquals(0.600f, match60.yPct, 0.015f)
        assertFalse(match60.alreadyAtMax)

        // Thumb at middle 51% -> found at 51%
        val match51 = ScreenSectorDetector.findZoomThumbFromRoi(
            renderWithThumbAt(0.510f), roiX, roiY, roiW, roiH, fullW, fullH, slider,
        )
        assertNotNull("Expected thumb match at 51%", match51)
        assertEquals(0.510f, match51!!.yPct, 0.015f)
        assertFalse(match51.alreadyAtMax)

        // Thumb already near top 42% -> detected as alreadyAtMax
        val matchTop = ScreenSectorDetector.findZoomThumbFromRoi(
            renderWithThumbAt(0.425f), roiX, roiY, roiW, roiH, fullW, fullH, slider,
        )
        assertNotNull("Expected thumb match at top", matchTop)
        assertTrue("Top thumb should be marked alreadyAtMax", matchTop!!.alreadyAtMax)
    }

    @Test
    fun geteventTouchParserPicksTouchscreenMapsRotationAndCompilesMultiTouchWalk() {
        val sampleLp = """
            add device 1: /dev/input/event2
              name:     "sec_e-pen"
              events:
                ABS (0003): ABS_MT_POSITION_X : value 0, min 0, max 10800, fuzz 0, flat 0, resolution 0
                            ABS_MT_POSITION_Y : value 0, min 0, max 23400, fuzz 0, flat 0, resolution 0
              input props:
                INPUT_PROP_DIRECT
            add device 2: /dev/input/event4
              name:     "sec_touchscreen"
              events:
                ABS (0003): ABS_MT_POSITION_X : value 0, min 0, max 4095, fuzz 0, flat 0, resolution 0
                            ABS_MT_POSITION_Y : value 0, min 0, max 4095, fuzz 0, flat 0, resolution 0
              input props:
                INPUT_PROP_DIRECT
        """.trimIndent()

        val dev = RecordedTouchParser.pickBestTouchDevice(sampleLp)
        assertNotNull(dev)
        assertEquals("/dev/input/event4", dev!!.path)
        assertEquals(4095, dev.maxX)
        assertEquals(4095, dev.maxY)

        // Verify landscape ROTATION_90 mapping: top-right portrait (rawX=4095, rawY=0) -> top-left landscape (0.02, 0.02)
        val (lx, ly) = RecordedTouchParser.mapRawToScreenPercent(4095, 0, 0, 4095, 0, 4095, Surface.ROTATION_90)
        assertEquals(0.02f, lx, 0.005f)
        assertEquals(0.02f, ly, 0.005f)

        // Feed live MT Protocol B stream:
        // Slot 0: Joystick swipe up & hold for 2.5s (10.000s -> 12.620s)
        // Slot 1: Simultaneous Jump tap at 11.500s -> 11.560s (offset +1500ms)
        // Slot 0: Next simple tap at 13.420s -> 13.470s (pause 800ms)
        // Slot 0: Trailing tap on top-center Stop pill at 14.000s (must be ignored!)
        val asm = RecordedTouchParser.LiveTouchAssembler(
            minX = 0,
            maxX = 1000,
            minY = 0,
            maxY = 1000,
            rotationProvider = { Surface.ROTATION_0 },
        )
        val lines = listOf(
            // Walk start (150, 770) -> (150, 640) in 120ms, hold until 12.620s
            "[   10.000000] EV_ABS       ABS_MT_SLOT          00000000",
            "[   10.000000] EV_ABS       ABS_MT_TRACKING_ID   00000001",
            "[   10.000000] EV_ABS       ABS_MT_POSITION_X    00000096", // 150
            "[   10.000000] EV_ABS       ABS_MT_POSITION_Y    00000302", // 770
            "[   10.000000] EV_SYN       SYN_REPORT           00000000",
            "[   10.120000] EV_ABS       ABS_MT_POSITION_Y    00000280", // 640
            "[   10.120000] EV_SYN       SYN_REPORT           00000000",
            // Concurrent Jump tap on slot 1 at (895, 675)
            "[   11.500000] EV_ABS       ABS_MT_SLOT          00000001",
            "[   11.500000] EV_ABS       ABS_MT_TRACKING_ID   00000002",
            "[   11.500000] EV_ABS       ABS_MT_POSITION_X    0000037f", // 895
            "[   11.500000] EV_ABS       ABS_MT_POSITION_Y    000002a3", // 675
            "[   11.500000] EV_SYN       SYN_REPORT           00000000",
            "[   11.560000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[   11.560000] EV_SYN       SYN_REPORT           00000000",
            // Lift walk finger on slot 0 at 12.620s
            "[   12.620000] EV_ABS       ABS_MT_SLOT          00000000",
            "[   12.620000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[   12.620000] EV_SYN       SYN_REPORT           00000000",
            // Tap interact at (660, 515) after 800ms pause
            "[   13.420000] EV_ABS       ABS_MT_TRACKING_ID   00000003",
            "[   13.420000] EV_ABS       ABS_MT_POSITION_X    00000294", // 660
            "[   13.420000] EV_ABS       ABS_MT_POSITION_Y    00000203", // 515
            "[   13.420000] EV_SYN       SYN_REPORT           00000000",
            "[   13.470000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[   13.470000] EV_SYN       SYN_REPORT           00000000",
            // Trailing Stop-pill tap at top center (500, 50) -> must be stripped
            "[   14.000000] EV_ABS       ABS_MT_TRACKING_ID   00000004",
            "[   14.000000] EV_ABS       ABS_MT_POSITION_X    000001f4", // 500
            "[   14.000000] EV_ABS       ABS_MT_POSITION_Y    00000032", // 50
            "[   14.000000] EV_SYN       SYN_REPORT           00000000",
            "[   14.050000] EV_ABS       ABS_MT_TRACKING_ID   ffffffff",
            "[   14.050000] EV_SYN       SYN_REPORT           00000000",
        )
        lines.forEach { asm.feedLine(it) }

        val steps = asm.finishAndCompile(ignoreTopControlZone = true)
        assertEquals("Stop pill tap should be stripped leaving 2 steps", 2, steps.size)

        val walk = steps[0]
        assertEquals(StepType.SWIPE, walk.type)
        assertEquals(0.150f, walk.x1, 0.01f)
        assertEquals(0.770f, walk.y1, 0.01f)
        assertEquals(0.640f, walk.y2, 0.01f)
        assertEquals(120, walk.durationMs)
        assertEquals(2500, walk.holdEndMs)
        assertEquals(800, walk.delayAfterMs)
        assertEquals(1, walk.overlayTaps.size)
        assertEquals(1500, walk.overlayTaps.first().atMs)
        assertEquals(0.895f, walk.overlayTaps.first().x, 0.01f)

        val interact = steps[1]
        assertEquals(StepType.TAP, interact.type)
        assertEquals(0.660f, interact.x1, 0.01f)
        assertEquals(0.515f, interact.y1, 0.01f)
    }

    private fun drawInvertedChevron(
        pixels: IntArray,
        roiW: Int,
        roiH: Int,
        cx: Int,
        topY: Int,
        halfW: Int,
        height: Int,
        color: Int,
    ) {
        for (dy in 0 until height) {
            val y = topY + dy
            if (y !in 0 until roiH) continue
            val span = ((halfW * (height - dy)).toFloat() / height).roundToInt().coerceAtLeast(1)
            for (dx in -span..span) {
                val x = cx + dx
                if (x in 0 until roiW) {
                    pixels[y * roiW + x] = color
                }
            }
        }
    }

    private fun drawDimmedCircleButton(
        pixels: IntArray,
        roiW: Int,
        roiH: Int,
        cx: Int,
        cy: Int,
        r: Int,
    ) {
        val dimmedRing = 0xFF3E8BF5.toInt() // ~+34 luminance lift over blueBg (0x1A6BE0), NOT neutral white!
        val dimmedGlyph = 0xFF205CC2.toInt()
        for (dy in -r..r) {
            val y = cy + dy
            if (y !in 0 until roiH) continue
            for (dx in -r..r) {
                val x = cx + dx
                if (x !in 0 until roiW) continue
                if (hypot(dx.toDouble(), dy.toDouble()) <= r) {
                    val isGlyph = dx in -6..6 && (abs(dy) <= 1 || abs(dy) in 4..5)
                    pixels[y * roiW + x] = if (isGlyph) dimmedGlyph else dimmedRing
                }
            }
        }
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
                        dx in -5..5 && abs(dy) <= ((5 - dx) * 0.65).toInt()
                    } else {
                        dx in -6..6 && (abs(dy) <= 1 || abs(dy) in 4..5)
                    }
                    pixels[y * roiW + x] = if (isGlyph) darkGlyph else white
                }
            }
        }
    }
}
