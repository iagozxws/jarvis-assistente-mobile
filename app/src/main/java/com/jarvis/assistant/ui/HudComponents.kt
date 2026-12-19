package com.jarvis.assistant.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.ui.theme.HudColors
import com.jarvis.assistant.ui.theme.HudText
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

// ======================================================================
// Modificadores
// ======================================================================

/**
 * Painel de "vidro fosco": degradê escuro translúcido, brilho suave no topo e
 * borda de ciano neon que esmaece nas pontas.
 */
fun Modifier.glassPanel(corner: Dp = 22.dp): Modifier {
    val shape = RoundedCornerShape(corner)
    return this
        .clip(shape)
        .background(
            Brush.verticalGradient(listOf(Color(0xF00A1722), Color(0xE0050B12))),
            shape
        )
        .background(
            Brush.linearGradient(listOf(Color(0x1A00E5FF), Color.Transparent)),
            shape
        )
        .border(
            1.dp,
            Brush.linearGradient(
                listOf(
                    HudColors.Cyan.copy(alpha = 0.95f),
                    HudColors.Cyan.copy(alpha = 0.12f),
                    HudColors.Cyan.copy(alpha = 0.55f),
                )
            ),
            shape
        )
}

/** Cantoneiras estilo mira/HUD nos quatro cantos. */
fun Modifier.hudBrackets(
    color: Color = HudColors.Cyan,
    length: Dp = 18.dp,
    strokeWidth: Dp = 2.dp,
    inset: Dp = 8.dp,
): Modifier = this.drawBehind {
    val l = length.toPx()
    val sw = strokeWidth.toPx()
    val i = inset.toPx()
    val w = size.width
    val h = size.height

    fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
        drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = sw, cap = StrokeCap.Square)

    // canto superior esquerdo
    line(i, i + l, i, i); line(i, i, i + l, i)
    // canto superior direito
    line(w - i - l, i, w - i, i); line(w - i, i, w - i, i + l)
    // canto inferior esquerdo
    line(i, h - i - l, i, h - i); line(i, h - i, i + l, h - i)
    // canto inferior direito
    line(w - i - l, h - i, w - i, h - i); line(w - i, h - i - l, w - i, h - i)
}

/** Faixa de luz que varre o painel de cima para baixo (efeito de scanner). */
fun Modifier.hudScanLine(color: Color = HudColors.Cyan): Modifier = composed {
    val transition = rememberInfiniteTransition(label = "scan")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart),
        label = "scanY"
    )
    this.drawWithContent {
        drawContent()
        val band = 36.dp.toPx()
        val y = size.height * progress
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, color.copy(alpha = 0.16f), Color.Transparent),
                startY = y - band,
                endY = y + band
            ),
            topLeft = Offset(0f, y - band),
            size = Size(size.width, band * 2)
        )
    }
}

// ======================================================================
// Componentes
// ======================================================================

/** Ponto que pulsa, indicando "sistema ativo". */
@Composable
fun PulsingDot(color: Color = HudColors.Cyan, size: Dp = 8.dp) {
    val transition = rememberInfiniteTransition(label = "dot")
    val a by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "dotAlpha"
    )
    Box(
        Modifier
            .size(size)
            .alpha(a)
            .background(color, CircleShape)
    )
}

/** Cabeçalho do card: ponto pulsante, título, "PASSO n/7" e botão de fechar. */
@Composable
fun HudHeader(
    title: String,
    stepLabel: String? = null,
    onClose: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulsingDot()
        Spacer(Modifier.width(10.dp))
        Text(title, style = HudText.label, color = HudColors.Cyan)
        Spacer(Modifier.weight(1f))
        if (stepLabel != null) {
            Text(stepLabel, style = HudText.small, color = HudColors.TextDim)
        }
        if (onClose != null) {
            Spacer(Modifier.width(12.dp))
            Text(
                "✕",
                style = HudText.title,
                color = HudColors.TextDim,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }
}

/** Botão neon: preenchido (ação principal) ou só contorno (ação secundária). */
@Composable
fun HudButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = true,
) {
    val shape = RoundedCornerShape(12.dp)
    val base = modifier.clip(shape)
    val styled = if (filled) {
        base.background(HudColors.Cyan, shape)
    } else {
        base
            .background(HudColors.Cyan.copy(alpha = 0.08f), shape)
            .border(1.dp, HudColors.Cyan.copy(alpha = 0.7f), shape)
    }
    Box(
        modifier = styled
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            style = HudText.button,
            color = if (filled) HudColors.Background else HudColors.Cyan
        )
    }
}

/** Linha de botões com o mesmo peso (ex.: ENVIAR | AGORA NÃO). */
@Composable
fun HudButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** Barrinhas que dançam enquanto o microfone está aberto. */
@Composable
fun HudWaveform(active: Boolean, modifier: Modifier = Modifier, bars: Int = 9) {
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "wavePhase"
    )
    val barColor = if (active) HudColors.Cyan else HudColors.CyanDim

    Canvas(
        modifier
            .height(28.dp)
            .width((bars * 8).dp)
    ) {
        val barWidth = 4.dp.toPx()
        val gap = 4.dp.toPx()
        for (i in 0 until bars) {
            val level = if (active) {
                val angle = phase * 2f * PI.toFloat() + i * 0.7f
                0.25f + 0.75f * abs(sin(angle))
            } else {
                0.14f
            }
            val barHeight = size.height * level
            drawRoundRect(
                color = barColor,
                topLeft = Offset(i * (barWidth + gap), (size.height - barHeight) / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f)
            )
        }
    }
}

/** Barra de progresso fina com brilho (volume, chance de chuva, bateria...). */
@Composable
fun HudProgressBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = HudColors.Cyan,
) {
    val f = fraction.coerceIn(0f, 1f)
    Canvas(
        modifier
            .fillMaxWidth()
            .height(8.dp)
    ) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(color = color.copy(alpha = 0.15f), cornerRadius = radius)
        if (f > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(listOf(color.copy(alpha = 0.55f), color)),
                size = Size(size.width * f, size.height),
                cornerRadius = radius
            )
        }
    }
}

/** Par "RÓTULO  valor" usado nos chips de status. */
@Composable
fun HudStat(label: String, value: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(HudColors.Cyan.copy(alpha = 0.07f), shape)
            .border(1.dp, HudColors.Cyan.copy(alpha = 0.25f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(label, style = HudText.small, color = HudColors.TextDim)
        Text(value, style = HudText.title, color = HudColors.TextPrimary)
    }
}

/**
 * Fundo das telas do app: preto-azulado com brilho ciano no topo e uma grade técnica
 * bem discreta (estilo mesa de comando).
 */
@Composable
fun HudBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(HudColors.Background)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(Color(0x3300E5FF), Color.Transparent),
                        center = Offset(size.width / 2f, 0f),
                        radius = size.width * 1.1f
                    )
                )
                val step = 36.dp.toPx()
                val gridColor = Color(0x0F00E5FF)
                var x = 0f
                while (x < size.width) {
                    drawLine(gridColor, Offset(x, 0f), Offset(x, size.height))
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(gridColor, Offset(0f, y), Offset(size.width, y))
                    y += step
                }
            },
        content = content
    )
}
