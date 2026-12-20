package com.jarvis.assistant.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.actions.AppPermission
import com.jarvis.assistant.actions.PermissionHelper
import com.jarvis.assistant.actions.XiaomiHelper
import com.jarvis.assistant.data.GeoResult
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.MessageChannel
import com.jarvis.assistant.data.WeatherApi
import com.jarvis.assistant.service.JarvisServiceState
import com.jarvis.assistant.service.JarvisStatus
import com.jarvis.assistant.ui.theme.HudColors
import com.jarvis.assistant.ui.theme.HudText
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext                       // ← NOVO
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.jarvis.assistant.data.MessageChannel
import com.jarvis.assistant.data.WeatherApi
import com.jarvis.assistant.service.JarvisNotificationListener         // ← NOVO
import com.jarvis.assistant.service.JarvisServiceState
import com.jarvis.assistant.service.JarvisStatus
import com.jarvis.assistant.ui.theme.HudColors
import com.jarvis.assistant.ui.theme.HudText
import kotlinx.coroutines.delay                                        // ← NOVO
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** Textos usados pela MainActivity em ImportUiState.label (identificam qual cópia está rodando). */
private const val IMPORT_LABEL_AI = "IA local"
private const val IMPORT_LABEL_VOSK = "Modelo de voz"

/**
 * Painel de configurações. Tudo é salvo na hora (Preferences DataStore) por
 * [SettingsActions.onUpdate]; não existe botão "salvar".
 */
@Composable
fun SettingsScreen(
    settings: JarvisSettings,
    serviceState: JarvisServiceState,
    missingPermissions: List<AppPermission>,
    importState: ImportUiState,
    actions: SettingsActions,
) {
    HudBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            TopBar(actions)

            if (importState.error != null) {
                Text(importState.error, style = HudText.body, color = HudColors.Danger)
            }

            ListeningSection(settings, serviceState, importState, actions)
            VoiceSection(settings, actions)
            PermissionsSection(missingPermissions, actions)
            NotificationAccessSection()
            XiaomiSection(actions)
            MusicSection(settings, actions)
            WeatherSection(settings, actions)
            ContactSection(settings, actions)
            AiSection(settings, importState, actions)

            Spacer(Modifier.size(24.dp))
        }
    }
}

// ======================================================================
// Estrutura
// ======================================================================
@Composable
private fun TopBar(actions: SettingsActions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "‹ VOLTAR",
            style = HudText.button,
            color = HudColors.Cyan,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { actions.onBack() }
                .padding(horizontal = 10.dp, vertical = 8.dp)
        )
        Spacer(Modifier.weight(1f))
        Text("CONFIGURAÇÕES", style = HudText.label, color = HudColors.TextDim)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(corner = 16.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, style = HudText.label, color = HudColors.Cyan)
        content()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = HudText.small, color = HudColors.TextDim)
}

// ======================================================================
// Escuta
// ======================================================================
@Composable
private fun ListeningSection(
    settings: JarvisSettings,
    serviceState: JarvisServiceState,
    importState: ImportUiState,
    actions: SettingsActions,
) {
    val listening = serviceState.status == JarvisStatus.LISTENING ||
        serviceState.status == JarvisStatus.STARTING ||
        serviceState.status == JarvisStatus.ROUTINE

    Section("ESCUTA") {
        SwitchRow(
            title = "Escuta com a tela apagada",
            description = if (listening) "Ativa: o Jarvis está ouvindo em segundo plano." else "Desligada.",
            checked = listening,
            onChange = { actions.onToggleListening() }
        )
        if (serviceState.status == JarvisStatus.ERROR && serviceState.message != null) {
            Text(serviceState.message, style = HudText.body, color = HudColors.Danger)
        }

        SettingTextField(
            label = "Palavra de ativação",
            value = settings.wakeWord,
            commitOnBlur = true,
            onCommit = { text -> actions.onUpdate { it.copy(wakeWord = text) } }
        )
        Hint("Padrão: Jarvis. Palavras com duas ou mais sílabas e sons bem marcados são reconhecidas melhor.")

        Text("MODELO DE VOZ (VOSK)", style = HudText.small, color = HudColors.TextDim)
        Text(
            settings.voskModelName.ifBlank { "Nenhum modelo escolhido" },
            style = HudText.body,
            color = if (settings.hasVoskModel) HudColors.TextPrimary else HudColors.Warning
        )
        ImportProgress(importState, IMPORT_LABEL_VOSK)
        HudButtonRow {
            HudButton("ESCOLHER PASTA", { actions.onPickVoskFolder() }, Modifier.weight(1f), filled = false)
            HudButton("ESCOLHER .ZIP", { actions.onPickVoskZip() }, Modifier.weight(1f), filled = false)
        }
        Hint("Use o vosk-model-small-pt-0.3: a pasta já descompactada ou o próprio .zip (mais fácil no celular).")
    }
}

