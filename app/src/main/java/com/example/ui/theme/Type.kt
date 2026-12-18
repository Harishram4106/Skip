package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

private val Outfit = FontFamily(
  Font(R.font.outfit_regular, FontWeight.Normal),
  Font(R.font.outfit_medium, FontWeight.Medium),
  Font(R.font.outfit_semibold, FontWeight.SemiBold),
  Font(R.font.outfit_bold, FontWeight.Bold)
)

private fun style(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
  TextStyle(fontFamily = Outfit, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp, letterSpacing = spacing.sp)

/** Every text size in the app. Screens pick one of these rather than setting their own. */
val Typography = Typography(
  displayLarge = style(48, 54, FontWeight.SemiBold, -0.5),
  displayMedium = style(42, 48, FontWeight.SemiBold, -0.5),
  displaySmall = style(36, 42, FontWeight.SemiBold, -0.5), // the wait, on a place's page
  headlineLarge = style(32, 38, FontWeight.SemiBold, -0.4), // sign-in titles
  headlineMedium = style(28, 34, FontWeight.SemiBold, -0.3), // a place's name
  headlineSmall = style(24, 30, FontWeight.SemiBold, -0.2), // dialog titles
  titleLarge = style(22, 28, FontWeight.SemiBold, -0.1), // page titles
  titleMedium = style(17, 24, FontWeight.SemiBold), // names in lists
  titleSmall = style(15, 20, FontWeight.SemiBold), // card headings
  bodyLarge = style(16, 24, FontWeight.Normal, 0.1),
  bodyMedium = style(15, 22, FontWeight.Normal, 0.1),
  bodySmall = style(13, 18, FontWeight.Normal, 0.1),
  labelLarge = style(15, 20, FontWeight.SemiBold), // buttons and text links
  labelMedium = style(13, 18, FontWeight.SemiBold), // pills and tabs
  labelSmall = style(12, 16, FontWeight.Medium, 0.1)
)
