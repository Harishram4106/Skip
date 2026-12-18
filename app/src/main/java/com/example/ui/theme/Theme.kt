package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightThemeColors =
  lightColorScheme(
    primary = BrandBlueDark,
    secondary = BrandBlueDark,
    background = BackgroundLight,
    surface = BackgroundLight,
    onPrimary = Color.White,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    // Material's own greys lean pink beside Skip's blues.
    surfaceVariant = NeutralFill,
    surfaceContainerHighest = NeutralFill,
    onSurfaceVariant = TextSecondary,
    outline = TextSecondary
  )

@Composable
fun MyApplicationTheme(
  // Force light theme and non-dynamic colors for design consistency
  darkTheme: Boolean = false,
  dynamicColor: Boolean = false,
  content: @Composable () -> Unit,
) {
  MaterialTheme(colorScheme = LightThemeColors, typography = Typography, content = content)
}
