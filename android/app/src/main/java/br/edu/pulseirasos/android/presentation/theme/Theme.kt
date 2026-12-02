package br.edu.pulseirasos.android.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Marca Pulseira SOS (cor obrigatória #F0412E + paleta complementar acessível)
val SosBrand = Color(0xFFF0412E)
val SosBrandDark = Color(0xFFC82917)
val SosBrandSoft = Color(0xFFFFF1EF)
val SosBrandBorder = Color(0xFFFAD1CC)

val SosBackground = Color(0xFFFAF8F7)
val SosSurface = Color(0xFFFFFFFF)
val SosSurfaceMuted = Color(0xFFF3F1EF)
val SosBorder = Color(0xFFE7E3DF)

val SosTextPrimary = Color(0xFF1C1917)
val SosTextSecondary = Color(0xFF57534E)
val SosTextMuted = Color(0xFF78716C)
val SosDisabledBg = Color(0xFFE7E5E4)
val SosDisabledText = Color(0xFFA8A29E)

// Tokens semânticos
val SosGreen = Color(0xFF065F46)
val SosGreenLight = Color(0xFFECFDF5)
val SosGreenBorder = Color(0xFFA7F3D0)

val SosAmber = Color(0xFF92400E)
val SosAmberLight = Color(0xFFFFFBEB)
val SosAmberBorder = Color(0xFFFDE68A)

val SosRed = Color(0xFF991B1B)
val SosRedLight = Color(0xFFFEF2F2)
val SosRedBorder = Color(0xFFFECACA)

val SosDemo = Color(0xFF9A3412)
val SosDemoLight = Color(0xFFFFF7ED)
val SosDemoBorder = Color(0xFFFDBA74)

val SosBlue = Color(0xFF1E40AF)
val SosBlueLight = Color(0xFFEFF6FF)
val SosBlueBorder = Color(0xFFBFDBFE)

val SosNeutral = Color(0xFF44403C)
val SosNeutralLight = Color(0xFFF5F5F4)
val SosNeutralBorder = Color(0xFFD6D3D1)

private val LightColors = lightColorScheme(
    primary = SosBrand,
    onPrimary = Color.White,
    primaryContainer = SosBrandSoft,
    onPrimaryContainer = SosBrandDark,
    secondary = SosTextSecondary,
    onSecondary = Color.White,
    secondaryContainer = SosSurfaceMuted,
    onSecondaryContainer = SosTextPrimary,
    tertiary = SosBlue,
    onTertiary = Color.White,
    tertiaryContainer = SosBlueLight,
    onTertiaryContainer = SosBlue,
    error = SosRed,
    onError = Color.White,
    errorContainer = SosRedLight,
    onErrorContainer = SosRed,
    background = SosBackground,
    onBackground = SosTextPrimary,
    surface = SosSurface,
    onSurface = SosTextPrimary,
    surfaceVariant = SosSurfaceMuted,
    onSurfaceVariant = SosTextSecondary,
    outline = SosBorder,
    outlineVariant = SosNeutralBorder,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF6B57),
    onPrimary = Color(0xFF450904),
    primaryContainer = Color(0xFF7A180D),
    onPrimaryContainer = Color(0xFFFFDAD4),
    secondary = Color(0xFFD6D3D1),
    onSecondary = Color(0xFF1C1917),
    secondaryContainer = Color(0xFF292524),
    onSecondaryContainer = Color(0xFFF5F5F4),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2),
    background = Color(0xFF141211),
    onBackground = Color(0xFFF5F5F4),
    surface = Color(0xFF1F1C1A),
    onSurface = Color(0xFFF5F5F4),
    surfaceVariant = Color(0xFF292524),
    onSurfaceVariant = Color(0xFFD6D3D1),
    outline = Color(0xFF44403C),
)

private val SosTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
    ),
)

@Composable
fun PulseiraSosTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = SosTypography,
        content = content,
    )
}
