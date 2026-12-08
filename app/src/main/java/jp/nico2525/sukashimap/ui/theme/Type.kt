package jp.nico2525.sukashimap.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private fun style(weight: FontWeight, size: Int, lineHeight: Int, letterSpacing: Double) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
)

val SukashiTypography = Typography(
    displayLarge = style(FontWeight.Normal, 57, 64, -0.25),
    displayMedium = style(FontWeight.Normal, 45, 52, 0.0),
    displaySmall = style(FontWeight.Normal, 36, 44, 0.0),
    headlineLarge = style(FontWeight.Medium, 32, 40, -0.5),
    headlineMedium = style(FontWeight.Medium, 28, 36, -0.25),
    headlineSmall = style(FontWeight.SemiBold, 24, 32, 0.0),
    titleLarge = style(FontWeight.SemiBold, 22, 28, 0.0),
    titleMedium = style(FontWeight.SemiBold, 16, 24, 0.1),
    titleSmall = style(FontWeight.SemiBold, 14, 20, 0.1),
    bodyLarge = style(FontWeight.Normal, 16, 24, 0.25),
    bodyMedium = style(FontWeight.Normal, 14, 20, 0.2),
    bodySmall = style(FontWeight.Normal, 12, 16, 0.3),
    labelLarge = style(FontWeight.SemiBold, 14, 20, 0.1),
    labelMedium = style(FontWeight.Medium, 12, 16, 0.4),
    labelSmall = style(FontWeight.Medium, 11, 16, 0.4),
    displayLargeEmphasized = style(FontWeight.ExtraBold, 57, 64, -0.5),
    displayMediumEmphasized = style(FontWeight.ExtraBold, 45, 52, -0.25),
    displaySmallEmphasized = style(FontWeight.Bold, 36, 44, 0.0),
    headlineLargeEmphasized = style(FontWeight.ExtraBold, 32, 40, -0.5),
    headlineMediumEmphasized = style(FontWeight.Bold, 28, 36, -0.25),
    headlineSmallEmphasized = style(FontWeight.Bold, 24, 32, 0.0),
    titleLargeEmphasized = style(FontWeight.ExtraBold, 22, 28, 0.0),
    titleMediumEmphasized = style(FontWeight.Bold, 16, 24, 0.1),
    titleSmallEmphasized = style(FontWeight.Bold, 14, 20, 0.1),
    bodyLargeEmphasized = style(FontWeight.SemiBold, 16, 24, 0.15),
    bodyMediumEmphasized = style(FontWeight.SemiBold, 14, 20, 0.15),
    bodySmallEmphasized = style(FontWeight.SemiBold, 12, 16, 0.25),
    labelLargeEmphasized = style(FontWeight.Bold, 14, 20, 0.1),
    labelMediumEmphasized = style(FontWeight.Bold, 12, 16, 0.4),
    labelSmallEmphasized = style(FontWeight.Bold, 11, 16, 0.4),
)
