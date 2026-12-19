package app.cosys.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight

@Composable
fun CosysTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    val base = Typography()
    // Expressive: heavier, tighter display and headline type; body stays default for readability.
    val typography = base.copy(
        displayLarge = base.displayLarge.emphasize(),
        displayMedium = base.displayMedium.emphasize(),
        headlineLarge = base.headlineLarge.emphasize(),
        headlineMedium = base.headlineMedium.emphasize(),
        headlineSmall = base.headlineSmall.emphasize(),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    )
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = typography, content = content)
}

private fun TextStyle.emphasize() = copy(fontWeight = FontWeight.SemiBold, letterSpacing = letterSpacing * 0.5f)
