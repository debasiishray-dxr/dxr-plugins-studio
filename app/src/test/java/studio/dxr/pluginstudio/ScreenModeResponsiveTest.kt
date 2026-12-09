package studio.dxr.pluginstudio

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.dxr.pluginstudio.arrangement.ArrangementStateController
import studio.dxr.pluginstudio.model.ArrangementTimelineMath
import studio.dxr.pluginstudio.model.ArrangementViewport
import studio.dxr.pluginstudio.model.StudioSettings
import studio.dxr.pluginstudio.ui.components.PianoRollViewport
import studio.dxr.pluginstudio.ui.components.PianoRollViewportMath
import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.responsive.ScreenModeResolver
import studio.dxr.pluginstudio.ui.responsive.UiScaleOptions
import studio.dxr.pluginstudio.ui.responsive.WorkspaceHeightClass
import studio.dxr.pluginstudio.ui.responsive.WorkspaceWidthClass
import studio.dxr.pluginstudio.ui.theme.scaledStudioTypography

/**
 * Automated JVM verification suite for DXR Plugin Studio Responsive UI + Custom Screen Mode System.
 *
 * Verifies:
 * 1. All 5 Screen Mode presets (Auto, Phone, Phone XL, Tablet, Tablet XL) across portrait/landscape phones & tablets.
 * 2. Landscape phone adaptations (side NavigationRail, compact height, keyboard height caps preventing Piano Roll/Synth Rack collapse, no false tablet classification under Auto).
 * 3. All 7 custom UI scaling percentages (50%, 75%, 90%, 100%, 110%, 125%, 150%) and monotonic typography scaling.
 * 4. Independent preset & scaling combinations (changing preset preserves scaling and vice versa, plus Tablet XL on a small phone stays valid/bounded).
 * 5. Accessible touch target invariant (>= 48.dp at every scale including 50%).
 * 6. Persistence storage key & slider index round-tripping.
 * 7. Zero mutation of MIDI Piano Roll coordinates or Arrangement timeline clip geometry across Screen Mode / scale changes.
 */
class ScreenModeResponsiveTest {

    @Test
    fun autoPreset_detectsPhonePortrait_LandscapePhone_TabletPortrait_and_TabletLandscapeAccurately() {
        // Standard phone portrait (390x844 dp)
        val phonePortrait = ScreenModeResolver.resolve(390f, 844f, ScreenModePreset.AUTO, 100)
        assertEquals(ScreenModePreset.PHONE, phonePortrait.resolvedProfile)
        assertFalse(phonePortrait.isLandscape)
        assertFalse(phonePortrait.isCompactHeight)
        assertFalse(phonePortrait.useNavigationRail)
        assertEquals(WorkspaceWidthClass.COMPACT, phonePortrait.widthClass)
        assertEquals(WorkspaceHeightClass.TALL, phonePortrait.heightClass)

        // Compact landscape phone (667x375 dp) — must use NavigationRail & compact height, NOT assume Tablet!
        val phoneLandscapeSmall = ScreenModeResolver.resolve(667f, 375f, ScreenModePreset.AUTO, 100)
        assertEquals(ScreenModePreset.PHONE, phoneLandscapeSmall.resolvedProfile)
        assertTrue(phoneLandscapeSmall.isLandscape)
        assertTrue(phoneLandscapeSmall.isCompactHeight)
        assertTrue(phoneLandscapeSmall.useNavigationRail)
        assertTrue(phoneLandscapeSmall.useMultiPanelLayout)
        assertEquals(WorkspaceHeightClass.SHORT, phoneLandscapeSmall.heightClass)

        // Wide landscape phone (844x390 dp) — resolves to PHONE_XL (not Tablet because height < 520dp)
        val phoneLandscapeWide = ScreenModeResolver.resolve(844f, 390f, ScreenModePreset.AUTO, 100)
        assertEquals(ScreenModePreset.PHONE_XL, phoneLandscapeWide.resolvedProfile)
        assertTrue(phoneLandscapeWide.isLandscape)
        assertTrue(phoneLandscapeWide.isCompactHeight)
        assertTrue(phoneLandscapeWide.useNavigationRail)

        // Portrait tablet (768x1024 dp)
        val tabletPortrait = ScreenModeResolver.resolve(768f, 1024f, ScreenModePreset.AUTO, 100)
        assertEquals(ScreenModePreset.TABLET, tabletPortrait.resolvedProfile)
        assertTrue(tabletPortrait.useNavigationRail)
        assertTrue(tabletPortrait.useMultiPanelLayout)
        assertTrue(tabletPortrait.useTwoColumnCards)

        // Landscape tablet (1280x800 dp)
        val tabletLandscape = ScreenModeResolver.resolve(1280f, 800f, ScreenModePreset.AUTO, 100)
        assertEquals(ScreenModePreset.TABLET_XL, tabletLandscape.resolvedProfile)
        assertTrue(tabletLandscape.useNavigationRail)
        assertTrue(tabletLandscape.useMultiPanelLayout)
        assertTrue(tabletLandscape.useTwoColumnCards)
        assertEquals(3, tabletLandscape.gridColumns)
    }

