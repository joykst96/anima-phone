package app.anima.phone.ui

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

// 색은 디자인 토큰의 역할 토큰 값을 옮긴 것이다(주석이 토큰 이름).

private val Dark = darkColorScheme(
    background = Color(0xFF0F1115), onBackground = Color(0xFFE6E8EE), // bg, fg
    surface = Color(0xFF0F1115), onSurface = Color(0xFFE6E8EE),
    surfaceContainerLowest = Color(0xFF0B0E14), // 시안의 움푹한 칸 (gray-16)
    surfaceContainer = Color(0xFF181B22), surfaceContainerHigh = Color(0xFF181B22), // bg-surface
    surfaceContainerHighest = Color(0xFF2A2E38), // bg-muted
    onSurfaceVariant = Color(0xFF8B91A0), // fg-muted
    outline = Color(0xFF61697C), outlineVariant = Color(0xFF2A2E38), // border-control, border
    primary = Color(0xFF7AA2F7), onPrimary = Color(0xFF0B0E14), // accent-solid, on-accent
    primaryContainer = Color(0xFF1A2030), onPrimaryContainer = Color(0xFF7AA2F7), // bg-selected, accent
    secondaryContainer = Color(0xFF1A2030), onSecondaryContainer = Color(0xFF7AA2F7),
    error = Color(0xFFF7768E), onError = Color(0xFF0B0E14), // danger
    tertiary = Color(0xFFE0AF68), // warning
)

private val Light = lightColorScheme(
    background = Color(0xFFF7F8FA), onBackground = Color(0xFF181B22),
    surface = Color(0xFFF7F8FA), onSurface = Color(0xFF181B22),
    surfaceContainerLowest = Color(0xFFEEF1F6),
    surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE6E8EE),
    onSurfaceVariant = Color(0xFF545B69),
    outline = Color(0xFF7E869A), outlineVariant = Color(0xFFD7DBE3),
    primary = Color(0xFF2A5FCE), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE7EDFC), onPrimaryContainer = Color(0xFF1A4DBB),
    secondaryContainer = Color(0xFFE7EDFC), onSecondaryContainer = Color(0xFF1A4DBB),
    error = Color(0xFFA20128), onError = Color(0xFFFFFFFF),
    tertiary = Color(0xFF764F01),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp), extraLarge = RoundedCornerShape(14.dp),
)

// 숫자가 바뀌어도 글자가 흔들리지 않게 고정폭 숫자를 쓴다.
private const val TABULAR = "tnum"
private val AppType = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp, fontFeatureSettings = TABULAR),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontFeatureSettings = TABULAR),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFeatureSettings = TABULAR),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun AnimaTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(if (dark) Dark else Light, AppShapes, AppType, content)
}
