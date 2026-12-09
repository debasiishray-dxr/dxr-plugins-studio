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
 * Supported custom UI scaling percentages (independent of [ScreenModePreset]).
 */
object UiScaleOptions {
    val SUPPORTED_PERCENTS: List<Int> = listOf(50, 75, 90, 100, 110, 125, 150)
    const val DEFAULT_PERCENT: Int = 100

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
 * Centralized, immutable responsive layout & UI scaling specification provided via
 * [LocalStudioScreenConfig].
 *
 * Scaling is applied semantically to padding, spacing, chrome dimensions, and typography
 * (never via global `graphicsLayer` scaling), while always preserving minimum accessible
 * interactive touch targets (`>= 48.dp`) even when scaled down to 50%.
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
    val contentPaddingDp: Float = 14f,
    val panelSpacingDp: Float = 12f,
    val pianoRollKeyColumnWidthDp: Float = 52f,
    val pianoRollRulerHeightDp: Float = 24f,
    val arrangementTrackHeaderWidthDp: Float = 112f,
    val arrangementTrackHeightDp: Float = 72f,
    val midiKeyboardHeightDp: Float = 104f,
    val instrumentKeyboardHeightDp: Float = 156f,
    val instrumentWheelHeightDp: Float = 126f
) {
    val isCompactHeight: Boolean
        get() = heightClass == WorkspaceHeightClass.SHORT

    val isExpandedWorkspace: Boolean
        get() = resolvedProfile == ScreenModePreset.TABLET || resolvedProfile == ScreenModePreset.TABLET_XL

    val isMaximumWorkspace: Boolean
        get() = resolvedProfile == ScreenModePreset.TABLET_XL

    /** Minimum accessible interactive touch target is preserved at 48.dp across all scale levels. */
    val minTouchTarget: Dp
        get() = 48.dp

    val contentPadding: Dp
        get() = contentPaddingDp.dp

    val panelSpacing: Dp
        get() = panelSpacingDp.dp

    val pianoRollKeyColumnWidth: Dp
        get() = pianoRollKeyColumnWidthDp.dp

    val pianoRollRulerHeight: Dp
        get() = pianoRollRulerHeightDp.dp

    val arrangementTrackHeaderWidth: Dp
        get() = arrangementTrackHeaderWidthDp.dp

    val arrangementTrackHeight: Dp
        get() = arrangementTrackHeightDp.dp

    val midiKeyboardHeight: Dp
        get() = midiKeyboardHeightDp.dp

    val instrumentKeyboardHeight: Dp
        get() = instrumentKeyboardHeightDp.dp

    val instrumentWheelHeight: Dp
        get() = instrumentWheelHeightDp.dp

    val activeSummaryLabel: String
        get() = if (selectedPreset == ScreenModePreset.AUTO) {
            "Auto (${resolvedProfile.shortLabel}) · $uiScalePercent%"
        } else {
            "${selectedPreset.shortLabel} · $uiScalePercent%"
        }

    val compactBadgeLabel: String
        get() = if (selectedPreset == ScreenModePreset.AUTO) {
            "AUTO $uiScalePercent%"
        } else {
            "${selectedPreset.shortLabel.uppercase()} $uiScalePercent%"
        }

    fun scaledDp(baseDp: Float, minDp: Float = 2f, maxDp: Float = Float.MAX_VALUE): Dp {
        return (baseDp * uiScaleFactor).coerceIn(minDp, maxDp).dp
    }

    companion object {
        val DEFAULT = StudioScreenConfig()
    }
}

