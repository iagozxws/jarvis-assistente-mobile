package com.jarvis.assistant.overlay

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.data.WeatherKind
import com.jarvis.assistant.data.WeatherReport
import com.jarvis.assistant.ui.HudButton
import com.jarvis.assistant.ui.HudButtonRow
import com.jarvis.assistant.ui.HudHeader
import com.jarvis.assistant.ui.HudProgressBar
import com.jarvis.assistant.ui.HudStat
import com.jarvis.assistant.ui.HudWaveform
import com.jarvis.assistant.ui.PulsingDot
import com.jarvis.assistant.ui.glassPanel
import com.jarvis.assistant.ui.hudBrackets
import com.jarvis.assistant.ui.hudScanLine
import com.jarvis.assistant.ui.theme.HudColors
import com.jarvis.assistant.ui.theme.HudText
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Raiz do overlay: painel de vidro com cantoneiras HUD, scanner animado e o card do
 * passo atual. Quando o passo muda, o card antigo some e o novo desliza de cima.
 */
@Composable
fun HudOverlay(state: OverlayUiState, onAction: (HudAction) -> Unit) {
    val card = state.card ?: return

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .glassPanel()
                .hudBrackets()
                .hudScanLine()
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            AnimatedContent(
                targetState = card,
                contentKey = { it::class },
                transitionSpec = {
                    (fadeIn(tween(350)) + slideInVertically(tween(350)) { -it / 5 }) togetherWith
                        fadeOut(tween(200))
                },
                label = "hudCard"
            ) { c ->
                Column {
                    CardBody(c, state, onAction)
                    ListeningFooter(state)
                }
            }
        }
    }
}

@Composable
private fun CardBody(card: HudCard, state: OverlayUiState, onAction: (HudAction) -> Unit) {
    val close = { onAction(HudAction.CLOSE) }
    when (card) {
        is HudCard.Music -> MusicCard(card, state, close, onAction)
        is HudCard.Greeting -> GreetingCard(card, state, close)
        is HudCard.Weather -> WeatherCard(card, state, close)
        is HudCard.Message -> MessageCard(card, state, close, onAction)
        is HudCard.Agenda -> AgendaCard(card, state, close, onAction)
        is HudCard.Alarm -> AlarmCard(card, state, close, onAction)
        is HudCard.Assistant -> AssistantCard(card, state, close, onAction)
    }
}

// ======================================================================
// Rodapé comum: microfone aberto + o que o Jarvis está ouvindo
// ======================================================================
@Composable
private fun ListeningFooter(state: OverlayUiState) {
    if (!state.listening) return
    Spacer(Modifier.size(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HudWaveform(active = true)
        Spacer(Modifier.width(12.dp))
        Text(
            text = state.heard.ifBlank { "Ouvindo…" },
            style = HudText.small,
            color = if (state.heard.isBlank()) HudColors.TextDim else HudColors.CyanSoft,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

// ======================================================================
// Passo 1: música
// ======================================================================
@Composable
private fun MusicCard(card: HudCard.Music, state: OverlayUiState, onClose: () -> Unit, onAction: (HudAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader("MÚSICA DE ABERTURA", state.stepLabel, onClose)
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudWaveform(active = true, bars = 7)
            Spacer(Modifier.width(14.dp))
            Text(
                card.trackName,
                style = HudText.title,
                color = HudColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("VOLUME", style = HudText.small, color = HudColors.TextDim)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) { HudProgressBar(card.volume) }
            Spacer(Modifier.width(10.dp))
            Text("${(card.volume * 100).roundToInt()}%", style = HudText.small, color = HudColors.CyanSoft)
        }
        if (card.secondsLeft > 0) {
            Text(
                "O Jarvis entra em ${card.secondsLeft}s",
                style = HudText.small,
                color = HudColors.TextDim
            )
        }
        HudButtonRow {
            HudButton("PULAR MÚSICA", { onAction(HudAction.SKIP) }, Modifier.weight(1f), filled = false)
        }
    }
}

// ======================================================================
// Passo 2: saudação
// ======================================================================
@Composable
private fun GreetingCard(card: HudCard.Greeting, state: OverlayUiState, onClose: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader(card.greeting.uppercase(), state.stepLabel, onClose)
        Text(card.time, style = HudText.display, color = HudColors.TextPrimary)
        Text(card.date, style = HudText.body, color = HudColors.TextDim)

        val s = card.status
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudStat("BATERIA", "${s.batteryPercent}%" + if (s.charging) " ⚡" else "", Modifier.weight(1f))
            HudStat("REDE", s.network, Modifier.weight(1f))
            HudStat("RAM LIVRE", "${s.freeRamPercent}%", Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(color = HudColors.Success)
            Spacer(Modifier.width(8.dp))
            Text("TODOS OS SISTEMAS OPERANTES", style = HudText.small, color = HudColors.Success)
        }
    }
}

// ======================================================================
// Passo 3: clima
// ======================================================================
@Composable
private fun WeatherCard(card: HudCard.Weather, state: OverlayUiState, onClose: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val where = card.city.trim().ifEmpty { "SUA REGIÃO" }.uppercase()
        HudHeader("CLIMA · $where", state.stepLabel, onClose)

        val report = card.report
        when {
            card.loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot()
                Spacer(Modifier.width(10.dp))
                Text("CONSULTANDO PREVISÃO…", style = HudText.small, color = HudColors.CyanSoft)
            }
            card.error != null -> Text(card.error, style = HudText.body, color = HudColors.Danger)
            report != null -> WeatherDetails(report)
        }
    }
}

