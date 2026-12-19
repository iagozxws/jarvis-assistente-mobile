package com.jarvis.assistant.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.actions.AppPermission
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.service.JarvisServiceState
import com.jarvis.assistant.service.JarvisStatus
import com.jarvis.assistant.ui.theme.HudColors
import com.jarvis.assistant.ui.theme.HudText
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tela principal: status do serviço, ligar/desligar a escuta, teste rápido da rotina,
 * aviso de permissões pendentes e acesso às configurações.
 */
@Composable
fun MainScreen(
    state: JarvisServiceState,
    settings: JarvisSettings,
    missingPermissions: List<AppPermission>,
    onToggleListening: () -> Unit,
    onTestRoutine: () -> Unit,
    onOpenSettings: () -> Unit,
    onGrantPermissions: () -> Unit,
) {
    HudBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TitleBlock()
            StatusPanel(state, settings)
            ActionButtons(state, onToggleListening, onTestRoutine, onOpenSettings)

            if (missingPermissions.isNotEmpty()) {
                PermissionBanner(missingPermissions, onGrantPermissions)
            }
            SetupChecklist(settings)
        }
    }
}

// ======================================================================
@Composable
private fun TitleBlock() {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulsingDot()
            Spacer(Modifier.width(10.dp))
            Text("SISTEMA ONLINE", style = HudText.label, color = HudColors.Cyan)
        }
        Spacer(Modifier.size(6.dp))
        Text("JARVIS", style = HudText.display, color = HudColors.TextPrimary)
        Text(
            "ASSISTENTE PESSOAL  ·  v${BuildConfig.VERSION_NAME}",
            style = HudText.small,
            color = HudColors.TextDim
        )
    }
}

// ======================================================================
@Composable
private fun StatusPanel(state: JarvisServiceState, settings: JarvisSettings) {
    val (title, color) = when (state.status) {
        JarvisStatus.OFF -> "INATIVO" to HudColors.TextDim
        JarvisStatus.STARTING -> "INICIANDO" to HudColors.Warning
        JarvisStatus.LISTENING -> "ATIVO" to HudColors.Cyan
        JarvisStatus.ROUTINE -> "EM ROTINA" to HudColors.Success
        JarvisStatus.ERROR -> "ERRO" to HudColors.Danger
    }
    val detail = when (state.status) {
        JarvisStatus.OFF -> "A escuta está desligada."
        JarvisStatus.STARTING -> state.message ?: "Carregando o modelo de voz…"
        JarvisStatus.LISTENING -> "Ouvindo \"${settings.wakeWord}\". Pode apagar a tela."
        JarvisStatus.ROUTINE -> "A rotina matinal está em andamento."
        JarvisStatus.ERROR -> state.message ?: "Algo deu errado."
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel()
            .hudBrackets()
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Reactor(state.status, color)
        Text(title, style = HudText.title.copy(letterSpacing = 6.sp), color = color)
        Text(detail, style = HudText.body, color = HudColors.TextDim, textAlign = TextAlign.Center)
    }
}

