package com.jarvis.assistant.actions

import android.util.Log
import com.jarvis.assistant.data.WeatherApi
import com.jarvis.assistant.data.WeatherReport
import com.jarvis.assistant.voice.SpeechParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory

/** O que a internet devolveu para a pergunta. */
sealed interface WebAnswer {
    /** Resposta pronta: o Jarvis só fala, sem passar pela IA (clima e manchetes). */
    data class Direct(val spoken: String) : WebAnswer

    /** Fatos atuais para colocar no prompt da IA, que então responde com base neles. */
    data class Context(val text: String) : WebAnswer
}

/**
 * Busca gratuita, sem chave de API e sem cadastro:
 *  - Clima:    Open-Meteo (a mesma do Passo 3), com a cidade das configurações.
 *  - Notícias: manchetes do feed RSS público do Google Notícias.
 *  - Fatos:    resumo da Wikipédia em português.
 *
 * Só as perguntas que disparam uma busca saem do celular (a pergunta, ou o assunto dela, vai ao
 * servidor). Todo o resto continua 100% local.
 *
 * O Llama 3.2 3B tem conhecimento até o fim de 2023 e não sabe a data de hoje: por isso o
 * resultado entra no prompt como [WebAnswer.Context].
 */
object WebSearchHelper {

    private const val TAG = "WebSearchHelper"

    /** true = "notícias" lê as manchetes direto (rápido). false = entrega à IA para resumir (lento). */
    private const val NEWS_DIRECT = true

    private const val BUDGET_MS = 8_000L
    private const val MAX_SNIPPET_CHARS = 420
    private const val MAX_HEADLINES = 4

    /** Troca a função de rede nos testes. */
    internal var httpGet: (String) -> String = { defaultHttpGet(it) }

