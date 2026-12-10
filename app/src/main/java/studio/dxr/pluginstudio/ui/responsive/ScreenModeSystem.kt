package studio.dxr.pluginstudio.ui.responsive

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * User-configurable workspace layout profiles for DXR Plugin Studio.
 *
 * These are internal Compose workspace layout presets — they never alter Android's
 * physical display resolution or system-wide accessibility/font settings.
 */
enum class ScreenModePreset(
    val storageKey: String,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    AUTO(
        storageKey = "auto",
        label = "Auto",
        shortLabel = "Auto",
        description = "Adapts automatically to available screen dimensions"
    ),
    PHONE(
        storageKey = "phone",
        label = "Phone",
        shortLabel = "Phone",
        description = "Compact single-column mobile DAW layout"
    ),
    PHONE_XL(
        storageKey = "phone_xl",
        label = "Phone XL",
        shortLabel = "Phone XL",
        description = "Larger phone layout with comfortable control spacing"
    ),
    TABLET(
        storageKey = "tablet",
        label = "Tablet",
        shortLabel = "Tablet",
        description = "Expanded multi-panel workspace with side navigation"
    ),
    TABLET_XL(
        storageKey = "tablet_xl",
        label = "Tablet XL",
        shortLabel = "Tablet XL",
        description = "Maximum expanded DAW workspace with extra visible panels"
    );

    companion object {
        fun fromStorageKey(key: String?): ScreenModePreset {
            return entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: AUTO
        }
    }
}

/**
 * Fine-grained user-selectable UI density scaling levels (independent of [ScreenModePreset]).
 *
 * Covers compact through expanded densities:
 * 50% (Ultra Compact), 60% (Very Compact), 75% (Compact), 85% (Small),
 * 90% (Slightly Small), 100% (Default), 110% (Large), 125% (Extra Large), 150% (Maximum).
 */
object UiScaleOptions {
    val SUPPORTED_PERCENTS: List<Int> = listOf(50, 60, 75, 85, 90, 100, 110, 125, 150)
    const val DEFAULT_PERCENT: Int = 100

    fun labelFor(percent: Int): String = when (snapToSupported(percent)) {
        50 -> "Ultra Compact"
        60 -> "Very Compact"
        75 -> "Compact"
        85 -> "Small"
        90 -> "Slightly Small"
        100 -> "Default"
        110 -> "Large"
        125 -> "Extra Large"
        150 -> "Maximum"
        else -> "Default"
    }

    fun formattedWithLabel(percent: Int): String {
        val snapped = snapToSupported(percent)
        return "$snapped% · ${labelFor(snapped)}"
    }

    fun snapToSupported(rawPercent: Int): Int {
        return SUPPORTED_PERCENTS.minByOrNull { abs(it - rawPercent) } ?: DEFAULT_PERCENT
    }

    fun indexOf(percent: Int): Int {
        val snapped = snapToSupported(percent)
        return SUPPORTED_PERCENTS.indexOf(snapped).coerceAtLeast(0)
    }

    fun percentAtIndex(index: Int): Int {
        val clamped = index.coerceIn(0, SUPPORTED_PERCENTS.lastIndex)
        return SUPPORTED_PERCENTS[clamped]
    }
}

enum class WorkspaceWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED
}

enum class WorkspaceHeightClass {
    SHORT,
    MEDIUM,
    TALL
}

/**
 * Centralized, immutable responsive layout & fine-grained UI density specification provided via
 * [LocalStudioScreenConfig].
 *
 * Applies semantic density scaling to typography, toolbars, buttons, icons, panels, track headers,
 * piano-roll cell projection, mixer knobs, and dialogs — never via global `graphicsLayer` scaling,
 * and never mutating MIDI timing, audio clip coordinates, or playback calculations.
 *
 * Primary interactive touch targets preserve accessible ~48.dp bounds via [minTouchTarget] while
 * allowing smaller visual chrome in compact densities and landscape mode.
 */