/** O "reator": anéis giratórios que aceleram quando o Jarvis está trabalhando. */
@Composable
private fun Reactor(status: JarvisStatus, color: Color) {
    val busy = status == JarvisStatus.ROUTINE || status == JarvisStatus.STARTING
    val alive = status != JarvisStatus.OFF

    val transition = rememberInfiniteTransition(label = "reactor")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(if (busy) 2_500 else 9_000, easing = LinearEasing)),
        label = "spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    Canvas(Modifier.size(168.dp)) {
        val c = center
        val r = size.minDimension / 2f
        val ringAlpha = if (alive) 1f else 0.45f

        // anel externo
        drawCircle(color.copy(alpha = 0.30f * ringAlpha), radius = r * 0.98f, center = c, style = Stroke(2.dp.toPx()))

        // marcações de escala (giram devagar)
        rotate(spin, pivot = c) {
            val count = 48
            for (i in 0 until count) {
                val a = i * (2f * PI.toFloat() / count)
                val len = if (i % 4 == 0) 10.dp.toPx() else 5.dp.toPx()
                val outer = r * 0.92f
                drawLine(
                    color.copy(alpha = 0.55f * ringAlpha),
                    Offset(c.x + cos(a) * (outer - len), c.y + sin(a) * (outer - len)),
                    Offset(c.x + cos(a) * outer, c.y + sin(a) * outer),
                    strokeWidth = 1.5.dp.toPx()
                )
            }
        }

        // arcos em sentido contrário
        rotate(-spin * 1.6f, pivot = c) {
            val inset = r * 0.30f
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            for (start in listOf(0f, 120f, 240f)) {
                drawArc(
                    color = color.copy(alpha = ringAlpha),
                    startAngle = start,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        // núcleo pulsante
        val glow = if (alive) pulse else 0.25f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = 0.85f * glow), Color.Transparent),
                center = c,
                radius = r * 0.5f
            ),
            radius = r * 0.5f,
            center = c
        )
        drawCircle(color.copy(alpha = if (alive) 1f else 0.5f), radius = r * 0.14f, center = c)
    }
}

// ======================================================================
@Composable
private fun ActionButtons(
    state: JarvisServiceState,
    onToggleListening: () -> Unit,
    onTestRoutine: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val listening = state.status == JarvisStatus.LISTENING ||
        state.status == JarvisStatus.STARTING ||
        state.status == JarvisStatus.ROUTINE
    val inRoutine = state.status == JarvisStatus.ROUTINE

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HudButton(
            text = if (listening) "DESLIGAR ESCUTA" else "LIGAR ESCUTA",
            onClick = onToggleListening,
            modifier = Modifier.fillMaxWidth(),
            filled = !listening
        )
        HudButton(
            text = if (inRoutine) "ROTINA EM ANDAMENTO…" else "TESTE RÁPIDO DA ROTINA",
            onClick = if (inRoutine) ({}) else onTestRoutine,
            modifier = Modifier.fillMaxWidth(),
            filled = false
        )
        HudButton(
            text = "CONFIGURAÇÕES",
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth(),
            filled = false
        )
    }
}

// ======================================================================
@Composable
private fun PermissionBanner(missing: List<AppPermission>, onGrant: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(corner = 16.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("PERMISSÕES PENDENTES", style = HudText.label, color = HudColors.Warning)
        Text(
            missing.joinToString(" · ") { it.title },
            style = HudText.body,
            color = HudColors.TextPrimary
        )
        Text(
            "Sem elas o Jarvis não consegue ouvir, aparecer por cima dos apps ou continuar ativo com a tela apagada.",
            style = HudText.small,
            color = HudColors.TextDim
        )
        HudButton("CONCEDER PERMISSÕES", onGrant, Modifier.fillMaxWidth())
    }
}

// ======================================================================
@Composable
private fun SetupChecklist(settings: JarvisSettings) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(corner = 16.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("CONFIGURAÇÃO", style = HudText.label, color = HudColors.Cyan)
        ChecklistRow("Modelo de voz (Vosk)", settings.hasVoskModel, settings.voskModelName)
        ChecklistRow("IA local (.gguf)", settings.hasAiModel, settings.aiModelName)
        ChecklistRow("Música de abertura", settings.hasMusic, settings.musicName)
        ChecklistRow("Contato favorito", settings.hasFavoriteContact, settings.favoriteName)
        ChecklistRow("Cidade do clima", settings.weatherCity.isNotBlank(), settings.weatherCity)
    }
}

@Composable
private fun ChecklistRow(label: String, ok: Boolean, detail: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(8.dp)) {
            drawCircle(if (ok) HudColors.Success else HudColors.Warning)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = HudText.body, color = HudColors.TextPrimary)
            if (ok && detail.isNotBlank()) {
                Text(detail, style = HudText.small, color = HudColors.TextDim, maxLines = 1)
            }
        }
        Text(
            if (ok) "OK" else "PENDENTE",
            style = HudText.small,
            color = if (ok) HudColors.Success else HudColors.Warning
        )
    }
}