@Composable
private fun WeatherDetails(report: WeatherReport) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        WeatherIcon(report.kind, report.isDay)
        Spacer(Modifier.width(16.dp))
        Column {
            Text("${report.temperature.roundToInt()}°", style = HudText.display, color = HudColors.TextPrimary)
            Text(report.conditionTitle, style = HudText.body, color = HudColors.CyanSoft)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        HudStat("MÁXIMA", "${report.todayMax.roundToInt()}°", Modifier.weight(1f))
        HudStat("MÍNIMA", "${report.todayMin.roundToInt()}°", Modifier.weight(1f))
    }
    val rain = report.rainProbability
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("CHANCE DE CHUVA", style = HudText.small, color = HudColors.TextDim)
        Spacer(Modifier.weight(1f))
        Text(
            if (rain != null) "$rain%" else "indisponível",
            style = HudText.title,
            color = if (rain != null && rain >= 40) HudColors.Warning else HudColors.TextPrimary
        )
    }
    if (rain != null) {
        HudProgressBar(rain / 100f, color = if (rain >= 40) HudColors.Warning else HudColors.Cyan)
    }
}

// ======================================================================
// Passo 4: mensagem para o contato favorito
// ======================================================================
@Composable
private fun MessageCard(card: HudCard.Message, state: OverlayUiState, onClose: () -> Unit, onAction: (HudAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader("MENSAGEM DE BOM DIA", state.stepLabel, onClose)
        Column {
            Text(card.contactName.ifBlank { "Contato favorito" }, style = HudText.title, color = HudColors.TextPrimary)
            Text(card.phone, style = HudText.small, color = HudColors.TextDim)
        }
        QuoteBox(card.preview)
        StatusLine(
            card.note ?: when (card.phase) {
                Phase.ASKING, Phase.LISTENING -> "Quer enviar essa mensagem?"
                Phase.WORKING -> "Abrindo o app de mensagens…"
                Phase.DONE -> "Pronto! Toque em enviar no app."
                Phase.SKIPPED -> "Mensagem ignorada."
                Phase.ERROR -> "Não consegui abrir o app de mensagens."
            },
            card.phase
        )
        if (card.phase == Phase.ASKING) {
            HudButtonRow {
                HudButton("ENVIAR", { onAction(HudAction.YES) }, Modifier.weight(1f))
                HudButton("AGORA NÃO", { onAction(HudAction.NO) }, Modifier.weight(1f), filled = false)
            }
        }
    }
}

// ======================================================================
// Passo 5: agenda
// ======================================================================
@Composable
private fun AgendaCard(card: HudCard.Agenda, state: OverlayUiState, onClose: () -> Unit, onAction: (HudAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader("AGENDA", state.stepLabel, onClose)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudStat("COMPROMISSO", card.title ?: "—", Modifier.weight(2f))
            HudStat("HORÁRIO", card.time ?: "—", Modifier.weight(1f))
        }
        StatusLine(
            card.note ?: when (card.phase) {
                Phase.ASKING -> "Quer marcar algo na agenda hoje?"
                Phase.LISTENING -> "Diga o compromisso e o horário. Ex.: reunião às 15 horas."
                Phase.WORKING -> "Salvando no calendário…"
                Phase.DONE -> "Salvo na agenda ✓"
                Phase.SKIPPED -> "Nada marcado."
                Phase.ERROR -> "Não consegui salvar na agenda."
            },
            card.phase
        )
        QuestionButtons(card.phase, "MARCAR", "NÃO", onAction)
    }
}

