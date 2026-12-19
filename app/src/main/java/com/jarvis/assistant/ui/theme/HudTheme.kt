package com.jarvis.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Paleta HUD: fundo quase preto e azul ciano neon. */
object HudColors {
    val Cyan = Color(0xFF00E5FF)
    val CyanSoft = Color(0xFF7DF3FF)
    val CyanDim = Color(0x6600E5FF)
    val Background = Color(0xFF03070D)
    val Panel = Color(0xFF0A1722)
    val TextPrimary = Color(0xFFE6FBFF)
    val TextDim = Color(0xFF7FA8B3)
    val Success = Color(0xFF39FFB0)
    val Warning = Color(0xFFFFB300)
    val Danger = Color(0xFFFF4D6D)
}

/** Estilos de texto: fonte monoespaçada para o visual de painel técnico. */
object HudText {
    private val Mono = FontFamily.Monospace

    val display = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Light, fontSize = 56.sp, letterSpacing = 2.sp)
    val title = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Medium, fontSize = 20.sp, letterSpacing = 1.sp)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val label = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 12.sp, letterSpacing = 3.sp)
    val small = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Normal, fontSize = 11.sp, letterSpacing = 1.sp)
    val button = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp)
}

@Composable
fun HudTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = HudColors.Cyan,
            onPrimary = HudColors.Background,
            secondary = HudColors.CyanSoft,
            onSecondary = HudColors.Background,
            background = HudColors.Background,
            onBackground = HudColors.TextPrimary,
            surface = HudColors.Panel,
            onSurface = HudColors.TextPrimary,
            error = HudColors.Danger,
        ),
        content = content,
    )
}