    /**
     * @return a resposta, ou null se a pergunta não pede busca / nada foi encontrado / sem internet
     *         (nesses casos a IA responde sozinha).
     */
    suspend fun answer(question: String, weatherCity: String, latitude: Double, longitude: Double): WebAnswer? =
        withTimeoutOrNull(BUDGET_MS) {
            withContext(Dispatchers.IO) {
                try {
                    when (val intent = WebIntentParser.parse(question)) {
                        null -> null
                        is WebIntent.Weather -> weather(intent, weatherCity, latitude, longitude)
                        is WebIntent.News -> news(intent.topic)
                        is WebIntent.Lookup -> wikipedia(intent.subject)
                        is WebIntent.Search -> wikipedia(intent.query) ?: news(intent.query, forceContext = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Busca falhou: ${e.message}")
                    null
                }
            }
        }

    // ------------------------------------------------------------------
    // Clima
    // ------------------------------------------------------------------
    private suspend fun weather(intent: WebIntent.Weather, city: String, lat: Double, lon: Double): WebAnswer? {
        val report = WeatherApi.fetch(lat, lon).getOrNull() ?: return null
        val summary = report.spokenSummary(city)
        val max = WeatherReport.spokenDegrees(report.todayMax)
        val min = WeatherReport.spokenDegrees(report.todayMin)
        val extra = " A máxima de hoje é de $max e a mínima de $min."
        return WebAnswer.Direct(
            if (intent.tomorrow) "Eu só tenho a previsão de hoje. $summary$extra" else "$summary$extra"
        )
    }

    // ------------------------------------------------------------------
    // Notícias (Google Notícias, RSS)
    // ------------------------------------------------------------------
    private fun news(topic: String?, forceContext: Boolean = false): WebAnswer? {
        val base = "hl=pt-BR&gl=BR&ceid=BR:pt-419"
        val url = if (topic.isNullOrBlank()) {
            "https://news.google.com/rss?$base"
        } else {
            "https://news.google.com/rss/search?q=${enc("$topic when:2d")}&$base"
        }
        val headlines = NewsRssParser.parse(httpGet(url), MAX_HEADLINES)
        if (headlines.isEmpty()) return null

        if (NEWS_DIRECT && !forceContext) {
            val intro = if (topic.isNullOrBlank()) "Estas são as principais notícias agora." else "Estas são as notícias mais recentes sobre $topic."
            val body = headlines.joinToString(" ") { "${it.title.endSentence()} ${it.source?.let { s -> "Fonte: $s." }.orEmpty()}".trim() }
            return WebAnswer.Direct("$intro $body")
        }
        val lines = headlines.joinToString("\n") { "- ${it.title}${it.source?.let { s -> " ($s)" }.orEmpty()}" }
        return WebAnswer.Context("Manchetes recentes${topic?.let { " sobre $it" }.orEmpty()} (Google Notícias):\n$lines")
    }

    // ------------------------------------------------------------------
    // Wikipédia
    // ------------------------------------------------------------------
    private fun wikipedia(subject: String): WebAnswer? {
        val url = "https://pt.wikipedia.org/w/api.php?action=query&format=json&utf8=1&redirects=1" +
            "&generator=search&gsrsearch=${enc(subject)}&gsrlimit=1" +
            "&prop=extracts&exintro=1&explaintext=1&exsentences=3"
        val hit = WikipediaParser.parse(httpGet(url), subject) ?: return null
        return WebAnswer.Context("Wikipédia — ${hit.title}: ${hit.extract.take(MAX_SNIPPET_CHARS).trimToSentence()}")
    }

    // ------------------------------------------------------------------
    private fun enc(text: String): String = URLEncoder.encode(text, "UTF-8")

    private fun defaultHttpGet(urlString: String): String {
        require(urlString.startsWith("https://")) { "Só HTTPS é permitido" }
        val connection = URL(urlString).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 5_000
            connection.readTimeout = 6_000
            // A Wikipédia exige um User-Agent que identifique o app.
            connection.setRequestProperty("User-Agent", "JarvisAssistant/1.0 (assistente pessoal para Android)")
            connection.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
            val code = connection.responseCode
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            // Limite de 512 KB: protege a memória caso o servidor devolva algo gigante.
            val buffer = ByteArray(512 * 1024)
            var total = 0
            connection.inputStream.use { stream ->
                while (total < buffer.size) {
                    val n = stream.read(buffer, total, buffer.size - total)
                    if (n < 0) break
                    total += n
                }
            }
            return String(buffer, 0, total, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }
}

// ======================================================================
// Formatação / utilidades de texto
// ======================================================================

private fun String.endSentence(): String = if (isEmpty() || last() in ".!?…") this else "$this."

/** Corta na última frase completa (ou palavra) para não terminar no meio. */
private fun String.trimToSentence(): String {
    val end = lastIndexOfAny(charArrayOf('.', '!', '?'))
    return if (end >= length / 2) substring(0, end + 1) else trimEnd(',', ';', ':', ' ')
}

// ======================================================================
// O que a pergunta pede (Kotlin puro, testável)
// ======================================================================

internal sealed interface WebIntent {
    data class Weather(val tomorrow: Boolean) : WebIntent
    data class News(val topic: String?) : WebIntent
    data class Lookup(val subject: String) : WebIntent
    data class Search(val query: String) : WebIntent
}

internal object WebIntentParser {

    private val SEARCH_VERBS = setOf("pesquise", "pesquisa", "pesquisar", "procure", "procura", "procurar", "busque", "busca", "buscar", "googlar")

    /** Palavras de cortesia no início da frase, ignoradas para reconhecer o tipo de pergunta. */
    private val LEADING_NOISE = setOf("jarvis", "ei", "oi", "ola", "por", "favor", "me", "diga", "diz", "pode", "poderia", "dizer", "voce", "sabe", "saberia")

    private val LOOKUP_STARTERS = listOf(
        "quem e", "quem foi", "quem sao", "quem era", "quem descobriu", "quem inventou", "quem criou",
        "quem escreveu", "quem pintou", "quem ganhou", "quem venceu",
        "o que e", "o que foi", "o que sao", "o que significa", "o que quer dizer",
        "quando foi", "quando nasceu", "quando morreu", "quando comecou", "quando terminou", "quando aconteceu",
        "onde fica", "onde nasceu",
        "fale sobre", "fala sobre", "conte sobre", "conta sobre", "explique", "explica",
    )

    private val CAPITAL_LIKE = Regex(
        "^qual (?:e )?(?:a|o) (capital|populacao|moeda|idioma|lingua|presidente|altura|area|distancia) (?:de|da|do|dos|das) (.+)$"
    )

    private val SUBJECT_FILLERS = setOf("o", "a", "os", "as", "um", "uma", "de", "do", "da", "dos", "das", "em", "no", "na", "sobre", "que")
    private val NOT_A_SUBJECT = setOf("voce", "vc", "eu", "jarvis", "meu", "minha", "seu", "sua", "tu", "celular", "telefone", "aqui", "melhor", "pior", "diferenca", "devo", "posso", "consigo", "como")

    private val NEWS_WORDS = setOf("noticia", "noticias", "manchete", "manchetes")
    private val NEWS_FILLERS = setOf("hoje", "agora", "ultimas", "principais", "recentes", "de", "do", "da", "sobre", "as", "os", "me", "diga", "ler", "leia", "quais", "sao", "tem", "alguma", "nova", "novas", "no", "na", "em", "o", "a", "que", "ha", "traga", "mostre")

    fun parse(text: String): WebIntent? {
        val norm = SpeechParser.normalize(text)
        if (norm.isEmpty()) return null
        val words = norm.split(' ')
        val set = words.toSet()
        fun has(vararg w: String) = w.any { it in set }

        // --- notícias ---
        if (has(*NEWS_WORDS.toTypedArray()) || norm.contains("o que esta acontecendo") || norm.contains("o que aconteceu hoje")) {
            val afterTopic = words.dropWhile { it !in setOf("sobre", "de", "do", "da") }
                .filter { it !in NEWS_FILLERS && it !in NEWS_WORDS }
            val topic = afterTopic.joinToString(" ").trim().ifEmpty { null }
            return WebIntent.News(topic)
        }

        // --- clima ---
        val weatherPhrase = listOf("como esta o tempo", "que tempo faz", "tempo hoje", "tempo amanha", "vai fazer calor", "vai fazer frio")
        if (has("previsao", "clima", "chover", "chuva", "chovendo", "temperatura") || weatherPhrase.any { norm.contains(it) }) {
            // "temperatura" sozinha pode ser do celular; exige um indício de tempo/lugar
            val device = has("bateria", "celular", "telefone", "processador")
            if (!device) return WebIntent.Weather(tomorrow = "amanha" in set)
        }

        // --- pedido explícito de pesquisa ---
        val trimmed = words.dropWhile { it in LEADING_NOISE }
        if (trimmed.isNotEmpty() && trimmed.first() in SEARCH_VERBS) {
            val query = trimmed.drop(1)
                .filter { it !in setOf("na", "no", "internet", "web", "google", "sobre", "por", "pelo", "pela", "para") }
                .dropWhile { it in SUBJECT_FILLERS }
                .joinToString(" ")
            return query.takeIf { it.isNotBlank() }?.let { WebIntent.Search(it) }
        }

        // --- pergunta factual ---
        val core = trimmed.joinToString(" ")
        CAPITAL_LIKE.find(core)?.let { m ->
            return subjectOf(m.groupValues[2].split(' '))?.let { WebIntent.Lookup("${m.groupValues[1]} $it") }
        }
        val starter = LOOKUP_STARTERS.firstOrNull { core == it || core.startsWith("$it ") } ?: return null
        val subject = subjectOf(core.removePrefix(starter).trim().split(' ')) ?: return null
        return WebIntent.Lookup(subject)
    }

    /** Tira artigos/preposições das pontas; recusa assuntos pessoais ou grandes demais. */
    private fun subjectOf(tokens: List<String>): String? {
        val cleaned = tokens.filter { it.isNotEmpty() }.dropWhile { it in SUBJECT_FILLERS }
        if (cleaned.isEmpty() || cleaned.size > 6) return null
        if (cleaned.any { it in NOT_A_SUBJECT }) return null
        return cleaned.joinToString(" ")
    }
}

// ======================================================================
// Leitura das respostas dos servidores (Kotlin puro + org.json / DOM)
// ======================================================================

internal object WikipediaParser {

    data class Hit(val title: String, val extract: String)

    fun parse(json: String, subject: String): Hit? {
        val pages = JSONObject(json).optJSONObject("query")?.optJSONObject("pages") ?: return null
        val key = pages.keys().asSequence().firstOrNull() ?: return null
        val page = pages.optJSONObject(key) ?: return null

        val title = page.optString("title")
        val extract = page.optString("extract").trim()
        if (extract.length < 40) return null
        // Página de desambiguação ("X pode referir-se a:"): não serve como resposta.
        if (extract.contains("pode referir-se", ignoreCase = true) || extract.contains("pode significar", ignoreCase = true)) return null
        if (!relevant(subject, title, extract)) return null
        return Hit(title, extract)
    }

    /** A busca da Wikipédia sempre devolve algo; só aceita se falar do assunto perguntado. */
    fun relevant(subject: String, title: String, extract: String): Boolean {
        val all = SpeechParser.normalize(subject).split(' ').filter { it.isNotEmpty() }
        val tokens = all.filter { it.length >= 4 }.ifEmpty { all.filter { it.length >= 3 } }
        if (tokens.isEmpty()) return true
        val haystack = SpeechParser.normalize("$title $extract")
        return tokens.any { it in haystack }
    }
}

internal object NewsRssParser {

    data class Headline(val title: String, val source: String?)

    fun parse(xml: String, limit: Int): List<Headline> {
        val factory = DocumentBuilderFactory.newInstance()
        // Defesa contra XML malicioso (XXE). Nem toda implementação aceita todas as opções.
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.isExpandEntityReferences = false }

        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        val items = document.getElementsByTagName("item")
        val result = ArrayList<Headline>()
        for (i in 0 until items.length) {
            if (result.size >= limit) break
            val item = items.item(i) as? Element ?: continue
            val rawTitle = item.getElementsByTagName("title").item(0)?.textContent?.trim().orEmpty()
            if (rawTitle.isEmpty()) continue
            val source = item.getElementsByTagName("source").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

            // O Google acrescenta " - Fonte" ao título; tiramos para não repetir.
            val title = if (source != null && rawTitle.endsWith(" - $source")) rawTitle.removeSuffix(" - $source") else rawTitle
            result.add(Headline(title.trim().replace(" & ", " e "), source))
        }
        return result
    }
}