@Immutable
data class StudioScreenConfig(
    val selectedPreset: ScreenModePreset = ScreenModePreset.AUTO,
    val resolvedProfile: ScreenModePreset = ScreenModePreset.PHONE,
    val uiScalePercent: Int = UiScaleOptions.DEFAULT_PERCENT,
    val availableWidthDp: Float = 412f,
    val availableHeightDp: Float = 915f,
    val isLandscape: Boolean = false,
    val widthClass: WorkspaceWidthClass = WorkspaceWidthClass.COMPACT,
    val heightClass: WorkspaceHeightClass = WorkspaceHeightClass.TALL,
    val useNavigationRail: Boolean = false,
    val useMultiPanelLayout: Boolean = false,
    val useTwoColumnCards: Boolean = false,
    val gridColumns: Int = 1,
    val uiScaleFactor: Float = 1f,
    val fontScaleFactor: Float = 1f,
    val landscapeDensityFactor: Float = 1f,
    // Layout & container spacing
    val contentPaddingDp: Float = 12f,
    val panelPaddingDp: Float = 12f,
    val panelSpacingDp: Float = 10f,
    val controlSpacingDp: Float = 6f,
    // Toolbars, navigation & icons
    val navRailWidthDp: Float = 64f,
    val toolbarHorizontalPaddingDp: Float = 8f,
    val toolbarVerticalPaddingDp: Float = 4f,
    val chipHorizontalPaddingDp: Float = 7f,
    val chipVerticalPaddingDp: Float = 4f,
    val iconSizeDp: Float = 18f,
    val smallIconSizeDp: Float = 14f,
    // MIDI Piano Roll visual projection & chrome (never mutates MIDI step/pitch data)
    val pianoRollKeyColumnWidthDp: Float = 48f,
    val pianoRollRulerHeightDp: Float = 22f,
    val pianoRollBaseStepWidthDp: Float = 36f,
    val pianoRollBaseRowHeightDp: Float = 24f,
    // Audio Arrangement visual sizing (never mutates clip startBeat/durationBeats/audio)
    val arrangementTrackHeaderWidthDp: Float = 104f,
    val arrangementTrackHeightDp: Float = 66f,
    val arrangementTrackSpacingDp: Float = 5f,
    val arrangementRulerHeightDp: Float = 30f,
    val arrangementClipHeaderHeightDp: Float = 20f,
    // Virtual keyboards & Mixer visual sizing
    val midiKeyboardHeightDp: Float = 96f,
    val instrumentKeyboardHeightDp: Float = 148f,
    val instrumentWheelHeightDp: Float = 118f,
    val mixerMasterKnobSizeDp: Float = 52f,
    val mixerCompactKnobSizeDp: Float = 44f,
    val mixerEqCanvasHeightDp: Float = 88f
) {
    val isCompactHeight: Boolean
        get() = heightClass == WorkspaceHeightClass.SHORT

    val isCompactDensity: Boolean
        get() = uiScalePercent <= 90

    val isUltraCompactDensity: Boolean
        get() = uiScalePercent <= 60

    val isExpandedWorkspace: Boolean
        get() = resolvedProfile == ScreenModePreset.TABLET || resolvedProfile == ScreenModePreset.TABLET_XL

    val isMaximumWorkspace: Boolean
        get() = resolvedProfile == ScreenModePreset.TABLET_XL

    val scaleLabel: String
        get() = UiScaleOptions.labelFor(uiScalePercent)

    /** Primary accessible interactive touch target (~48.dp) preserved across all density levels. */
    val minTouchTarget: Dp
        get() = 48.dp

    /** Compact toolbar touch height keeping controls easy to tap while saving vertical room in landscape. */
    val toolbarTouchTarget: Dp
        get() = if (isCompactHeight && uiScalePercent <= 75) 40.dp else 44.dp

    val contentPadding: Dp
        get() = contentPaddingDp.dp

    val panelPadding: Dp
        get() = panelPaddingDp.dp

    val panelSpacing: Dp
        get() = panelSpacingDp.dp

    val controlSpacing: Dp
        get() = controlSpacingDp.dp

    val navRailWidth: Dp
        get() = navRailWidthDp.dp

    val toolbarHorizontalPadding: Dp
        get() = toolbarHorizontalPaddingDp.dp

    val toolbarVerticalPadding: Dp
        get() = toolbarVerticalPaddingDp.dp

    val chipHorizontalPadding: Dp
        get() = chipHorizontalPaddingDp.dp

    val chipVerticalPadding: Dp
        get() = chipVerticalPaddingDp.dp

    val iconSize: Dp
        get() = iconSizeDp.dp

    val smallIconSize: Dp
        get() = smallIconSizeDp.dp

    val pianoRollKeyColumnWidth: Dp
        get() = pianoRollKeyColumnWidthDp.dp

    val pianoRollRulerHeight: Dp
        get() = pianoRollRulerHeightDp.dp

    val arrangementTrackHeaderWidth: Dp
        get() = arrangementTrackHeaderWidthDp.dp

    val arrangementTrackHeight: Dp
        get() = arrangementTrackHeightDp.dp

    val arrangementTrackSpacing: Dp
        get() = arrangementTrackSpacingDp.dp

    val arrangementRulerHeight: Dp
        get() = arrangementRulerHeightDp.dp

    val arrangementClipHeaderHeight: Dp
        get() = arrangementClipHeaderHeightDp.dp

    val midiKeyboardHeight: Dp
        get() = midiKeyboardHeightDp.dp

    val instrumentKeyboardHeight: Dp
        get() = instrumentKeyboardHeightDp.dp

    val instrumentWheelHeight: Dp
        get() = instrumentWheelHeightDp.dp

    val mixerMasterKnobSize: Dp
        get() = mixerMasterKnobSizeDp.dp

    val mixerCompactKnobSize: Dp
        get() = mixerCompactKnobSizeDp.dp

    val mixerEqCanvasHeight: Dp
        get() = mixerEqCanvasHeightDp.dp

    val activeSummaryLabel: String
        get() = if (selectedPreset == ScreenModePreset.AUTO) {
            "Auto (${resolvedProfile.shortLabel}) · ${UiScaleOptions.formattedWithLabel(uiScalePercent)}"
        } else {
            "${selectedPreset.shortLabel} · ${UiScaleOptions.formattedWithLabel(uiScalePercent)}"
        }

    val compactBadgeLabel: String
        get() = if (selectedPreset == ScreenModePreset.AUTO) {
            "AUTO $uiScalePercent%"
        } else {
            "${selectedPreset.shortLabel.uppercase()} $uiScalePercent%"
        }

    fun scaledDp(baseDp: Float, minDp: Float = 2f, maxDp: Float = Float.MAX_VALUE): Dp {
        return (baseDp * uiScaleFactor * landscapeDensityFactor).coerceIn(minDp, maxDp).dp
    }

    companion object {
        val DEFAULT = StudioScreenConfig()
    }
}

