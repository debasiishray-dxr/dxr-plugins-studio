package studio.dxr.pluginstudio.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DxrDarkColorScheme = darkColorScheme(
    primary = ElectricBlue,
    onPrimary = Color.White,
    primaryContainer = ElectricBlueContainer,
    onPrimaryContainer = ElectricBlueBright,
    secondary = VividViolet,
    onSecondary = Color.White,
    secondaryContainer = VividVioletContainer,
    onSecondaryContainer = VividVioletBright,
    tertiary = StatusSupported,
    onTertiary = StudioObsidian,
    tertiaryContainer = StatusSupportedBg,
    onTertiaryContainer = StatusSupported,
    error = StatusUnsupported,
    onError = Color.White,
    errorContainer = StatusUnsupportedBg,
    onErrorContainer = StatusUnsupported,
    background = StudioObsidian,
    onBackground = StudioTextPrimary,
    surface = StudioNavyDeep,
    onSurface = StudioTextPrimary,
    surfaceVariant = StudioNavyContainer,
    onSurfaceVariant = StudioTextSecondary,
    surfaceContainerLowest = StudioObsidian,
    surfaceContainerLow = StudioNavyDeep,
    surfaceContainer = StudioNavySurface,
    surfaceContainerHigh = StudioNavyContainer,
    surfaceContainerHighest = StudioNavyElevated,
    outline = StudioBorderStrong,
    outlineVariant = StudioBorderSubtle
)

val StudioShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun DxrStudioTheme(
    fontScale: Float = 1f,
    content: @Composable () -> Unit
) {
    val typography = remember(fontScale) { scaledStudioTypography(fontScale) }
    MaterialTheme(
        colorScheme = DxrDarkColorScheme,
        typography = typography,
        shapes = StudioShapes,
        content = content
    )
}

