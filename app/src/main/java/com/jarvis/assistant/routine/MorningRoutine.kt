package com.jarvis.assistant.routine

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.jarvis.assistant.actions.ActionHelper
import com.jarvis.assistant.ai.AiEngine
import com.jarvis.assistant.ai.forSpeech
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.MessageChannel
import com.jarvis.assistant.data.SystemStatusReader
import com.jarvis.assistant.data.WeatherApi
import com.jarvis.assistant.overlay.AssistantPhase
import com.jarvis.assistant.overlay.HudAction
import com.jarvis.assistant.overlay.HudCard
import com.jarvis.assistant.overlay.OverlayController
import com.jarvis.assistant.overlay.Phase
import com.jarvis.assistant.voice.SpeechListener
import com.jarvis.assistant.voice.SpeechParser
import com.jarvis.assistant.voice.TtsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.ceil
import kotlin.math.min

/**
 * A rotina matinal: os 7 passos, na ordem, falando em português e mostrando um card
 * HUD para cada um.
 *
 *  1. música   2. saudação   3. clima   4. mensagem   5. agenda   6. alarme   7. assistente
 *
 * Em todas as perguntas a sua VOZ e o TOQUE nos botões do overlay competem: vale o que
 * vier primeiro. Os botões também servem para pular um passo (PULAR) ou encerrar tudo (✕).
 *
 * Contrato com o serviço:
 *  - o detector da palavra de ativação já deve estar pausado quando [run] começa
 *    (o microfone é usado pelo [SpeechListener]);
 *  - quando [run] retorna (ou é cancelada), o serviço retoma o detector.
 */
