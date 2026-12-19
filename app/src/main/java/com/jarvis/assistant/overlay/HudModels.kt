package com.jarvis.assistant.overlay

import com.jarvis.assistant.data.SystemStatus
import com.jarvis.assistant.data.WeatherReport

/** Em que ponto uma pergunta da rotina está (controla texto, botões e animação do card). */
enum class Phase { ASKING, LISTENING, WORKING, DONE, SKIPPED, ERROR }

/** Estado do modo de conversa livre (passo 7). */
enum class AssistantPhase { LISTENING, THINKING, SPEAKING }

/** Toques do usuário nos botões do overlay. */
enum class HudAction { YES, NO, SKIP, CLOSE }

/** O card exibido em cada passo da rotina. */
sealed interface HudCard {

    /** Passo 1: música de abertura. */
    data class Music(val trackName: String, val secondsLeft: Int, val volume: Float) : HudCard

    /** Passo 2: saudação com hora, data e status do sistema. */
    data class Greeting(
        val greeting: String,
        val time: String,
        val date: String,
        val status: SystemStatus,
    ) : HudCard

    /** Passo 3: clima. */
    data class Weather(
        val city: String,
        val report: WeatherReport?,
        val loading: Boolean,
        val error: String?,
    ) : HudCard

    /** Passo 4: mensagem de bom dia ao contato favorito. */
    data class Message(
        val contactName: String,
        val phone: String,
        val preview: String,
        val phase: Phase,
        val note: String? = null,
    ) : HudCard

    /** Passo 5: compromisso na agenda. */
    data class Agenda(
        val title: String?,
        val time: String?,
        val phase: Phase,
        val note: String? = null,
    ) : HudCard

    /** Passo 6: alarme. */
    data class Alarm(
        val time: String?,
        val phase: Phase,
        val note: String? = null,
    ) : HudCard

    /** Passo 7: assistente livre (IA local). */
    data class Assistant(
        val userText: String?,
        val reply: String?,
        val phase: AssistantPhase,
    ) : HudCard
}

/** Tudo que o overlay precisa para desenhar a tela. */
data class OverlayUiState(
    val card: HudCard? = null,
    /** Texto que o Jarvis está ouvindo agora (aparece embaixo do card). */
    val heard: String = "",
    /** true = microfone aberto para a sua resposta. */
    val listening: Boolean = false,
    val step: Int = 0,
    val totalSteps: Int = 7,
) {
    val stepLabel: String? get() = if (step in 1..totalSteps) "PASSO $step/$totalSteps" else null
}
