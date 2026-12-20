package com.jarvis.assistant.actions

import android.content.Context
import android.util.Log
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.routine.RoutineText
import com.jarvis.assistant.service.NotificationReader
import com.jarvis.assistant.voice.SpeechParser
import java.time.LocalDateTime

/** O que fazer com a frase que o usuário disse no modo assistente. */
sealed interface RouteResult {
    /** Comando executado ou resposta direta: o Jarvis só precisa falar [spoken]. */
    data class Handled(val spoken: String) : RouteResult

    /**
     * Pergunta livre: vai para a IA local, usando [systemPrompt] (que já traz a data e hora
     * atuais e, se [usedWeb], fatos recentes da internet).
     */
    data class AskAi(val systemPrompt: String, val usedWeb: Boolean) : RouteResult
}

/**
 * Porta de entrada do Passo 7. Antes de gastar tempo com a IA (lenta no celular), tenta, nesta
 * ordem, as habilidades que respondem na hora:
 *
 *  1. lembretes      "me lembra de beber água daqui a 30 minutos"
 *  2. aparelho       lanterna, volume, abrir apps, bateria
 *  3. música         "tocar Legião Urbana"
 *  4. notificações   "ler notificações"
 *  5. hora e data    "que horas são"
 *  6. internet       clima, notícias, Wikipédia
 *  7. IA local       todo o resto
 *
 * Os lembretes vêm primeiro de propósito: "me lembra de ligar a lanterna às 8" é um lembrete,
 * não um pedido para ligar a lanterna agora.
 */
class CommandRouter(
    context: Context,
    private val device: DeviceControlHelper,
) {
    private val appContext = context.applicationContext

    suspend fun route(text: String, settings: JarvisSettings, now: LocalDateTime = LocalDateTime.now()): RouteResult {
        ReminderHelper.tryHandle(appContext, text, now)?.let { return RouteResult.Handled(it) }

        device.tryHandle(text)?.let { return RouteResult.Handled(it) }

        MusicCommandParser.parse(text)?.let { return RouteResult.Handled(playMusic(it)) }

        NotificationReader.tryHandle(appContext, text)?.let { return RouteResult.Handled(it) }

        TimeQuestions.answer(text, now)?.let { return RouteResult.Handled(it) }

        val web = WebSearchHelper.answer(text, settings.weatherCity, settings.latitude, settings.longitude)
        if (web is WebAnswer.Direct) return RouteResult.Handled(web.spoken)

        val context = (web as? WebAnswer.Context)?.text
        return RouteResult.AskAi(buildSystemPrompt(settings.systemPrompt, context, now), usedWeb = context != null)
    }

    private fun playMusic(request: MusicRequest): String {
        if (request.query.isBlank()) return "Qual música, artista ou playlist devo tocar?"
        Log.i(TAG, "Tocar: ${request.query}")
        return if (ActionHelper.playMusicByName(appContext, request.query)) {
            "Tocando ${request.query}."
        } else {
            "Não encontrei um aplicativo de música que aceite o pedido. " +
                "Abra o Spotify ou o YouTube Music uma vez e tente de novo."
        }
    }

    private companion object {
        const val TAG = "CommandRouter"
    }
}

// ======================================================================
// Prompt da IA: data/hora + fatos da internet
// ======================================================================

private const val MAX_WEB_CONTEXT_CHARS = 900

/**
 * O prompt do sistema vale só para esta resposta (não entra no histórico), então a data e os
 * fatos da internet não ocupam espaço nas próximas perguntas.
 */
internal fun buildSystemPrompt(base: String, webContext: String?, now: LocalDateTime): String = buildString {
    append(base.trim())
    append("\n\nData e hora atuais: ${RoutineText.dateSpoken(now.toLocalDate())} de ${now.year}, ${RoutineText.timeLabel(now.toLocalTime())}.")
    if (!webContext.isNullOrBlank()) {
        append("\n\nInformações atuais da internet. Use-as para responder; se não bastarem, diga que não tem certeza:\n")
        append(webContext.take(MAX_WEB_CONTEXT_CHARS))
    }
}

// ======================================================================
// Hora e data (resposta instantânea, sem IA nem internet)
// ======================================================================
internal object TimeQuestions {