// ======================================================================
// Voz
// ======================================================================
@Composable
private fun VoiceSection(settings: JarvisSettings, actions: SettingsActions) {
    Section("VOZ") {
        SliderRow(
            label = "Velocidade",
            valueText = String.format(Locale.US, "%.1fx", settings.voiceRate),
            value = settings.voiceRate,
            range = 0.5f..2.0f,
            onCommit = { v -> actions.onUpdate { it.copy(voiceRate = v) } }
        )
        SliderRow(
            label = "Tom",
            valueText = String.format(Locale.US, "%.1f", settings.voicePitch),
            value = settings.voicePitch,
            range = 0.5f..2.0f,
            onCommit = { v -> actions.onUpdate { it.copy(voicePitch = v) } }
        )
        Hint("A voz é a do Android (Text-to-Speech). Se soar em outro idioma, instale a voz em português nos ajustes de idioma do celular.")
    }
}

// ======================================================================
// Permissões
// ======================================================================
@Composable
private fun PermissionsSection(missing: List<AppPermission>, actions: SettingsActions) {
    Section("PERMISSÕES") {
        for (permission in AppPermission.values()) {
            val ok = permission !in missing
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(permission.title, style = HudText.body, color = HudColors.TextPrimary)
                    Text(permission.reason, style = HudText.small, color = HudColors.TextDim)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    if (ok) "OK" else "PENDENTE",
                    style = HudText.small,
                    color = if (ok) HudColors.Success else HudColors.Warning
                )
            }
        }
        HudButton(
            text = if (missing.isEmpty()) "TODAS CONCEDIDAS ✓" else "CONCEDER TODAS",
            onClick = { if (missing.isNotEmpty()) actions.onGrantPermissions() },
            modifier = Modifier.fillMaxWidth(),
            filled = missing.isNotEmpty()
        )
        HudButton(
            text = "ABRIR AJUSTES DO APP",
            onClick = { actions.onOpenAppSettings() },
            modifier = Modifier.fillMaxWidth(),
            filled = false
        )
    }
}

