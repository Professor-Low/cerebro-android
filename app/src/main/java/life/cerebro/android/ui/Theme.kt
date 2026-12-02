package life.cerebro.android.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import life.cerebro.android.R

/**
 * Design tokens. Reference: Linear / Raycast settings surfaces — near-black, dense, one violet accent.
 * Colours are the Cerebro frontend's dark tokens (shared with the iOS app) so native and web screens meet without a seam.
 */
object Tokens {
    // Neutrals
    val background = Color(0xFF050508)   // --bg-primary
    val surface = Color(0xFF0C0C14)      // --bg-card
    val surfaceRaised = Color(0xFF14141F)
    val border = Color.White.copy(alpha = 0.08f)
    val text = Color(0xFFF4F4F5)
    val textSecondary = Color(0xFFA1A1AA)  // --text-secondary
    // Accent
    val accent = Color(0xFF8B5CF6)       // --accent
    // Semantic
    val success = Color(0xFF22C55E)
    val warning = Color(0xFFF59E0B)
    val danger = Color(0xFFF87171)

    // Radii: one for controls/cards, one for the camera and sheets.
    val radius = 14.dp
    val radiusLarge = 20.dp
    val shape = RoundedCornerShape(radius)
    val shapeLarge = RoundedCornerShape(radiusLarge)

    // Spacing (4 dp base)
    val s1 = 4.dp
    val s2 = 8.dp
    val s3 = 12.dp
    val s4 = 16.dp
    val s6 = 24.dp
    val s8 = 32.dp

    /** Motion: decelerating ease used for every state change. */
    val easeOut = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    fun <T> enter(ms: Int = 300) = tween<T>(ms, easing = easeOut)
}

val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
)

/** One type scale, ratio 1.2: 12 / 14 / 16 / 19 / 23. */
object Type {
    val caption = TextStyle(fontFamily = Inter, fontSize = 12.sp, lineHeight = 17.sp)
    val footnote = TextStyle(fontFamily = Inter, fontSize = 14.sp, lineHeight = 21.sp)
    val body = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 24.sp)
    val headline = TextStyle(fontFamily = Inter, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    val title = TextStyle(fontFamily = Inter, fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val display = TextStyle(fontFamily = Inter, fontSize = 23.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
fun CerebroTheme(content: @Composable () -> Unit) {
    val colors = darkColorScheme(
        primary = Tokens.accent,
        onPrimary = Color.White,
        secondary = Tokens.accent,
        background = Tokens.background,
        onBackground = Tokens.text,
        surface = Tokens.surface,
        onSurface = Tokens.text,
        surfaceVariant = Tokens.surfaceRaised,
        onSurfaceVariant = Tokens.textSecondary,
        surfaceContainer = Tokens.surface,
        surfaceContainerLow = Tokens.surface,
        surfaceContainerHigh = Tokens.surfaceRaised,
        surfaceContainerHighest = Tokens.surfaceRaised,
        surfaceContainerLowest = Tokens.background,
        outline = Color.White.copy(alpha = 0.16f),
        outlineVariant = Tokens.border,
        error = Tokens.danger,
    )
    val type = Typography(
        bodyLarge = Type.body,
        bodyMedium = Type.footnote,
        bodySmall = Type.caption,
        labelLarge = Type.body.copy(fontWeight = FontWeight.Medium),
        labelMedium = Type.footnote.copy(fontWeight = FontWeight.Medium),
        labelSmall = Type.caption.copy(fontWeight = FontWeight.Medium),
        titleLarge = Type.title,
        titleMedium = Type.headline,
        titleSmall = Type.footnote.copy(fontWeight = FontWeight.SemiBold),
        headlineSmall = Type.display,
    )
    MaterialTheme(
        colorScheme = colors,
        typography = type,
        shapes = Shapes(small = Tokens.shape, medium = Tokens.shape, large = Tokens.shapeLarge, extraLarge = Tokens.shapeLarge),
        content = content,
    )
}