    private val TIME_PHRASES = listOf("que horas", "qual a hora", "qual e a hora", "hora atual", "diga as horas", "me diga as horas")
    private val DATE_PHRASES = listOf(
        "que dia e hoje", "qual e a data", "qual a data", "data de hoje", "que data e hoje",
        "dia da semana", "em que dia estamos", "hoje e que dia",
    )

    fun answer(text: String, now: LocalDateTime): String? {
        val norm = SpeechParser.normalize(text)
        if (norm.isEmpty()) return null
        val wantsTime = TIME_PHRASES.any { norm.contains(it) }
        val wantsDate = DATE_PHRASES.any { norm.contains(it) }
        if (!wantsTime && !wantsDate) return null

        val parts = ArrayList<String>()
        if (wantsTime) parts.add("${RoutineText.spokenClock(now.toLocalTime())}.")
        if (wantsDate) parts.add("Hoje é ${RoutineText.dateSpoken(now.toLocalDate())} de ${now.year}.")
        return parts.joinToString(" ")
    }
}

// ======================================================================
// "tocar [nome]" / "colocar [música]"
// ======================================================================

internal data class MusicRequest(val query: String)

internal object MusicCommandParser {

    private val VERBS = setOf("tocar", "toca", "toque", "colocar", "coloca", "coloque", "botar", "bota", "bote", "reproduzir", "reproduza", "play")
    private val LISTEN_VERBS = setOf("ouvir")                       // só com "quero/queria/gostaria/vamos"
    private val WANT_WORDS = setOf("quero", "queria", "gostaria", "vamos", "vou")
    private val NOISE_BEFORE = setOf("jarvis", "ei", "oi", "por", "favor", "me", "pode", "poderia", "voce", "agora") + WANT_WORDS

    private val FILLERS = setOf("a", "o", "as", "os", "um", "uma", "uns", "umas", "musica", "musicas", "cancao", "cancoes", "banda", "cantor", "cantora", "artista", "faixa", "pra", "para", "mim", "agora", "de", "do", "da", "dos", "das")
    private val APP_WORDS = setOf("spotify", "youtube", "deezer")
    private val APP_PREPOSITIONS = setOf("no", "na", "pelo", "pela", "do", "da", "pro", "pra", "em")

    /** "colocar alarme", "colocar o modo avião"... não são músicas. */
    private val NOT_MUSIC = setOf(
        "alarme", "alarmes", "despertador", "lembrete", "timer", "cronometro", "temporizador", "volume", "lanterna",
        "brilho", "wifi", "bluetooth", "modo", "aviao", "notificacao", "notificacoes", "nao", "silencio", "mudo",
    )

    fun parse(text: String): MusicRequest? {
        val tokens = text.trim().split(Regex("\\s+")).map { it.trim(',', '.', '!', '?', ';', ':') }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val norms = tokens.map { SpeechParser.normalize(it) }

        // O verbo precisa vir logo no começo (só palavras de cortesia antes dele).
        var verbIndex = -1
        for (i in norms.indices) {
            val n = norms[i]
            val isListen = n in LISTEN_VERBS && (0 until i).any { norms[it] in WANT_WORDS }
            if (n in VERBS || isListen) {
                verbIndex = i
                break
            }
            if (n !in NOISE_BEFORE) return null
        }
        if (verbIndex < 0) return null

        var rest = (verbIndex + 1 until tokens.size).map { tokens[it] to norms[it] }

        // Tira "no Spotify", "pelo YouTube Music", "do Deezer".
        val cleaned = ArrayList<Pair<String, String>>()
        var i = 0
        while (i < rest.size) {
            val (_, norm) = rest[i]
            val nextIsApp = rest.getOrNull(i + 1)?.second in APP_WORDS
            if (norm in APP_PREPOSITIONS && nextIsApp) {
                i += 2
                if (rest.getOrNull(i - 1)?.second == "youtube" && rest.getOrNull(i)?.second == "music") i++
                continue
            }
            if (norm in APP_WORDS) {
                i++
                if (norm == "youtube" && rest.getOrNull(i)?.second == "music") i++
                continue
            }
            cleaned.add(rest[i])
            i++
        }
        rest = cleaned.dropWhile { it.second in FILLERS }
        while (rest.isNotEmpty() && rest.last().second in setOf("favor", "por", "agora")) rest = rest.dropLast(1)

        if (rest.isNotEmpty() && rest.first().second in NOT_MUSIC) return null
        return MusicRequest(rest.joinToString(" ") { it.first })
    }
}