// ======================================================================
// Passo 6: alarme
// ======================================================================
@Composable
private fun AlarmCard(card: HudCard.Alarm, state: OverlayUiState, onClose: () -> Unit, onAction: (HudAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader("ALARME", state.stepLabel, onClose)
        Text(card.time ?: "--:--", style = HudText.display, color = HudColors.TextPrimary)
        StatusLine(
            card.note ?: when (card.phase) {
                Phase.ASKING -> "Quer ativar um alarme?"
                Phase.LISTENING -> "Para que horas? Ex.: sete e meia."
                Phase.WORKING -> "Criando o alarme…"
                Phase.DONE -> "Alarme ativado ✓"
                Phase.SKIPPED -> "Nenhum alarme criado."
                Phase.ERROR -> "Não consegui criar o alarme."
            },
            card.phase
        )
        QuestionButtons(card.phase, "ATIVAR", "NÃO", onAction)
    }
}

// ======================================================================
// Passo 7: assistente livre
// ======================================================================
@Composable
private fun AssistantCard(card: HudCard.Assistant, state: OverlayUiState, onClose: () -> Unit, onAction: (HudAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HudHeader("ASSISTENTE · IA LOCAL", state.stepLabel, onClose)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot(color = if (card.phase == AssistantPhase.THINKING) HudColors.Warning else HudColors.Cyan)
            Spacer(Modifier.width(8.dp))
            Text(
                when (card.phase) {
                    AssistantPhase.LISTENING -> "OUVINDO"
                    AssistantPhase.THINKING -> "PENSANDO…"
                    AssistantPhase.SPEAKING -> "FALANDO"
                },
                style = HudText.label,
                color = HudColors.CyanSoft
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!card.userText.isNullOrBlank()) {
                Text("VOCÊ", style = HudText.small, color = HudColors.TextDim)
                Text(card.userText, style = HudText.body, color = HudColors.TextPrimary)
            }
            if (!card.reply.isNullOrBlank()) {
                Text("JARVIS", style = HudText.small, color = HudColors.Cyan)
                Text(card.reply, style = HudText.body, color = HudColors.TextPrimary)
            }
        }
        HudButtonRow {
            HudButton("ENCERRAR", { onAction(HudAction.CLOSE) }, Modifier.weight(1f), filled = false)
        }
    }
}

// ======================================================================
// Peças auxiliares
// ======================================================================
@Composable
private fun QuestionButtons(phase: Phase, yesLabel: String, noLabel: String, onAction: (HudAction) -> Unit) {
    when (phase) {
        Phase.ASKING -> HudButtonRow {
            HudButton(yesLabel, { onAction(HudAction.YES) }, Modifier.weight(1f))
            HudButton(noLabel, { onAction(HudAction.NO) }, Modifier.weight(1f), filled = false)
        }
        Phase.LISTENING -> HudButtonRow {
            HudButton("PULAR", { onAction(HudAction.SKIP) }, Modifier.weight(1f), filled = false)
        }
        else -> Unit
    }
}

@Composable
private fun StatusLine(text: String, phase: Phase) {
    val color = when (phase) {
        Phase.DONE -> HudColors.Success
        Phase.ERROR -> HudColors.Danger
        Phase.SKIPPED -> HudColors.TextDim
        else -> HudColors.CyanSoft
    }
    Text(text, style = HudText.body, color = color)
}

@Composable
private fun QuoteBox(text: String) {
    val shape = RoundedCornerShape(12.dp)
    Text(
        text = "“$text”",
        style = HudText.body,
        color = HudColors.TextPrimary,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(HudColors.Cyan.copy(alpha = 0.06f), shape)
            .border(1.dp, HudColors.Cyan.copy(alpha = 0.2f), shape)
            .padding(12.dp)
    )
}

// ======================================================================
// Ícones do clima desenhados em traço (sem dependência de pacote de ícones)
// ======================================================================
private val LineColor = HudColors.CyanSoft
private val SunColor = Color(0xFFFFD54F)
private val BoltColor = Color(0xFFFFD54F)

@Composable
fun WeatherIcon(kind: WeatherKind, isDay: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(76.dp)) { drawWeather(kind, isDay) }
}

