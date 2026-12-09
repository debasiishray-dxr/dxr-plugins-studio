package studio.dxr.pluginstudio.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

val SpaceGroteskFontFamily = FontFamily(
    Font(R.font.space_grotesk, FontWeight.Normal),
    Font(R.font.space_grotesk, FontWeight.Medium),
    Font(R.font.space_grotesk, FontWeight.SemiBold),
    Font(R.font.space_grotesk, FontWeight.Bold)
)

val InterFontFamily = FontFamily(
    Font(R.font.inter, FontWeight.Normal),
    Font(R.font.inter, FontWeight.Medium),
    Font(R.font.inter, FontWeight.SemiBold),
    Font(R.font.inter, FontWeight.Bold)
)

val JetBrainsMonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.SemiBold)
)

val StudioTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = SpaceGroteskFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp
    ),
    titleSmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = InterFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp
    ),
    labelMedium = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.3.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.4.sp
    )
)

/**
 * Produces a semantically scaled [Typography] for the active Screen Mode & UI scaling percentage.
 * Scales font sizes and line heights proportionally while clamping legibility minimums.
 */
fun scaledStudioTypography(fontScale: Float): Typography {
    val clamped = fontScale.coerceIn(0.68f, 1.42f)
    if (clamped in 0.99f..1.01f) return StudioTypography
    fun TextStyle.scaled(minSp: Float = 8.5f): TextStyle {
        val nextFontSize = (fontSize.value * clamped).coerceAtLeast(minSp).sp
        val nextLineHeight = (lineHeight.value * clamped).coerceAtLeast(minSp + 3f).sp
        return copy(fontSize = nextFontSize, lineHeight = nextLineHeight)
    }
    return StudioTypography.copy(
        displaySmall = StudioTypography.displaySmall.scaled(18f),
        headlineMedium = StudioTypography.headlineMedium.scaled(16f),
        headlineSmall = StudioTypography.headlineSmall.scaled(14f),
        titleMedium = StudioTypography.titleMedium.scaled(12f),
        titleSmall = StudioTypography.titleSmall.scaled(11f),
        bodyLarge = StudioTypography.bodyLarge.scaled(11.5f),
        bodyMedium = StudioTypography.bodyMedium.scaled(10.5f),
        bodySmall = StudioTypography.bodySmall.scaled(9.5f),
        labelLarge = StudioTypography.labelLarge.scaled(10.5f),
        labelMedium = StudioTypography.labelMedium.scaled(9.5f),
        labelSmall = StudioTypography.labelSmall.scaled(8.5f)
    )
}

