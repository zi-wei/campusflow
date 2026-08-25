package io.campusflow.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val CampusGreen = Color(0xFF1F6B5C)
val CampusAmber = Color(0xFFC17A16)
val CampusRed = Color(0xFFB5473C)
val CampusBlue = Color(0xFF3659B7)

private val LightColors = lightColorScheme(
    primary = CampusGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD4EEE7),
    onPrimaryContainer = Color(0xFF0B3B32),
    secondary = CampusBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE4FF),
    onSecondaryContainer = Color(0xFF172A64),
    tertiary = CampusAmber,
    onTertiary = Color.White,
    error = CampusRed,
    background = Color(0xFFF5F7F6),
    onBackground = Color(0xFF17211E),
    surface = Color(0xFFFBFCFB),
    onSurface = Color(0xFF17211E),
    surfaceVariant = Color(0xFFE7ECE9),
    onSurfaceVariant = Color(0xFF4B5652),
    outline = Color(0xFF79847F),
    outlineVariant = Color(0xFFD0D8D4),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF85D7C2),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF165246),
    onPrimaryContainer = Color(0xFFB8F4E3),
    secondary = Color(0xFFB8C5FF),
    onSecondary = Color(0xFF18306F),
    secondaryContainer = Color(0xFF2F478B),
    onSecondaryContainer = Color(0xFFDDE3FF),
    tertiary = Color(0xFFF1C16B),
    onTertiary = Color(0xFF432C00),
    error = Color(0xFFFFB4AB),
    background = Color(0xFF101513),
    onBackground = Color(0xFFE0E7E3),
    surface = Color(0xFF151A18),
    onSurface = Color(0xFFE0E7E3),
    surfaceVariant = Color(0xFF3F4945),
    onSurfaceVariant = Color(0xFFBFC9C4),
    outline = Color(0xFF89938E),
    outlineVariant = Color(0xFF3F4945),
)

private val CampusTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.sp,
    ),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
)

@Composable
fun CampusFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = CampusTypography,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(4.dp),
            small = RoundedCornerShape(6.dp),
            medium = RoundedCornerShape(8.dp),
            large = RoundedCornerShape(8.dp),
            extraLarge = RoundedCornerShape(8.dp),
        ),
        content = content,
    )
}
