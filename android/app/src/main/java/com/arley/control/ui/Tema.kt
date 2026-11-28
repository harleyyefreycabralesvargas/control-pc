package com.arley.control.ui

import com.arley.control.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.material3.Typography
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.arley.control.data.TemaApp

private val Claro = lightColorScheme(
    primary = Color(0xFF1F4FD8), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FB), onPrimaryContainer = Color(0xFF0A1F5C),
    secondary = Color(0xFF0E7C86),
    background = Color(0xFFE9EDF2), onBackground = Color(0xFF10151C),
    surface = Color(0xFFF6F8FB), onSurface = Color(0xFF10151C),
    surfaceVariant = Color(0xFFDCE2EA), onSurfaceVariant = Color(0xFF444D5B),
    surfaceContainer = Color(0xFFE1E6ED), surfaceContainerHigh = Color(0xFFD6DCE5), surfaceContainerLow = Color(0xFFEEF1F5),
    outline = Color(0xFF7C8696), outlineVariant = Color(0xFFC3CAD5),
)

private val Oscuro = darkColorScheme(
    primary = Color(0xFF8CA8FF), onPrimary = Color(0xFF0A1F5C),
    primaryContainer = Color(0xFF22377F), onPrimaryContainer = Color(0xFFDCE4FB),
    secondary = Color(0xFF6FD3DC),
    background = Color(0xFF0C1016), onBackground = Color(0xFFE3E8EF),
    surface = Color(0xFF131820), onSurface = Color(0xFFE3E8EF),
    surfaceVariant = Color(0xFF222A35), onSurfaceVariant = Color(0xFFB4BECC),
    surfaceContainer = Color(0xFF171D26), surfaceContainerHigh = Color(0xFF1E2530), surfaceContainerLow = Color(0xFF10151C),
    outline = Color(0xFF6C7788), outlineVariant = Color(0xFF2B3340),
)

@Composable
fun HcTheme(tema: TemaApp, content: @Composable () -> Unit) {
    val oscuro = when (tema) {
        TemaApp.OSCURO -> true
        TemaApp.CLARO -> false
        TemaApp.SISTEMA -> isSystemInDarkTheme()
    }
    // Paleta propia (sin colores dinámicos): HC Control se reconoce igual en cualquier fondo de pantalla.
    val colores = if (oscuro) Oscuro else Claro
    MaterialTheme(
        colorScheme = colores,
        typography = Tipografia,
        shapes = Shapes(
            small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(8.dp),
            large = RoundedCornerShape(12.dp),
        ),
        content = content,
    )
}

@OptIn(ExperimentalTextApi::class)
private fun oxanium(peso: Int) = Font(R.font.oxanium, FontWeight(peso), variationSettings = FontVariation.Settings(FontVariation.weight(peso)))

private val Oxanium = FontFamily(oxanium(400), oxanium(500), oxanium(600), oxanium(700))

private fun tipografia(f: FontFamily): Typography {
    val b = Typography()
    return Typography(
        displayLarge = b.displayLarge.copy(fontFamily = f), displayMedium = b.displayMedium.copy(fontFamily = f), displaySmall = b.displaySmall.copy(fontFamily = f),
        headlineLarge = b.headlineLarge.copy(fontFamily = f), headlineMedium = b.headlineMedium.copy(fontFamily = f), headlineSmall = b.headlineSmall.copy(fontFamily = f),
        titleLarge = b.titleLarge.copy(fontFamily = f), titleMedium = b.titleMedium.copy(fontFamily = f), titleSmall = b.titleSmall.copy(fontFamily = f),
        bodyLarge = b.bodyLarge.copy(fontFamily = f), bodyMedium = b.bodyMedium.copy(fontFamily = f), bodySmall = b.bodySmall.copy(fontFamily = f),
        labelLarge = b.labelLarge.copy(fontFamily = f), labelMedium = b.labelMedium.copy(fontFamily = f), labelSmall = b.labelSmall.copy(fontFamily = f),
    )
}

private val Tipografia = tipografia(Oxanium)

/** Hápticos: toque suave para acciones, "confirmar" para logros, largo para mantener pulsado. */
object Hap {
    fun toque(v: View) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }
    fun tic(v: View) { v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun largo(v: View) { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    fun ok(v: View) {
        v.performHapticFeedback(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
    }
    fun error(v: View) {
        v.performHapticFeedback(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)
    }
}