/**
 * Pure, JVM-testable responsive layout resolver combining physical available viewport
 * dimensions (`availableWidthDp`, `availableHeightDp`), [ScreenModePreset], and independent
 * custom `uiScalePercent` (50%–150%).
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

        // Auto-detect profile from actual window dimensions without assuming every landscape phone is a tablet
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

        // Switch to side NavigationRail on landscape phones (reclaims ~80dp of vertical height!)
        // and on Tablet / Tablet XL profiles whenever width safely permits (>= 460dp)
        val useNavigationRail = (isLandscape && safeW >= 520f) ||
            ((resolvedProfile == ScreenModePreset.TABLET || resolvedProfile == ScreenModePreset.TABLET_XL) && safeW >= 460f)

        // Multi-panel workspaces (side-by-side split views) activate on Tablet/Tablet XL
        // OR wide landscape screens where side-by-side panels prevent vertical collapse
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

        // Preset base density factor is independent of the user's custom percentage scale
        val presetDensity = when (resolvedProfile) {
            ScreenModePreset.PHONE -> 0.92f
            ScreenModePreset.PHONE_XL -> 1.00f
            ScreenModePreset.TABLET -> 1.06f
            ScreenModePreset.TABLET_XL -> 1.12f
            ScreenModePreset.AUTO -> 1.00f
        }
        val customScale = snappedPercent / 100f
        val uiScaleFactor = (customScale * presetDensity).coerceIn(0.55f, 1.55f)

        // Font scaling stays comfortably readable at 50% (0.72x) and spacious without clipping at 150% (1.36x)
        val fontScaleFactor = when (snappedPercent) {
            50 -> 0.72f
            75 -> 0.84f
            90 -> 0.93f
            100 -> 1.00f
            110 -> 1.08f
            125 -> 1.20f
            150 -> 1.36f
            else -> customScale.coerceIn(0.72f, 1.36f)
        } * when (resolvedProfile) {
            ScreenModePreset.PHONE -> 0.97f
            ScreenModePreset.PHONE_XL -> 1.00f
            ScreenModePreset.TABLET -> 1.03f
            ScreenModePreset.TABLET_XL -> 1.06f
            ScreenModePreset.AUTO -> 1.00f
        }

        val isShort = heightClass == WorkspaceHeightClass.SHORT
        val contentPaddingDp = ((if (isShort) 8f else 14f) * uiScaleFactor).coerceIn(6f, 22f)
        val panelSpacingDp = ((if (isShort) 8f else 12f) * uiScaleFactor).coerceIn(6f, 20f)

        val pianoRollKeyColumnWidthDp = (52f * uiScaleFactor).coerceIn(40f, 76f)
        val pianoRollRulerHeightDp = ((if (isShort) 20f else 24f) * uiScaleFactor).coerceIn(18f, 32f)

        // Ensure timeline track header never consumes > 28% of available width even at 150% scale
        val rawTrackHeaderW = (112f * uiScaleFactor).coerceIn(82f, 152f)
        val arrangementTrackHeaderWidthDp = rawTrackHeaderW.coerceAtMost((safeW * 0.28f).coerceAtLeast(80f))

        val baseTrackHeight = if (isShort) 58f else 72f
        val arrangementTrackHeightDp = (baseTrackHeight * uiScaleFactor).coerceIn(48f, 108f)

        // Dynamically cap keyboard heights relative to availableHeightDp so Piano Roll & Synth Rack
        // NEVER collapse or disappear in landscape or at 150% scaling!
        val desiredMidiKbH = (104f * uiScaleFactor).coerceIn(68f, 146f)
        val maxMidiKbH = if (isShort) (safeH * 0.28f).coerceIn(62f, 92f) else (safeH * 0.24f).coerceIn(84f, 152f)
        val midiKeyboardHeightDp = desiredMidiKbH.coerceAtMost(maxMidiKbH)

        val desiredInstKbH = (156f * uiScaleFactor).coerceIn(96f, 210f)
        val maxInstKbH = if (isShort && useMultiPanelLayout) {
            // In landscape side-by-side split, keyboard occupies the right column and can be taller!
            (safeH * 0.50f).coerceIn(110f, 184f)
        } else if (isShort) {
            (safeH * 0.30f).coerceIn(82f, 118f)
        } else {
            (safeH * 0.28f).coerceIn(118f, 210f)
        }
        val instrumentKeyboardHeightDp = desiredInstKbH.coerceAtMost(maxInstKbH)
        val instrumentWheelHeightDp = (instrumentKeyboardHeightDp * 0.80f).coerceIn(76f, 164f)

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
            fontScaleFactor = fontScaleFactor.coerceIn(0.68f, 1.42f),
            contentPaddingDp = contentPaddingDp,
            panelSpacingDp = panelSpacingDp,
            pianoRollKeyColumnWidthDp = pianoRollKeyColumnWidthDp,
            pianoRollRulerHeightDp = pianoRollRulerHeightDp,
            arrangementTrackHeaderWidthDp = arrangementTrackHeaderWidthDp,
            arrangementTrackHeightDp = arrangementTrackHeightDp,
            midiKeyboardHeightDp = midiKeyboardHeightDp,
            instrumentKeyboardHeightDp = instrumentKeyboardHeightDp,
            instrumentWheelHeightDp = instrumentWheelHeightDp
        )
    }
}

val LocalStudioScreenConfig = staticCompositionLocalOf { StudioScreenConfig.DEFAULT }