/**
 * Pure, JVM-testable responsive layout & UI density resolver combining physical available viewport
 * dimensions (`availableWidthDp`, `availableHeightDp`), [ScreenModePreset], and independent
 * fine-grained `uiScalePercent` (50%–150%).
 *
 * Preserves existing portrait/landscape orientation detection & NavigationRail behavior while
 * tightening visual chrome, padding, icons, headers, piano-roll grid density, and mixer controls
 * especially at compact percentages (50%–90%) and in landscape mode.
 */
object ScreenModeResolver {

    fun resolve(
        availableWidthDp: Float,
        availableHeightDp: Float,
        selectedPreset: ScreenModePreset,
        uiScalePercent: Int
    ): StudioScreenConfig {
        val safeW = availableWidthDp.coerceAtLeast(240f)
        val safeH = availableHeightDp.coerceAtLeast(240f)
        val isLandscape = safeW > safeH
        val snappedPercent = UiScaleOptions.snapToSupported(uiScalePercent)

        val heightClass = when {
            safeH < 480f -> WorkspaceHeightClass.SHORT
            safeH < 720f -> WorkspaceHeightClass.MEDIUM
            else -> WorkspaceHeightClass.TALL
        }

        // Preserve existing orientation & device profile detection
        val autoProfile = when {
            safeW >= 1020f && safeH >= 640f -> ScreenModePreset.TABLET_XL
            safeW >= 800f && safeH >= 520f -> ScreenModePreset.TABLET
            safeW >= 600f && !isLandscape -> ScreenModePreset.TABLET
            safeW >= 430f && !isLandscape -> ScreenModePreset.PHONE_XL
            isLandscape && safeW >= 780f -> ScreenModePreset.PHONE_XL
            else -> ScreenModePreset.PHONE
        }

        val resolvedProfile = if (selectedPreset == ScreenModePreset.AUTO) {
            autoProfile
        } else {
            selectedPreset
        }

        val widthClass = when (resolvedProfile) {
            ScreenModePreset.PHONE -> if (safeW >= 600f) WorkspaceWidthClass.MEDIUM else WorkspaceWidthClass.COMPACT
            ScreenModePreset.PHONE_XL -> if (safeW >= 540f) WorkspaceWidthClass.MEDIUM else WorkspaceWidthClass.COMPACT
            ScreenModePreset.TABLET -> WorkspaceWidthClass.EXPANDED
            ScreenModePreset.TABLET_XL -> WorkspaceWidthClass.EXPANDED
            ScreenModePreset.AUTO -> WorkspaceWidthClass.COMPACT
        }

        // Preserve existing NavigationRail & multi-panel rules
        val useNavigationRail = (isLandscape && safeW >= 520f) ||
            ((resolvedProfile == ScreenModePreset.TABLET || resolvedProfile == ScreenModePreset.TABLET_XL) && safeW >= 460f)

        val useMultiPanelLayout = when (resolvedProfile) {
            ScreenModePreset.TABLET_XL -> safeW >= 520f
            ScreenModePreset.TABLET -> safeW >= 540f
            ScreenModePreset.PHONE_XL -> isLandscape && safeW >= 620f
            ScreenModePreset.PHONE -> isLandscape && safeW >= 600f
            ScreenModePreset.AUTO -> safeW >= 720f
        }

        val useTwoColumnCards = when (resolvedProfile) {
            ScreenModePreset.TABLET_XL -> safeW >= 520f
            ScreenModePreset.TABLET -> safeW >= 560f
            ScreenModePreset.PHONE_XL -> safeW >= 640f
            ScreenModePreset.PHONE -> safeW >= 700f
            ScreenModePreset.AUTO -> safeW >= 640f
        }

        val gridColumns = when {
            resolvedProfile == ScreenModePreset.TABLET_XL && safeW >= 960f -> 3
            useTwoColumnCards -> 2
            else -> 1
        }

        val presetDensity = when (resolvedProfile) {
            ScreenModePreset.PHONE -> 0.94f
            ScreenModePreset.PHONE_XL -> 1.00f
            ScreenModePreset.TABLET -> 1.05f
            ScreenModePreset.TABLET_XL -> 1.10f
            ScreenModePreset.AUTO -> 1.00f
        }

        // Direct fine-grained UI scale curve across all 9 levels (50%..150%)
        val customUiScale = when (snappedPercent) {
            50 -> 0.56f
            60 -> 0.64f
            75 -> 0.76f
            85 -> 0.85f
            90 -> 0.91f
            100 -> 1.00f
            110 -> 1.10f
            125 -> 1.24f
            150 -> 1.44f
            else -> (snappedPercent / 100f).coerceIn(0.56f, 1.44f)
        }
        val uiScaleFactor = (customUiScale * presetDensity).coerceIn(0.52f, 1.54f)

        // Landscape-specific compact compression factor so landscape mode exposes maximum DAW workspace
        val isShort = heightClass == WorkspaceHeightClass.SHORT
        val landscapeDensityFactor = when {
            isLandscape && isShort -> 0.84f
            isLandscape -> 0.92f
            else -> 1.00f
        }
        val effectiveDensity = (uiScaleFactor * landscapeDensityFactor).coerceIn(0.46f, 1.50f)

        // Fine-grained font scale curve: genuinely compact at 50%–90% while staying crisp & readable
        val baseFontScale = when (snappedPercent) {
            50 -> 0.64f
            60 -> 0.71f
            75 -> 0.80f
            85 -> 0.88f
            90 -> 0.93f
            100 -> 1.00f
            110 -> 1.09f
            125 -> 1.21f
            150 -> 1.38f
            else -> (snappedPercent / 100f).coerceIn(0.64f, 1.38f)
        }
        val presetFontBias = when (resolvedProfile) {
            ScreenModePreset.PHONE -> 0.97f
            ScreenModePreset.PHONE_XL -> 1.00f
            ScreenModePreset.TABLET -> 1.02f
            ScreenModePreset.TABLET_XL -> 1.05f
            ScreenModePreset.AUTO -> 1.00f
        }
        val landscapeFontBias = if (isLandscape && isShort) 0.94f else 1.00f
        val fontScaleFactor = (baseFontScale * presetFontBias * landscapeFontBias).coerceIn(0.60f, 1.44f)

        // Container, panel & toolbar spacing (significantly tighter in compact & landscape modes)
        val contentPaddingDp = ((if (isShort) 6f else 12f) * effectiveDensity).coerceIn(4f, 20f)
        val panelPaddingDp = ((if (isShort) 8f else 13f) * effectiveDensity).coerceIn(5f, 20f)
        val panelSpacingDp = ((if (isShort) 6f else 11f) * effectiveDensity).coerceIn(4f, 18f)
        val controlSpacingDp = ((if (isShort) 4f else 6f) * effectiveDensity).coerceIn(3f, 12f)

        val navRailWidthDp = ((if (isShort) 56f else 68f) * uiScaleFactor).coerceIn(50f, 84f)
        val toolbarHorizontalPaddingDp = ((if (isShort) 6f else 8f) * effectiveDensity).coerceIn(4f, 14f)
        val toolbarVerticalPaddingDp = ((if (isShort) 2.5f else 5f) * effectiveDensity).coerceIn(1.5f, 9f)
        val chipHorizontalPaddingDp = (7f * effectiveDensity).coerceIn(4f, 13f)
        val chipVerticalPaddingDp = ((if (isShort) 3f else 5f) * effectiveDensity).coerceIn(2f, 9f)

        val iconSizeDp = (18f * effectiveDensity).coerceIn(13f, 24f)
        val smallIconSizeDp = (14f * effectiveDensity).coerceIn(11f, 20f)

        // Piano Roll visual projection & chrome — more visible notes & beat steps in compact/landscape!
        val pianoRollKeyColumnWidthDp = (48f * effectiveDensity).coerceIn(34f, 72f)
        val pianoRollRulerHeightDp = ((if (isShort) 18f else 22f) * effectiveDensity).coerceIn(15f, 30f)
        val pianoRollBaseStepWidthDp = ((if (isLandscape) 30f else 36f) * uiScaleFactor).coerceIn(20f, 48f)
        val pianoRollBaseRowHeightDp = ((if (isShort) 19f else 24f) * uiScaleFactor).coerceIn(13f, 34f)

        // Audio Arrangement visual sizing — narrower track headers & shorter lanes reveal more tracks/clips
        val rawTrackHeaderW = (104f * effectiveDensity).coerceIn(68f, 148f)
        val arrangementTrackHeaderWidthDp = rawTrackHeaderW.coerceAtMost((safeW * 0.28f).coerceAtLeast(68f))
        val arrangementTrackHeightDp = ((if (isShort) 54f else 68f) * effectiveDensity).coerceIn(40f, 102f)
        val arrangementTrackSpacingDp = (5f * effectiveDensity).coerceIn(2.5f, 9f)
        val arrangementRulerHeightDp = ((if (isShort) 26f else 32f) * effectiveDensity).coerceIn(22f, 40f)
        val arrangementClipHeaderHeightDp = ((if (isShort) 17f else 21f) * effectiveDensity).coerceIn(14f, 27f)

        // Dynamically cap keyboard heights relative to availableHeightDp so Piano Roll & Synth Rack
        // NEVER collapse or disappear in landscape or at 150% scaling
        val desiredMidiKbH = (96f * effectiveDensity).coerceIn(54f, 140f)
        val maxMidiKbH = if (isShort) (safeH * 0.26f).coerceIn(54f, 84f) else (safeH * 0.23f).coerceIn(72f, 146f)
        val midiKeyboardHeightDp = desiredMidiKbH.coerceAtMost(maxMidiKbH)

        val desiredInstKbH = (146f * effectiveDensity).coerceIn(82f, 198f)
        val maxInstKbH = if (isShort && useMultiPanelLayout) {
            (safeH * 0.46f).coerceIn(92f, 168f)
        } else if (isShort) {
            (safeH * 0.28f).coerceIn(74f, 110f)
        } else {
            (safeH * 0.26f).coerceIn(104f, 198f)
        }
        val instrumentKeyboardHeightDp = desiredInstKbH.coerceAtMost(maxInstKbH)
        val instrumentWheelHeightDp = (instrumentKeyboardHeightDp * 0.78f).coerceIn(68f, 152f)

        // Mixer visual sizing
        val mixerMasterKnobSizeDp = (52f * effectiveDensity).coerceIn(34f, 68f)
        val mixerCompactKnobSizeDp = (44f * effectiveDensity).coerceIn(30f, 58f)
        val mixerEqCanvasHeightDp = ((if (isShort) 66f else 90f) * effectiveDensity).coerceIn(50f, 120f)

        return StudioScreenConfig(
            selectedPreset = selectedPreset,
            resolvedProfile = resolvedProfile,
            uiScalePercent = snappedPercent,
            availableWidthDp = safeW,
            availableHeightDp = safeH,
            isLandscape = isLandscape,
            widthClass = widthClass,
            heightClass = heightClass,
            useNavigationRail = useNavigationRail,
            useMultiPanelLayout = useMultiPanelLayout,
            useTwoColumnCards = useTwoColumnCards,
            gridColumns = gridColumns,
            uiScaleFactor = uiScaleFactor,
            fontScaleFactor = fontScaleFactor,
            landscapeDensityFactor = landscapeDensityFactor,
            contentPaddingDp = contentPaddingDp,
            panelPaddingDp = panelPaddingDp,
            panelSpacingDp = panelSpacingDp,
            controlSpacingDp = controlSpacingDp,
            navRailWidthDp = navRailWidthDp,
            toolbarHorizontalPaddingDp = toolbarHorizontalPaddingDp,
            toolbarVerticalPaddingDp = toolbarVerticalPaddingDp,
            chipHorizontalPaddingDp = chipHorizontalPaddingDp,
            chipVerticalPaddingDp = chipVerticalPaddingDp,
            iconSizeDp = iconSizeDp,
            smallIconSizeDp = smallIconSizeDp,
            pianoRollKeyColumnWidthDp = pianoRollKeyColumnWidthDp,
            pianoRollRulerHeightDp = pianoRollRulerHeightDp,
            pianoRollBaseStepWidthDp = pianoRollBaseStepWidthDp,
            pianoRollBaseRowHeightDp = pianoRollBaseRowHeightDp,
            arrangementTrackHeaderWidthDp = arrangementTrackHeaderWidthDp,
            arrangementTrackHeightDp = arrangementTrackHeightDp,
            arrangementTrackSpacingDp = arrangementTrackSpacingDp,
            arrangementRulerHeightDp = arrangementRulerHeightDp,
            arrangementClipHeaderHeightDp = arrangementClipHeaderHeightDp,
            midiKeyboardHeightDp = midiKeyboardHeightDp,
            instrumentKeyboardHeightDp = instrumentKeyboardHeightDp,
            instrumentWheelHeightDp = instrumentWheelHeightDp,
            mixerMasterKnobSizeDp = mixerMasterKnobSizeDp,
            mixerCompactKnobSizeDp = mixerCompactKnobSizeDp,
            mixerEqCanvasHeightDp = mixerEqCanvasHeightDp
        )
    }
}

val LocalStudioScreenConfig = staticCompositionLocalOf { StudioScreenConfig.DEFAULT }
