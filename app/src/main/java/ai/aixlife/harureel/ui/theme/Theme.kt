package ai.aixlife.harureel.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

@Composable
fun HarureelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = BrandBlue, onPrimary = OnBrand,
            background = BgNavy, onBackground = TextMain,
            surface = BgNavy, onSurface = TextMain,
            surfaceVariant = SurfaceNavy, onSurfaceVariant = TextSub,
            secondaryContainer = BrandBlueSoft, onSecondaryContainer = TextMain,
        ),
        content = content,
    )
}