// ↓↓↓ COLE A PARTIR DAQUI 
// ======================================================================
// Leitor de notificações (modo assistente: "ler notificações")
// ======================================================================
@Composable
private fun NotificationAccessSection() {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(JarvisNotificationListener.isAccessGranted(context)) }

    // O app não é avisado quando você volta da tela do sistema: reavalia a cada segundo.
    LaunchedEffect(Unit) {
        while (true) {
            granted = JarvisNotificationListener.isAccessGranted(context)
            delay(1_000)
        }
    }

    Section("LEITOR DE NOTIFICAÇÕES") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Acesso a notificações", style = HudText.body, color = HudColors.TextPrimary)
                Text(
                    "Deixa o Jarvis ler em voz alta as últimas notificações.",
                    style = HudText.small,
                    color = HudColors.TextDim
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                if (granted) "OK" else "PENDENTE",
                style = HudText.small,
                color = if (granted) HudColors.Success else HudColors.Warning
            )
        }
        HudButton(
            text = "ABRIR ACESSO A NOTIFICAÇÕES",
            onClick = { JarvisNotificationListener.openAccessSettings(context) },
            modifier = Modifier.fillMaxWidth(),
            filled = !granted
        )
        Hint("No modo assistente diga \"ler notificações\". Só as 15 mais recentes ficam na memória do celular, e saem da lista depois de lidas.")
        Hint("Se o Android avisar \"Configuração restrita\": Informações do app > menu ⋮ > \"Permitir configurações restritas\", e tente de novo.")
    }
}
// ↑↑↑ ATÉ AQUI 
// ======================================================================
// Xiaomi / Redmi (HyperOS)
// ======================================================================
@Composable
private fun XiaomiSection(actions: SettingsActions) {
    Section("XIAOMI / REDMI (HYPEROS)") {
        if (!XiaomiHelper.isXiaomiFamily) {
            Hint("Este aparelho não parece ser Xiaomi: os atalhos abaixo podem abrir a tela padrão do Android.")
        }
        Text(
            "O HyperOS encerra apps em segundo plano quando a tela apaga. Para o Jarvis continuar ouvindo:",
            style = HudText.body,
            color = HudColors.TextPrimary
        )
        HudButton("1 · INÍCIO AUTOMÁTICO", { actions.onOpenAutostart() }, Modifier.fillMaxWidth(), filled = false)
        Hint("Ative o Jarvis Assistant na lista.")
        HudButton("2 · ECONOMIA DE BATERIA", { actions.onOpenBatterySaver() }, Modifier.fillMaxWidth(), filled = false)
        Hint("Escolha \"Sem restrições\".")
        HudButton("3 · POP-UPS EM SEGUNDO PLANO", { actions.onOpenBackgroundPopups() }, Modifier.fillMaxWidth(), filled = false)
        Hint("Permita \"Exibir pop-ups durante execução em segundo plano\": sem isso o sistema bloqueia a abertura do WhatsApp, da agenda e do alarme.")
        Text(
            "4 · Na tela de apps recentes, toque no ícone do Jarvis e escolha \"Bloquear\" (cadeado).",
            style = HudText.small,
            color = HudColors.CyanSoft
        )
    }
}

// ======================================================================
// Música
// ======================================================================
@Composable
private fun MusicSection(settings: JarvisSettings, actions: SettingsActions) {
    Section("MÚSICA DE ABERTURA") {
        Text(
            settings.musicName.ifBlank { "Nenhum arquivo escolhido" },
            style = HudText.body,
            color = if (settings.hasMusic) HudColors.TextPrimary else HudColors.Warning
        )
        HudButton("ESCOLHER ARQUIVO MP3", { actions.onPickMusic() }, Modifier.fillMaxWidth(), filled = false)
        SliderRow(
            label = "Segundos de música antes de o Jarvis falar",
            valueText = "${settings.musicLeadSeconds}s",
            value = settings.musicLeadSeconds.toFloat(),
            range = 0f..120f,
            onCommit = { v -> actions.onUpdate { it.copy(musicLeadSeconds = v.roundToInt()) } }
        )
        Hint("Com 0 segundos a música é ignorada. No fim do tempo ela some com fade-out.")
        SliderRow(
            label = "Volume da música",
            valueText = "${(settings.musicVolume * 100).roundToInt()}%",
            value = settings.musicVolume,
            range = 0f..1f,
            onCommit = { v -> actions.onUpdate { it.copy(musicVolume = v) } }
        )
    }
}