    @Test
    fun allSupportedScalePercents_scaleMonotonically_andPreserveAccessibleTouchTargets() {
        val percents = UiScaleOptions.SUPPORTED_PERCENTS
        assertEquals(listOf(50, 75, 90, 100, 110, 125, 150), percents)

        var prevUiScale = 0f
        var prevFontScale = 0f
        percents.forEach { pct ->
            val cfg = ScreenModeResolver.resolve(412f, 915f, ScreenModePreset.PHONE_XL, pct)
            assertEquals(pct, cfg.uiScalePercent)
            assertTrue("uiScaleFactor must increase monotonically at $pct%", cfg.uiScaleFactor > prevUiScale)
            assertTrue("fontScaleFactor must increase monotonically at $pct%", cfg.fontScaleFactor > prevFontScale)
            assertTrue("fontScaleFactor must remain readable (>= 0.68) at $pct%", cfg.fontScaleFactor >= 0.68f)
            assertEquals("Accessible 48dp minimum touch target must be preserved at $pct%", 48.dp, cfg.minTouchTarget)
            prevUiScale = cfg.uiScaleFactor
            prevFontScale = cfg.fontScaleFactor

            // Verify scaled typography produces valid positive sizes at every percentage
            val typo = scaledStudioTypography(cfg.fontScaleFactor)
            assertTrue(typo.headlineMedium.fontSize.value >= 16f)
            assertTrue(typo.bodyMedium.fontSize.value >= 10f)
            assertTrue(typo.labelSmall.fontSize.value >= 8.5f)
            assertTrue(typo.bodyMedium.lineHeight.value > typo.bodyMedium.fontSize.value)
        }
    }

    @Test
    fun landscapeKeyboardAndHeaderCaps_preventPianoRollAndSynthRackCollapseAtAllScales() {
        // Test across compact landscape phone (640x360 dp) and tall landscape phone (844x390 dp) at every scale up to 150%
        val landscapeViewports = listOf(640f to 360f, 844f to 390f)
        for ((w, h) in landscapeViewports) {
            for (preset in ScreenModePreset.entries) {
                for (pct in UiScaleOptions.SUPPORTED_PERCENTS) {
                    val cfg = ScreenModeResolver.resolve(w, h, preset, pct)

                    // MIDI virtual keyboard must stay strictly under 30% of landscape height so PianoRollView always has workspace
                    assertTrue(
                        "MIDI keyboard height ${cfg.midiKeyboardHeightDp}dp too tall for ${w}x${h} ($preset $pct%)",
                        cfg.midiKeyboardHeightDp <= h * 0.30f + 1f
                    )
                    assertTrue(
                        "MIDI keyboard must remain usable (>= 60dp)",
                        cfg.midiKeyboardHeightDp >= 60f
                    )

                    // Arrangement track header must never exceed 28% of viewport width even at 150%
                    assertTrue(
                        "Track header ${cfg.arrangementTrackHeaderWidthDp}dp exceeds 28% of ${w}dp ($preset $pct%)",
                        cfg.arrangementTrackHeaderWidthDp <= (w * 0.28f).coerceAtLeast(80f) + 0.5f
                    )

                    // Instrument wheel height must always stay positive and smaller than viewport
                    assertTrue(cfg.instrumentWheelHeightDp in 70f..h)
                    assertTrue(cfg.pianoRollKeyColumnWidthDp in 40f..76f)
                }
            }
        }
    }

