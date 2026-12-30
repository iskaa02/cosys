package app.cosys.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import app.cosys.R

/** Google Sans Flex (OFL, see assets/licenses), cut down to Latin. Other scripts come from the phone's own font. */
@OptIn(ExperimentalTextApi::class)
private fun flex(width: Float, round: Float) = FontFamily(
    listOf(400, 500, 600, 700, 800).map { w ->
        Font(
            R.font.google_sans_flex, FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.width(width), FontVariation.Setting("ROND", round)),
        )
    },
)

/** Titles and numbers: wide and rounded. */
val Loud = flex(width = 112f, round = 100f)
private val Text = flex(width = 100f, round = 100f)

private fun TextStyle.loud(weight: Int) = copy(fontFamily = Loud, fontWeight = FontWeight(weight), letterSpacing = letterSpacing * 0f)

private val CosysType = Typography(fontFamily = Text).run {
    copy(
        displayLarge = displayLarge.loud(700), displayMedium = displayMedium.loud(700), displaySmall = displaySmall.loud(700),
        headlineLarge = headlineLarge.loud(700), headlineMedium = headlineMedium.loud(700), headlineSmall = headlineSmall.loud(600),
        titleLarge = titleLarge.loud(600), titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold), labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun CosysTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = CosysType, content = content)
}