// ======================================================================
// Clima
// ======================================================================
@Composable
private fun WeatherSection(settings: JarvisSettings, actions: SettingsActions) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var cityText by remember { mutableStateOf(settings.weatherCity) }
    var results by remember { mutableStateOf<List<GeoResult>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchMessage by remember { mutableStateOf<String?>(null) }

    Section("CLIMA (OPEN-METEO)") {
        SettingTextField(
            label = "Cidade",
            value = settings.weatherCity,
            onCommit = { text ->
                cityText = text
                actions.onUpdate { it.copy(weatherCity = text) }
            }
        )
        HudButton(
            text = if (searching) "BUSCANDO…" else "BUSCAR COORDENADAS DA CIDADE",
            onClick = {
                if (!searching) {
                    focus.clearFocus()
                    scope.launch {
                        searching = true
                        searchMessage = null
                        WeatherApi.searchCity(cityText).fold(
                            onSuccess = { found ->
                                results = found
                                if (found.isEmpty()) searchMessage = "Nenhuma cidade encontrada."
                            },
                            onFailure = {
                                results = emptyList()
                                searchMessage = "Sem conexão com o serviço de busca."
                            }
                        )
                        searching = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            filled = false
        )
        searchMessage?.let { Text(it, style = HudText.small, color = HudColors.Warning) }

        for (city in results) {
            Text(
                city.label,
                style = HudText.body,
                color = HudColors.CyanSoft,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HudColors.Cyan.copy(alpha = 0.06f))
                    .clickable {
                        focus.clearFocus()
                        cityText = city.name
                        actions.onUpdate {
                            it.copy(weatherCity = city.name, latitude = city.latitude, longitude = city.longitude)
                        }
                        results = emptyList()
                    }
                    .padding(12.dp)
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingTextField(
                label = "Latitude",
                value = String.format(Locale.US, "%.4f", settings.latitude),
                modifier = Modifier.weight(1f),
                keyboardType = KeyboardType.Decimal,
                commitOnBlur = true,
                onCommit = { text ->
                    val v = text.replace(',', '.').toDoubleOrNull()
                    if (v != null && v in -90.0..90.0) actions.onUpdate { it.copy(latitude = v) }
                }
            )
            SettingTextField(
                label = "Longitude",
                value = String.format(Locale.US, "%.4f", settings.longitude),
                modifier = Modifier.weight(1f),
                keyboardType = KeyboardType.Decimal,
                commitOnBlur = true,
                onCommit = { text ->
                    val v = text.replace(',', '.').toDoubleOrNull()
                    if (v != null && v in -180.0..180.0) actions.onUpdate { it.copy(longitude = v) }
                }
            )
        }
        Hint("Digite a cidade e toque em buscar para preencher as coordenadas sozinho, ou digite as coordenadas à mão.")
    }
}

// ======================================================================
// Contato favorito
// ======================================================================
@Composable
private fun ContactSection(settings: JarvisSettings, actions: SettingsActions) {
    Section("CONTATO FAVORITO") {
        SettingTextField(
            label = "Nome",
            value = settings.favoriteName,
            onCommit = { text -> actions.onUpdate { it.copy(favoriteName = text) } }
        )
        SettingTextField(
            label = "Telefone (com DDD)",
            value = settings.favoritePhone,
            keyboardType = KeyboardType.Phone,
            onCommit = { text -> actions.onUpdate { it.copy(favoritePhone = text) } }
        )
        SettingTextField(
            label = "Mensagem de bom dia",
            value = settings.goodMorningText,
            singleLine = false,
            minLines = 2,
            onCommit = { text -> actions.onUpdate { it.copy(goodMorningText = text) } }
        )
        Text("ENVIAR PELO", style = HudText.small, color = HudColors.TextDim)
        HudButtonRow {
            HudButton(
                "WHATSAPP",
                { actions.onUpdate { it.copy(messageChannel = MessageChannel.WHATSAPP) } },
                Modifier.weight(1f),
                filled = settings.messageChannel == MessageChannel.WHATSAPP
            )
            HudButton(
                "SMS",
                { actions.onUpdate { it.copy(messageChannel = MessageChannel.SMS) } },
                Modifier.weight(1f),
                filled = settings.messageChannel == MessageChannel.SMS
            )
        }
        Hint("O app abre a conversa com a mensagem pronta; você só toca em enviar.")
    }
}

// ======================================================================
// IA local
// ======================================================================
@Composable
private fun AiSection(settings: JarvisSettings, importState: ImportUiState, actions: SettingsActions) {
    val focus = LocalFocusManager.current

    Section("IA LOCAL (LLAMA.CPP)") {
        Text("MODELO (.GGUF)", style = HudText.small, color = HudColors.TextDim)
        Text(
            settings.aiModelName.ifBlank { "Nenhum modelo escolhido" },
            style = HudText.body,
            color = if (settings.hasAiModel) HudColors.TextPrimary else HudColors.Warning
        )
        ImportProgress(importState, IMPORT_LABEL_AI)
        HudButton("ESCOLHER ARQUIVO .GGUF", { actions.onPickAiModel() }, Modifier.fillMaxWidth(), filled = false)
        Hint("Ex.: Llama-3.2-3B-Instruct-Q6_K_L.gguf. O arquivo é copiado para a memória do app (~2,7 GB): mantenha o app aberto até terminar; depois você pode apagar o original dos Downloads.")

        SettingTextField(
            label = "System Prompt",
            value = settings.systemPrompt,
            singleLine = false,
            minLines = 4,
            onCommit = { text -> actions.onUpdate { it.copy(systemPrompt = text) } }
        )
        HudButton(
            text = "RESTAURAR PROMPT PADRÃO",
            onClick = {
                focus.clearFocus()
                actions.onUpdate { it.copy(systemPrompt = JarvisSettings.DEFAULT_SYSTEM_PROMPT) }
            },
            modifier = Modifier.fillMaxWidth(),
            filled = false
        )
        SliderRow(
            label = "Tamanho máximo da resposta",
            valueText = "${settings.aiMaxTokens} tokens",
            value = settings.aiMaxTokens.toFloat(),
            range = 32f..1024f,
            onCommit = { v -> actions.onUpdate { it.copy(aiMaxTokens = v.roundToInt()) } }
        )
        SliderRow(
            label = "Criatividade (temperatura)",
            valueText = String.format(Locale.US, "%.2f", settings.aiTemperature),
            value = settings.aiTemperature,
            range = 0f..1.5f,
            onCommit = { v -> actions.onUpdate { it.copy(aiTemperature = v) } }
        )
        Hint("O prompt segue o formato oficial do Llama 3.2. Respostas curtas são lidas mais rápido em voz alta.")
    }
}

// ======================================================================
// Componentes de formulário
// ======================================================================
@Composable
private fun ImportProgress(state: ImportUiState, label: String) {
    if (!state.active || state.label != label) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (state.progress >= 0f) "COPIANDO… ${(state.progress * 100).roundToInt()}%" else "COPIANDO…",
            style = HudText.small,
            color = HudColors.CyanSoft
        )
        HudProgressBar(if (state.progress >= 0f) state.progress else 0f)
    }
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = HudText.body, color = HudColors.TextPrimary)
            Text(description, style = HudText.small, color = HudColors.TextDim)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = HudColors.Background,
                checkedTrackColor = HudColors.Cyan,
                uncheckedThumbColor = HudColors.TextDim,
                uncheckedTrackColor = HudColors.Panel,
                uncheckedBorderColor = HudColors.CyanDim,
            )
        )
    }
}