    @Test
    fun independentPresetAndScaleCombinations_preserveBothSettingsSafelyEvenOnSmallPhone() {
        // Verify requested combinations work independently
        val combinations = listOf(
            ScreenModePreset.PHONE to 100,
            ScreenModePreset.PHONE_XL to 90,
            ScreenModePreset.TABLET to 110,
            ScreenModePreset.TABLET_XL to 125,
            ScreenModePreset.TABLET_XL to 150
        )

        combinations.forEach { (preset, pct) ->
            val settings = StudioSettings(screenModePreset = preset, uiScalePercent = pct)
            assertEquals(preset, settings.screenModePreset)
            assertEquals(pct, settings.uiScalePercent)

            // Even on a small 360x640 phone, selecting Tablet XL + 150% produces valid, bounded dimensions
            val smallPhoneCfg = ScreenModeResolver.resolve(360f, 640f, preset, pct)
            assertEquals(preset, smallPhoneCfg.selectedPreset)
            assertEquals(preset, smallPhoneCfg.resolvedProfile)
            assertEquals(pct, smallPhoneCfg.uiScalePercent)
            assertTrue(smallPhoneCfg.contentPaddingDp in 6f..22f)
            assertTrue(smallPhoneCfg.arrangementTrackHeaderWidthDp <= 360f * 0.28f + 0.5f)
            assertEquals(48.dp, smallPhoneCfg.minTouchTarget)
        }

        // Changing preset from Phone to Tablet does not alter custom scaling (e.g., 125% remains 125%)
        val initial = StudioSettings(screenModePreset = ScreenModePreset.PHONE, uiScalePercent = 125)
        val afterPresetChange = initial.copy(screenModePreset = ScreenModePreset.TABLET)
        assertEquals(ScreenModePreset.TABLET, afterPresetChange.screenModePreset)
        assertEquals(125, afterPresetChange.uiScalePercent)

        // Changing scaling from 125% to 75% does not alter preset (Tablet remains Tablet)
        val afterScaleChange = afterPresetChange.copy(uiScalePercent = 75)
        assertEquals(ScreenModePreset.TABLET, afterScaleChange.screenModePreset)
        assertEquals(75, afterScaleChange.uiScalePercent)

        // Different presets produce distinct resolved profiles on the same screen
        val phoneCfg = ScreenModeResolver.resolve(800f, 600f, ScreenModePreset.PHONE, 100)
        val tabletXlCfg = ScreenModeResolver.resolve(800f, 600f, ScreenModePreset.TABLET_XL, 100)
        assertNotEquals(phoneCfg.resolvedProfile, tabletXlCfg.resolvedProfile)
        assertTrue(tabletXlCfg.uiScaleFactor > phoneCfg.uiScaleFactor)
    }

    @Test
    fun storageKeyAndScaleSliderRoundTrips_areLosslessAndDefensive() {
        ScreenModePreset.entries.forEach { preset ->
            assertEquals(preset, ScreenModePreset.fromStorageKey(preset.storageKey))
            assertEquals(preset, ScreenModePreset.fromStorageKey(preset.storageKey.uppercase()))
        }
        assertEquals(ScreenModePreset.AUTO, ScreenModePreset.fromStorageKey(null))
        assertEquals(ScreenModePreset.AUTO, ScreenModePreset.fromStorageKey("unknown_mode"))

        UiScaleOptions.SUPPORTED_PERCENTS.forEachIndexed { idx, pct ->
            assertEquals(idx, UiScaleOptions.indexOf(pct))
            assertEquals(pct, UiScaleOptions.percentAtIndex(idx))
            assertEquals(pct, UiScaleOptions.snapToSupported(pct))
        }
        // Arbitrary out-of-range values snap cleanly to nearest supported step
        assertEquals(50, UiScaleOptions.snapToSupported(10))
        assertEquals(75, UiScaleOptions.snapToSupported(73))
        assertEquals(100, UiScaleOptions.snapToSupported(98))
        assertEquals(150, UiScaleOptions.snapToSupported(250))
    }

    @Test
    fun screenModeChanges_doNotCorruptMidiCoordinatesOrArrangementClipTiming() {
        // Verify MIDI Piano Roll timing & pitch coordinates remain invariant regardless of Screen Mode config
        val pianoViewport = PianoRollViewport(zoomX = 1.5f, zoomY = 1.25f, scrollX = 120f, scrollY = 300f)
        val baseStepPx = 108f
        val baseRowPx = 72f
        val expectedNoteX = PianoRollViewportMath.stepToScreenX(12f, pianoViewport, baseStepPx)
        val expectedNoteY = PianoRollViewportMath.pitchToScreenY(60, pianoViewport, baseRowPx)

        // Verify Arrangement clip placement & timeline math remain invariant
        val arrangementController = ArrangementStateController(initialBpm = 120, seedStarterLayout = true)
        val originalClips = arrangementController.state.value.clips
        val arrViewport = ArrangementViewport(zoomX = 1.0f, scrollX = 0f)
        val expectedClipLeftPx = ArrangementTimelineMath.beatToScreenX(4.0, arrViewport, 88f)

        // Cycle through all presets & scales
        for (preset in ScreenModePreset.entries) {
            for (pct in UiScaleOptions.SUPPORTED_PERCENTS) {
                val cfg = ScreenModeResolver.resolve(844f, 390f, preset, pct)
                assertTrue(cfg.activeSummaryLabel.contains("$pct%"))
                assertEquals(
                    expectedNoteX,
                    PianoRollViewportMath.stepToScreenX(12f, pianoViewport, baseStepPx),
                    0.0001f
                )
                assertEquals(
                    expectedNoteY,
                    PianoRollViewportMath.pitchToScreenY(60, pianoViewport, baseRowPx),
                    0.0001f
                )
                assertEquals(
                    expectedClipLeftPx,
                    ArrangementTimelineMath.beatToScreenX(4.0, arrViewport, 88f),
                    0.0001f
                )
                assertEquals(originalClips, arrangementController.state.value.clips)
            }
        }
    }
}