class MorningRoutine(
    context: Context,
    private val tts: TtsManager,
    private val listener: SpeechListener,
    private val overlay: OverlayController,
    private val music: MusicPlayer,
    private val ai: AiEngine,
) {
    private val appContext = context.applicationContext

    private lateinit var s: JarvisSettings

    /** Usuário tocou em ✕ / ENCERRAR: abandona a rotina inteira. */
    private class StopRoutine : RuntimeException("Rotina encerrada pelo usuário")

    /** Usuário tocou em PULAR: abandona só o passo atual. */
    private class SkipStep : RuntimeException("Passo pulado pelo usuário")

    private sealed interface Heard {
        data class Said(val text: String?) : Heard
        data class Tapped(val action: HudAction) : Heard
    }

    private sealed interface ChatOutcome {
        data class Done(val result: Result<String>) : ChatOutcome
        data class Tapped(val action: HudAction) : ChatOutcome
    }

    // ------------------------------------------------------------------
    // Execução
    // ------------------------------------------------------------------
    suspend fun run(settings: JarvisSettings) {
        s = settings
        Log.i(TAG, "Rotina iniciada")

        if (!tts.isReady) tts.init()
        if (!overlay.show()) Log.w(TAG, "Sem permissão de overlay: a rotina segue só com voz")
        ai.resetConversation()

        try {
            coroutineScope {
                // Carrega a IA em paralelo enquanto os passos 1 a 6 acontecem.
                val preload: Deferred<Result<Unit>>? =
                    if (settings.hasAiModel) async { ai.load(settings.aiModelPath) } else null

                try {
                    runStep(1) { stepMusic() }
                    runStep(2) { stepGreeting() }
                    runStep(3) { stepWeather() }
                    runStep(4) { stepMessage() }
                    runStep(5) { stepAgenda() }
                    runStep(6) { stepAlarm() }
                    runStep(7) { stepAssistant(preload) }
                } catch (e: StopRoutine) {
                    Log.i(TAG, "Rotina encerrada pelo usuário")
                } finally {
                    preload?.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                music.release()
                tts.stop()
                overlay.setListening(false)
                overlay.hide()
                ai.unload()
            }
            Log.i(TAG, "Rotina finalizada")
        }
    }

    private suspend fun runStep(number: Int, block: suspend () -> Unit) {
        overlay.update { it.copy(step = number, listening = false, heard = "") }
        overlay.drainActions()
        try {
            block()
        } catch (e: SkipStep) {
            Log.i(TAG, "Passo $number pulado")
            tts.stop()
        } catch (e: StopRoutine) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Um passo com defeito (rede, app ausente...) nunca derruba o resto da rotina.
            Log.e(TAG, "Falha no passo $number", e)
        }
    }

    // ------------------------------------------------------------------
    // Passo 1: música
    // ------------------------------------------------------------------
    private suspend fun stepMusic() {
        if (!s.hasMusic || s.musicLeadSeconds <= 0) return

        val track = s.musicName.ifBlank { "Música de abertura" }
        overlay.setCard(HudCard.Music(track, s.musicLeadSeconds, s.musicVolume))

        if (!music.start(Uri.parse(s.musicUri), s.musicVolume)) {
            Log.w(TAG, "A música não pôde ser tocada; seguindo a rotina")
            return
        }

        val leadMs = min(s.musicLeadSeconds * 1000L, music.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
        var elapsed = 0L
        var skipped = false
        while (elapsed < leadMs && music.isPlaying) {
            delay(250)
            elapsed += 250

            val tap = overlay.tryNextAction()
            if (tap == HudAction.CLOSE) throw StopRoutine()
            if (tap == HudAction.SKIP) {
                skipped = true
                break
            }
            if (elapsed % 1000L == 0L) {
                val left = ceil((leadMs - elapsed) / 1000.0).toInt().coerceAtLeast(0)
                overlay.setCard(HudCard.Music(track, left, s.musicVolume))
            }
        }
        // Abaixa o volume da música para 18% (fundo suave) em vez de desligar
music.setVolume((s.musicVolume * 0.18f).coerceAtLeast(0.05f))
    }

    // ------------------------------------------------------------------
    // Passo 2: saudação
    // ------------------------------------------------------------------
    private suspend fun stepGreeting() {
        val now = LocalDateTime.now()
        val greeting = RoutineText.greetingFor(now.hour)
        overlay.setCard(
            HudCard.Greeting(
                greeting = greeting,
                time = RoutineText.timeLabel(now.toLocalTime()),
                date = RoutineText.dateLabel(now.toLocalDate()),
                status = SystemStatusReader.read(appContext),
            )
        )
        sayOrTap("$greeting! ${RoutineText.spokenClock(now.toLocalTime())}. Hoje é ${RoutineText.dateSpoken(LocalDate.now())}.")
    }

    // ------------------------------------------------------------------
    // Passo 3: clima (Open-Meteo)
    // ------------------------------------------------------------------
    private suspend fun stepWeather() {
        val city = s.weatherCity
        overlay.setCard(HudCard.Weather(city, report = null, loading = true, error = null))

        val result = WeatherApi.fetch(s.latitude, s.longitude)
        val report = result.getOrNull()
        if (report == null) {
            Log.w(TAG, "Clima indisponível", result.exceptionOrNull())
            overlay.setCard(HudCard.Weather(city, null, loading = false, error = "Sem conexão com o serviço de clima."))
            sayOrTap("Não consegui consultar o clima agora.")
            return
        }
        overlay.setCard(HudCard.Weather(city, report, loading = false, error = null))
        sayOrTap(report.spokenSummary(city))
    }

    // ------------------------------------------------------------------
    // Passo 4: mensagem de bom dia ao contato favorito
    // ------------------------------------------------------------------
    private suspend fun stepMessage() {
        if (!s.hasFavoriteContact) {
            Log.i(TAG, "Contato favorito não configurado; passo ignorado")
            return
        }
        val name = s.favoriteName.ifBlank { "o seu contato favorito" }
        fun card(phase: Phase, note: String? = null) =
            HudCard.Message(s.favoriteName, s.favoritePhone, s.goodMorningText, phase, note)

        overlay.setCard(card(Phase.ASKING))
        val yes = askYesNo("Quer que eu envie uma mensagem de bom dia para $name?")
        if (!yes) {
            overlay.setCard(card(Phase.SKIPPED))
            sayOrTap("Tudo bem, não vou enviar.")
            return
        }

        overlay.setCard(card(Phase.WORKING))
        val outcome = ActionHelper.sendGoodMorning(
            appContext, s.favoritePhone, s.goodMorningText,
            preferWhatsApp = s.messageChannel == MessageChannel.WHATSAPP,
        )
        when (outcome) {
            ActionHelper.SendOutcome.WHATSAPP -> {
                overlay.setCard(card(Phase.DONE, "WhatsApp aberto. Toque em enviar."))
                sayOrTap("Abri o WhatsApp com a mensagem pronta. É só tocar em enviar.")
            }
            ActionHelper.SendOutcome.SMS -> {
                overlay.setCard(card(Phase.DONE, "Mensagem de texto pronta. Toque em enviar."))
                sayOrTap("Abri a mensagem de texto pronta. É só tocar em enviar.")
            }
            ActionHelper.SendOutcome.FAILED -> {
                overlay.setCard(card(Phase.ERROR))
                sayOrTap("Não consegui abrir o aplicativo de mensagens.")
            }
        }
        delay(1_500)
    }

    // ------------------------------------------------------------------
    // Passo 5: agenda
    // ------------------------------------------------------------------
    private suspend fun stepAgenda() {
        var title: String? = null
        var time: SpeechParser.ParsedTime? = null
        fun card(phase: Phase, note: String? = null) =
            HudCard.Agenda(title, time?.let { RoutineText.timeLabel(it.hour, it.minute) }, phase, note)

        overlay.setCard(card(Phase.ASKING))
        if (!askYesNo("Quer marcar algo na agenda hoje?")) {
            overlay.setCard(card(Phase.SKIPPED))
            sayOrTap("Tudo bem.")
            return
        }

        overlay.setCard(card(Phase.LISTENING))
        var prompt = "Qual é o compromisso, e para que horas?"
        for (attempt in 0 until 3) {
            sayOrTap(prompt)
            when (val heard = listenOrTap(9_000)) {
                is Heard.Tapped -> handleTap(heard.action)
                is Heard.Said -> {
                    val text = heard.text
                    if (!text.isNullOrBlank()) {
                        val parsed = SpeechParser.parseEvent(text, LocalDateTime.now())
                        title = parsed.title ?: title
                        time = parsed.time ?: time
                        overlay.setCard(card(Phase.LISTENING))
                    }
                }
            }
            val t = title
            val tm = time
            if (t != null && tm != null) break
            prompt = when {
                t == null && tm == null -> "Não entendi. Diga o compromisso e o horário, por exemplo: reunião às 15 horas."
                tm == null -> "Para que horas é $t?"
                else -> "Qual é o nome do compromisso?"
            }
        }

        val finalTitle = title
        val finalTime = time
        if (finalTitle == null || finalTime == null) {
            overlay.setCard(card(Phase.SKIPPED, "Não entendi o compromisso."))
            sayOrTap("Não consegui entender. Deixei a agenda como estava.")
            return
        }

        overlay.setCard(card(Phase.WORKING))
        val start = finalTime.toEpochMillis(LocalDateTime.now())
        val saved = ActionHelper.addCalendarEvent(appContext, finalTitle, start)
        val whenText = RoutineText.spokenTime(finalTime.hour, finalTime.minute)
        if (saved.isSuccess) {
            overlay.setCard(card(Phase.DONE))
            sayOrTap("Pronto. Marquei $finalTitle às $whenText.")
        } else {
            Log.w(TAG, "Falha ao salvar na agenda", saved.exceptionOrNull())
            // Plano B: abre a tela "novo evento" já preenchida.
            val opened = ActionHelper.openCalendarInsertScreen(appContext, finalTitle, start)
            overlay.setCard(card(Phase.ERROR, if (opened) "Abri a agenda para você confirmar." else null))
            sayOrTap(
                if (opened) "Não consegui salvar direto. Abri a agenda para você confirmar."
                else "Não consegui salvar na agenda. Verifique a permissão de calendário."
            )
        }
    }

    // ------------------------------------------------------------------
    // Passo 6: alarme
    // ------------------------------------------------------------------
    private suspend fun stepAlarm() {
        var time: SpeechParser.ParsedTime? = null
        fun card(phase: Phase, note: String? = null) =
            HudCard.Alarm(time?.let { RoutineText.timeLabel(it.hour, it.minute) }, phase, note)

        overlay.setCard(card(Phase.ASKING))
        if (!askYesNo("Quer ativar um alarme para alguma hora?")) {
            overlay.setCard(card(Phase.SKIPPED))
            sayOrTap("Tudo bem.")
            return
        }

        overlay.setCard(card(Phase.LISTENING))
        var prompt = "Para que horas?"
        for (attempt in 0 until 3) {
            sayOrTap(prompt)
            when (val heard = listenOrTap(9_000)) {
                is Heard.Tapped -> handleTap(heard.action)
                is Heard.Said -> {
                    val text = heard.text
                    if (!text.isNullOrBlank()) {
                        time = SpeechParser.parseTime(text, LocalDateTime.now()) ?: time
                        overlay.setCard(card(Phase.LISTENING))
                    }
                }
            }
            if (time != null) break
            prompt = "Não entendi o horário. Diga, por exemplo: sete e meia."
        }

        val finalTime = time
        if (finalTime == null) {
            overlay.setCard(card(Phase.SKIPPED, "Não entendi o horário."))
            sayOrTap("Não consegui entender o horário. Nenhum alarme foi criado.")
            return
        }

        overlay.setCard(card(Phase.WORKING))
        val ok = ActionHelper.setAlarm(appContext, finalTime.hour, finalTime.minute, "Jarvis")
        if (ok) {
            overlay.setCard(card(Phase.DONE))
            sayOrTap("Alarme ativado para ${RoutineText.spokenTime(finalTime.hour, finalTime.minute)}.")
        } else {
            overlay.setCard(card(Phase.ERROR))
            sayOrTap("Não consegui criar o alarme.")
        }
    }

    // ------------------------------------------------------------------
    // Passo 7: assistente livre (IA local)
    // ------------------------------------------------------------------
    private suspend fun stepAssistant(preload: Deferred<Result<Unit>>?) {
        if (preload == null) {
            overlay.setCard(HudCard.Assistant(null, "Modelo de IA não configurado. Escolha o arquivo .gguf nas configurações.", AssistantPhase.SPEAKING))
            sayOrTap("O modelo de inteligência artificial ainda não foi configurado. Você pode escolher o arquivo nas configurações.")
            return
        }

        overlay.setCard(HudCard.Assistant(null, "Carregando o modelo de IA…", AssistantPhase.THINKING))
        val loaded = preload.await()
        if (loaded.isFailure) {
            Log.w(TAG, "IA indisponível", loaded.exceptionOrNull())
            overlay.setCard(HudCard.Assistant(null, loaded.exceptionOrNull()?.message ?: "Falha ao carregar a IA.", AssistantPhase.SPEAKING))
            sayOrTap("Não consegui carregar o modelo de inteligência artificial.")
            return
        }

        overlay.setCard(HudCard.Assistant(null, null, AssistantPhase.SPEAKING))
        sayOrTap("No que posso ajudar?")

        var silentTurns = 0
        for (turn in 0 until MAX_TURNS) {
            overlay.setCard(HudCard.Assistant(null, null, AssistantPhase.LISTENING))
            val heard = listenOrTap(10_000)
            if (heard is Heard.Tapped) {
                handleTap(heard.action)       // CLOSE / PULAR encerram o modo livre
                continue
            }
            val text = (heard as Heard.Said).text
            if (text.isNullOrBlank()) {
                silentTurns++
                if (silentTurns >= 2) {
                    sayOrTap("Vou ficar por aqui. Se precisar, é só me chamar.")
                    return
                }
                sayOrTap("Pode falar, estou ouvindo.")
                continue
            }
            silentTurns = 0

            if (SpeechParser.isGoodbye(text)) {
                overlay.setCard(HudCard.Assistant(text, null, AssistantPhase.SPEAKING))
                sayOrTap("Até logo!")
                return
            }

            overlay.setCard(HudCard.Assistant(text, "Pesquisando informações de hoje…", AssistantPhase.THINKING))
            val webContext = com.jarvis.assistant.data.WebSearchHelper.searchContext(text)
            val enrichedMessage = """
                Use as informações recentes abaixo para responder à pergunta do usuário de forma direta e em no máximo 2 frases curtas.
                
                $webContext
                
                Pergunta do usuário: $text
            """.trimIndent()

            var lastUiUpdate = 0L
            val outcome = chatOrTap {
                ai.chat(enrichedMessage, s.systemPrompt, s.aiMaxTokens, s.aiTemperature) { partial ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUiUpdate > 200) {
                        lastUiUpdate = now
                        overlay.setCard(HudCard.Assistant(text, partial.forSpeech(), AssistantPhase.THINKING))
                    }
                }
            }

            when (outcome) {
                is ChatOutcome.Tapped -> handleTap(outcome.action)
                is ChatOutcome.Done -> {
                    val reply = outcome.result.getOrNull()?.forSpeech()
                    if (reply.isNullOrBlank()) {
                        Log.w(TAG, "IA falhou", outcome.result.exceptionOrNull())
                        overlay.setCard(HudCard.Assistant(text, "Não consegui gerar uma resposta agora.", AssistantPhase.SPEAKING))
                        sayOrTap("Não consegui gerar uma resposta agora.")
                    } else {
                        overlay.setCard(HudCard.Assistant(text, reply, AssistantPhase.SPEAKING))
                        sayOrTap(reply)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Voz + toque: o que vier primeiro vale
    // ------------------------------------------------------------------

    /** Fala sem poder ser interrompida (uso interno). */
    private suspend fun speakOrTap(text: String): HudAction? = coroutineScope {
        val speak = async { tts.speak(text, s.voiceRate, s.voicePitch); null }
        val tap = async { overlay.nextAction() }
        val result = select<HudAction?> {
            speak.onAwait { null }
            tap.onAwait { it }
        }
        speak.cancel()     // se o toque venceu, a fala é cortada na hora
        tap.cancel()
        result
    }

    /** Fala; um toque em PULAR / ✕ interrompe e cancela o passo / a rotina. */
    private suspend fun sayOrTap(text: String) {
        val tap = speakOrTap(text)
        if (tap != null) handleTap(tap)
    }

    /** Abre o microfone e espera a sua voz OU um toque. */
    private suspend fun listenOrTap(silenceTimeoutMs: Long): Heard {
        overlay.setListening(true)
        try {
            return coroutineScope {
                val voice = async { listener.listen(silenceTimeoutMs) }
                val tap = async { overlay.nextAction() }
                val result = select<Heard> {
                    voice.onAwait { Heard.Said(it) }
                    tap.onAwait { Heard.Tapped(it) }
                }
                voice.cancel()
                tap.cancel()
                result
            }
        } finally {
            overlay.setListening(false)
        }
    }

    /** Roda a IA e, ao mesmo tempo, fica de olho nos botões. */
    private suspend fun chatOrTap(block: suspend () -> Result<String>): ChatOutcome = coroutineScope {
        val chat = async { block() }
        val tap = async { overlay.nextAction() }
        val result = select<ChatOutcome> {
            chat.onAwait { ChatOutcome.Done(it) }
            tap.onAwait { ChatOutcome.Tapped(it) }
        }
        if (result is ChatOutcome.Tapped) ai.cancel()
        chat.cancel()
        tap.cancel()
        result
    }

    /**
     * Pergunta sim/não: fala a pergunta, ouve a resposta (ou toque) e tenta de novo uma vez
     * se não entender. Sem resposta = não.
     */
    private suspend fun askYesNo(prompt: String): Boolean {
        overlay.drainActions()
        var question = prompt
        for (attempt in 0 until 2) {
            val spokenTap = speakOrTap(question)
            if (spokenTap != null) return handleTap(spokenTap)

            val heard = listenOrTap(8_000)
            if (heard is Heard.Tapped) return handleTap(heard.action)

            val text = (heard as Heard.Said).text
            if (text.isNullOrBlank()) {
                question = "Não ouvi nada. $prompt"
                continue
            }
            val answer = SpeechParser.yesNo(text)
            if (answer == SpeechParser.YesNo.YES) return true
            if (answer == SpeechParser.YesNo.NO) return false
            question = "Não entendi. Responda sim ou não."
        }
        return false
    }

    /** YES -> true, NO -> false; PULAR e ✕ interrompem o passo / a rotina. */
    private fun handleTap(action: HudAction): Boolean = when (action) {
        HudAction.YES -> true
        HudAction.NO -> false
        HudAction.SKIP -> throw SkipStep()
        HudAction.CLOSE -> throw StopRoutine()
    }

    private companion object {
        const val TAG = "MorningRoutine"
        const val MAX_TURNS = 30
    }
}