/**
 * Controle deslizante que só grava ao soltar o dedo. Enquanto arrasta usa um valor local,
 * para não competir com a gravação assíncrona.
 */
@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onCommit: (Float) -> Unit,
) {
    var current by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = HudText.small, color = HudColors.TextDim, modifier = Modifier.weight(1f))
            Text(valueText, style = HudText.small, color = HudColors.CyanSoft)
        }
        Slider(
            value = current,
            onValueChange = { current = it },
            onValueChangeFinished = { onCommit(current) },
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = HudColors.Cyan,
                activeTrackColor = HudColors.Cyan,
                inactiveTrackColor = HudColors.Cyan.copy(alpha = 0.2f),
            )
        )
    }
}

/**
 * Campo de texto ligado às configurações.
 *
 * Mantém um texto local para o cursor não pular (a gravação no DataStore é assíncrona) e só
 * aceita valores vindos de fora quando o campo NÃO está com foco.
 *
 * @param commitOnBlur true = grava ao sair do campo / tocar em "Concluído" (use em campos que
 *        reiniciam algo a cada mudança, como a palavra de ativação); false = grava a cada letra.
 */
@Composable
private fun SettingTextField(
    label: String,
    value: String,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    minLines: Int = 1,
    commitOnBlur: Boolean = false,
) {
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(value) }
    var focused by remember { mutableStateOf(false) }

    LaunchedEffect(value) {
        if (!focused && text != value) text = value
    }

    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            if (!commitOnBlur) onCommit(it)
        },
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else minLines,
        maxLines = if (singleLine) 1 else 10,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = if (singleLine) ImeAction.Done else ImeAction.Default
        ),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = HudColors.TextPrimary,
            unfocusedTextColor = HudColors.TextPrimary,
            focusedBorderColor = HudColors.Cyan,
            unfocusedBorderColor = HudColors.Cyan.copy(alpha = 0.35f),
            cursorColor = HudColors.Cyan,
            focusedLabelColor = HudColors.Cyan,
            unfocusedLabelColor = HudColors.TextDim,
        ),
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { state ->
                val wasFocused = focused
                focused = state.isFocused
                if (commitOnBlur && wasFocused && !state.isFocused) onCommit(text)
            }
    )
}