private fun DrawScope.drawWeather(kind: WeatherKind, isDay: Boolean) {
    val s = size.minDimension
    val stroke = Stroke(width = s * 0.045f, cap = StrokeCap.Round, join = StrokeJoin.Round)

    when (kind) {
        WeatherKind.CLEAR -> {
            if (isDay) drawSun(Offset(s * 0.5f, s * 0.5f), s * 0.19f, stroke)
            else drawMoon(Offset(s * 0.5f, s * 0.5f), s * 0.28f, stroke)
        }
        WeatherKind.PARTLY_CLOUDY -> {
            if (isDay) drawSun(Offset(s * 0.34f, s * 0.34f), s * 0.12f, stroke)
            else drawMoon(Offset(s * 0.34f, s * 0.34f), s * 0.17f, stroke)
            drawCloud(s, stroke, dx = s * 0.08f, dy = s * 0.10f, k = 0.86f)
        }
        WeatherKind.CLOUDY -> drawCloud(s, stroke, dx = 0f, dy = s * 0.05f, k = 1f)
        WeatherKind.FOG -> {
            drawCloud(s, stroke, dx = s * 0.05f, dy = -s * 0.04f, k = 0.9f)
            for (i in 0..2) {
                val y = s * (0.72f + i * 0.09f)
                drawLine(LineColor, Offset(s * 0.22f, y), Offset(s * 0.78f, y), stroke.width, StrokeCap.Round)
            }
        }
        WeatherKind.DRIZZLE -> {
            drawCloud(s, stroke, dx = s * 0.05f, dy = -s * 0.04f, k = 0.9f)
            for (x in listOf(0.36f, 0.52f, 0.68f)) {
                drawLine(HudColors.Cyan, Offset(s * x, s * 0.74f), Offset(s * (x - 0.02f), s * 0.80f), stroke.width, StrokeCap.Round)
            }
        }
        WeatherKind.RAIN -> {
            drawCloud(s, stroke, dx = s * 0.05f, dy = -s * 0.04f, k = 0.9f)
            for (x in listOf(0.34f, 0.5f, 0.66f)) {
                drawLine(HudColors.Cyan, Offset(s * x, s * 0.72f), Offset(s * (x - 0.06f), s * 0.90f), stroke.width, StrokeCap.Round)
            }
        }
        WeatherKind.SNOW -> {
            drawCloud(s, stroke, dx = s * 0.05f, dy = -s * 0.04f, k = 0.9f)
            for (x in listOf(0.34f, 0.5f, 0.66f)) {
                drawCircle(LineColor, radius = s * 0.025f, center = Offset(s * x, s * 0.78f))
                drawCircle(LineColor, radius = s * 0.025f, center = Offset(s * (x - 0.05f), s * 0.90f))
            }
        }
        WeatherKind.THUNDERSTORM -> {
            drawCloud(s, stroke, dx = s * 0.05f, dy = -s * 0.04f, k = 0.9f)
            val bolt = Path().apply {
                moveTo(s * 0.56f, s * 0.62f)
                lineTo(s * 0.44f, s * 0.80f)
                lineTo(s * 0.54f, s * 0.80f)
                lineTo(s * 0.46f, s * 0.96f)
            }
            drawPath(bolt, color = BoltColor, style = stroke)
        }
    }
}

private fun DrawScope.drawSun(center: Offset, radius: Float, stroke: Stroke) {
    drawCircle(SunColor, radius = radius, center = center, style = stroke)
    for (i in 0 until 8) {
        val a = i * (PI / 4).toFloat()
        val inner = radius * 1.45f
        val outer = radius * 1.85f
        drawLine(
            SunColor,
            Offset(center.x + cos(a) * inner, center.y + sin(a) * inner),
            Offset(center.x + cos(a) * outer, center.y + sin(a) * outer),
            stroke.width,
            StrokeCap.Round
        )
    }
}

private fun DrawScope.drawMoon(center: Offset, radius: Float, stroke: Stroke) {
    val disc = Path().apply { addOval(Rect(center, radius)) }
    val bite = Path().apply {
        addOval(Rect(Offset(center.x + radius * 0.55f, center.y - radius * 0.35f), radius * 0.85f))
    }
    val crescent = Path.combine(PathOperation.Difference, disc, bite)
    drawPath(crescent, color = LineColor, style = stroke)
}

private fun DrawScope.drawCloud(s: Float, stroke: Stroke, dx: Float, dy: Float, k: Float) {
    fun circle(cx: Float, cy: Float, r: Float): Path = Path().apply {
        addOval(Rect(Offset(dx + cx * s * k, dy + cy * s * k), r * s * k))
    }

    val base = Path().apply {
        addRoundRect(
            RoundRect(
                Rect(dx + 0.18f * s * k, dy + 0.54f * s * k, dx + 0.86f * s * k, dy + 0.74f * s * k),
                CornerRadius(0.10f * s * k)
            )
        )
    }
    var cloud = Path.combine(PathOperation.Union, base, circle(0.34f, 0.56f, 0.15f))
    cloud = Path.combine(PathOperation.Union, cloud, circle(0.54f, 0.44f, 0.20f))
    cloud = Path.combine(PathOperation.Union, cloud, circle(0.72f, 0.58f, 0.14f))

    drawPath(cloud, color = HudColors.Cyan.copy(alpha = 0.10f))
    drawPath(cloud, color = LineColor, style = stroke)
}
