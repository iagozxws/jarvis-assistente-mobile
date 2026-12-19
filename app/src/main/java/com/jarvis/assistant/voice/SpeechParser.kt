package com.jarvis.assistant.voice

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Entende as respostas faladas (em português) dos passos 4, 5, 6 e 7 da rotina:
 *  - sim / não                       -> [yesNo]
 *  - "sete e meia", "às 15 horas"... -> [parseTime]
 *  - "dentista amanhã às três"       -> [parseEvent] (título + horário)
 *  - "tchau", "obrigado"             -> [isGoodbye]
 *
 * Kotlin puro (sem Android), então pode ser testado em qualquer JVM.
 */
object SpeechParser {

    enum class YesNo { YES, NO, UNKNOWN }

    /** [dayOffset]: 0 = hoje, 1 = amanhã, 2 = depois de amanhã. */
    data class ParsedTime(val hour: Int, val minute: Int, val dayOffset: Int = 0) {
        fun toEpochMillis(now: LocalDateTime = LocalDateTime.now()): Long =
            LocalDateTime.of(LocalDate.from(now).plusDays(dayOffset.toLong()), LocalTime.of(hour, minute))
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()

        /** "07:30" */
        fun label(): String = "%02d:%02d".format(hour, minute)
    }

    /** Título e/ou horário podem faltar: a rotina pergunta o que não foi entendido. */
    data class ParsedEvent(val title: String?, val time: ParsedTime?)

    // ------------------------------------------------------------------
    // Sim / Não
    // ------------------------------------------------------------------
    private val YES_WORDS = setOf(
        "sim", "claro", "pode", "quero", "quer", "aceito", "positivo", "afirmativo", "ok", "okay",
        "certo", "isso", "bora", "vamos", "manda", "mande", "envia", "envie", "faz", "faca", "fazer",
        "ativa", "ative", "marca", "marque", "gostaria", "uhum", "aham", "yes", "exato", "perfeito",
    )
    private val NO_WORDS = setOf(
        "nao", "nunca", "negativo", "dispenso", "dispensa", "deixa", "deixe", "nada", "nenhum",
        "nenhuma", "cancela", "cancelar", "pula", "pular", "no",
    )
    private val YES_PHRASES = listOf("por que nao", "porque nao", "nao ha problema", "nao tem problema", "sem problema")

    fun yesNo(text: String): YesNo {
        val norm = normalize(text)
        if (norm.isEmpty()) return YesNo.UNKNOWN
        if (YES_PHRASES.any { norm.contains(it) }) return YesNo.YES
        val words = norm.split(' ')
        val no = words.any { it in NO_WORDS }
        val yes = words.any { it in YES_WORDS }
        return when {
            no -> YesNo.NO
            yes -> YesNo.YES
            else -> YesNo.UNKNOWN
        }
    }

    private val GOODBYE = listOf(
        "tchau", "obrigado", "obrigada", "valeu", "pode parar", "para por aqui", "encerrar", "encerra",
        "chega", "so isso", "e so isso", "mais nada", "nada mais", "ate logo", "ate mais", "fechar",
        "sair", "pode sair", "dispensado", "e e so",
    )

    /** Frases que encerram o modo de conversa livre (passo 7). */
    fun isGoodbye(text: String): Boolean {
        val norm = normalize(text)
        if (norm.isEmpty()) return false
        val padded = " $norm "
        return GOODBYE.any { padded.contains(" $it ") }
    }

    // ------------------------------------------------------------------
    // Horário e compromisso
    // ------------------------------------------------------------------
    fun parseTime(text: String, now: LocalDateTime = LocalDateTime.now()): ParsedTime? =
        analyze(text, now).time

    fun parseEvent(text: String, now: LocalDateTime = LocalDateTime.now()): ParsedEvent {
        val a = analyze(text, now)
        return ParsedEvent(a.title, a.time)
    }

    // ------------------------------------------------------------------
    // Implementação
    // ------------------------------------------------------------------
    private class Tok(val raw: String, val norm: String, val num: Int? = null)

    private class Analysis(val time: ParsedTime?, val title: String?)

    private val UNITS = mapOf(
        "zero" to 0, "um" to 1, "uma" to 1, "dois" to 2, "duas" to 2, "tres" to 3, "quatro" to 4,
        "cinco" to 5, "seis" to 6, "sete" to 7, "oito" to 8, "nove" to 9, "dez" to 10, "onze" to 11,
        "doze" to 12, "treze" to 13, "catorze" to 14, "quatorze" to 14, "quinze" to 15,
        "dezesseis" to 16, "dezasseis" to 16, "dezessete" to 17, "dezassete" to 17, "dezoito" to 18,
        "dezenove" to 19, "vinte" to 20, "trinta" to 30, "quarenta" to 40, "cinquenta" to 50,
    )
    private val TENS = setOf("vinte", "trinta", "quarenta", "cinquenta")

    private val PERIODS = setOf("manha", "tarde", "noite", "madrugada")

    private val LEADING_FILLERS = setOf(
        "marcar", "marca", "marque", "agendar", "agenda", "agende", "anotar", "anota", "anote",
        "adicionar", "adiciona", "adicione", "colocar", "coloca", "coloque", "criar", "cria", "crie",
        "registrar", "registra", "registre", "salvar", "salva", "salve", "me", "lembrar", "lembra",
        "lembre", "um", "uma", "o", "a", "os", "as", "de", "do", "da", "na", "no", "para", "pra", "pro",
        "que", "eu", "tenho", "tem", "hoje", "amanha", "depois", "compromisso", "evento", "lembrete",
        "minha", "por", "favor", "ai", "e", "ja", "tambem",
    )
    private val TRAILING_FILLERS = setOf(
        "as", "a", "ao", "no", "na", "hoje", "amanha", "para", "pra", "de", "da", "do", "por", "volta",
        "favor", "e", "em", "ate", "depois",
    )

    private fun analyze(text: String, now: LocalDateTime): Analysis {
        val toks = tokenize(text)
        if (toks.isEmpty()) return Analysis(null, null)

        val consumed = BooleanArray(toks.size)
        var dayOffset = 0

        // dia: "hoje", "amanhã", "depois de amanhã"
        for (i in toks.indices) {
            when (toks[i].norm) {
                "amanha" -> {
                    consumed[i] = true
                    dayOffset = 1
                    if (i >= 2 && toks[i - 1].norm == "de" && toks[i - 2].norm == "depois") {
                        dayOffset = 2                       // "depois de amanhã"
                        consumed[i - 1] = true
                        consumed[i - 2] = true
                    } else if (i >= 1 && toks[i - 1].norm == "depois") {
                        dayOffset = 2                       // "depois amanhã"
                        consumed[i - 1] = true
                    }
                }
                "hoje" -> consumed[i] = true
            }
        }

        val time = findRelative(toks, consumed, now)
            ?: findAbsolute(toks, consumed, now, dayOffset)

        val title = buildTitle(toks, consumed)
        return Analysis(time, title)
    }

    // "daqui a 30 minutos", "em duas horas", "daqui a meia hora"
    private fun findRelative(toks: List<Tok>, consumed: BooleanArray, now: LocalDateTime): ParsedTime? {
        for (i in toks.indices) {
            var j = i
            when {
                toks[i].norm == "daqui" && toks.getOrNull(i + 1)?.norm == "a" -> j = i + 2
                toks[i].norm == "dentro" && toks.getOrNull(i + 1)?.norm == "de" -> j = i + 2
                toks[i].norm == "em" -> j = i + 1
                else -> continue
            }
            val first = toks.getOrNull(j) ?: continue
            var minutes: Int? = null
            var end = j

            if (first.norm == "meia" && toks.getOrNull(j + 1)?.norm == "hora") {
                minutes = 30
                end = j + 2
            } else if (first.num != null) {
                val unit = toks.getOrNull(j + 1)?.norm
                if (unit == "minuto" || unit == "minutos") {
                    minutes = first.num
                    end = j + 2
                } else if (unit == "hora" || unit == "horas") {
                    minutes = first.num * 60
                    end = j + 2
                    // "uma hora e meia"
                    if (toks.getOrNull(end)?.norm == "e" && toks.getOrNull(end + 1)?.norm == "meia") {
                        minutes += 30
                        end += 2
                    }
                }
            }
            if (minutes != null && minutes in 1..(24 * 60)) {
                for (k in i until end) consumed[k] = true
                val target = now.plusMinutes(minutes.toLong())
                val offset = (target.toLocalDate().toEpochDay() - now.toLocalDate().toEpochDay()).toInt()
                return ParsedTime(target.hour, target.minute, offset)
            }
        }
        return null
    }

    private fun findAbsolute(
        toks: List<Tok>,
        consumed: BooleanArray,
        now: LocalDateTime,
        dayOffset: Int,
    ): ParsedTime? {
        for (i in toks.indices) {
            val n = toks[i].num ?: continue
            if (consumed[i]) continue

            // --- "quinze para as sete" / "um quarto pras oito" (faltando N minutos) ---
            val afterNum = toks.getOrNull(i + 1)?.norm
            val isQuarter = toks[i].norm == "um" && afterNum == "quarto"
            val missing = if (isQuarter) 15 else n
            val paraWord = toks.getOrNull(if (isQuarter) i + 2 else i + 1)?.norm
            if (missing in 1..59 && (paraWord == "para" || paraWord == "pra" || paraWord == "pras")) {
                var h = (if (isQuarter) i + 3 else i + 2)
                if (paraWord != "pras" && (toks.getOrNull(h)?.norm == "as" || toks.getOrNull(h)?.norm == "a")) h++
                val hourTok = toks.getOrNull(h)?.num
                if (hourTok != null && hourTok in 1..24) {
                    val base = if (hourTok == 24) 0 else hourTok
                    val total = ((base * 60 - missing) % (24 * 60) + 24 * 60) % (24 * 60)
                    val hh = total / 60
                    val mm = total % 60
                    for (k in i..h) consumed[k] = true
                    return resolve(hh, mm, null, now, dayOffset, hourWasExplicit = hourTok >= 13)
                }
            }

            // --- hora normal: precisa de contexto para não confundir com "3 pães" ---
            val prev = toks.getOrNull(i - 1)?.norm
            var j = i + 1
            var hasContext = prev == "as" || prev == "a"
            if (afterNum == "hora" || afterNum == "horas") {
                hasContext = true
                j++
            }
            if (!hasContext && !(afterNum == "e" && isMinuteExpression(toks, i + 1))) continue
            if (n !in 0..24) continue

            var minute = 0
            var matchedMinute = false

            if (toks.getOrNull(j)?.norm == "e") {
                val x = toks.getOrNull(j + 1)
                when {
                    x?.norm == "meia" -> { minute = 30; j += 2; matchedMinute = true }
                    x?.norm == "um" && toks.getOrNull(j + 2)?.norm == "quarto" -> { minute = 15; j += 3; matchedMinute = true }
                    x?.num != null && x.num in 0..59 -> {
                        minute = x.num
                        j += 2
                        matchedMinute = true
                        val u = toks.getOrNull(j)?.norm
                        if (u == "minuto" || u == "minutos") j++
                    }
                }
            } else if (toks.getOrNull(j)?.norm == "em" && toks.getOrNull(j + 1)?.norm == "ponto") {
                j += 2
            }
            if (!hasContext && !matchedMinute) continue

            // período: "da manhã", "de tarde"...
            var period: String? = null
            val p0 = toks.getOrNull(j)?.norm
            val p1 = toks.getOrNull(j + 1)?.norm
            if ((p0 == "da" || p0 == "de") && p1 != null && p1 in PERIODS) {
                period = p1
                j += 2
            }

            // consome também o "as"/"a" antes do número
            val start = if (prev == "as" || prev == "a") i - 1 else i
            for (k in start until j) consumed[k] = true

            return resolve(n, minute, period, now, dayOffset, hourWasExplicit = n == 0 || n >= 13)
        }
        return null
    }

    private fun isMinuteExpression(toks: List<Tok>, eIndex: Int): Boolean {
        val x = toks.getOrNull(eIndex + 1) ?: return false
        return x.norm == "meia" ||
            (x.norm == "um" && toks.getOrNull(eIndex + 2)?.norm == "quarto") ||
            (x.num != null && x.num in 0..59)
    }

    /** Converte hora falada + período em hora de 24h. */
    private fun resolve(
        hour: Int,
        minute: Int,
        period: String?,
        now: LocalDateTime,
        dayOffset: Int,
        hourWasExplicit: Boolean,
    ): ParsedTime? {
        if (minute !in 0..59 || hour !in 0..24) return null
        val h = if (hour == 24) 0 else hour

        val resolved: Int = when {
            period != null -> when (period) {
                "manha" -> if (h == 12) 0 else h
                "tarde" -> if (h in 1..11) h + 12 else h
                "noite" -> when (h) {
                    in 6..11 -> h + 12
                    12 -> 0
                    else -> h
                }
                else /* madrugada */ -> if (h == 12) 0 else h
            }
            hourWasExplicit || h == 0 || h == 12 -> h
            else -> {
                // Ambíguo (ex.: "às 3"): escolhe a próxima ocorrência a partir de agora.
                val nowMinutes = now.hour * 60 + now.minute
                val am = h * 60 + minute
                val pm = (h + 12) * 60 + minute
                when {
                    dayOffset > 0 -> h                       // outro dia: considera manhã
                    am > nowMinutes -> h
                    pm > nowMinutes -> h + 12
                    else -> h
                }
            }
        }
        return ParsedTime(resolved, minute, dayOffset)
    }

    private fun buildTitle(toks: List<Tok>, consumed: BooleanArray): String? {
        val rest = toks.indices.filter { !consumed[it] }.map { toks[it] }.toMutableList()
        while (rest.isNotEmpty() && rest.first().norm in LEADING_FILLERS) rest.removeAt(0)
        while (rest.isNotEmpty() && rest.last().norm in TRAILING_FILLERS) rest.removeAt(rest.size - 1)
        if (rest.isEmpty()) return null
        val title = rest.joinToString(" ") { it.raw }.trim()
        return title.replaceFirstChar { it.uppercase() }.ifBlank { null }
    }

    // ------------------------------------------------------------------
    // Texto -> tokens
    // ------------------------------------------------------------------
    private fun tokenize(text: String): List<Tok> {
        var s = text.trim()
        if (s.isEmpty()) return emptyList()

        // "7:30" / "7h30" -> "7 e 30"; "15h" -> "15 horas"; "meio-dia" / "meia-noite"
        s = s.replace(Regex("(\\d{1,2})\\s*:\\s*(\\d{2})"), "$1 e $2")
        s = s.replace(Regex("(\\d{1,2})\\s*h\\s*(\\d{2})(?!\\d)", RegexOption.IGNORE_CASE), "$1 e $2")
        s = s.replace(Regex("(\\d{1,2})\\s*h(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE), "$1 horas")
        s = s.replace(Regex("meio[\\s-]*dia", RegexOption.IGNORE_CASE), "12 horas")
        s = s.replace(Regex("meia[\\s-]*noite", RegexOption.IGNORE_CASE), "0 horas")
        s = s.replace(Regex("[,.;:!?¿¡()\"“”]"), " ")

        val words = s.split(Regex("\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<Tok>()
        var i = 0
        while (i < words.size) {
            val raw = words[i]
            val norm = normalize(raw)

            val digits = norm.toIntOrNull()
            if (digits != null && norm.length <= 3) {
                out.add(Tok(raw, norm, digits))
                i++
                continue
            }

            val unit = UNITS[norm]
            if (unit != null) {
                // "vinte e três", "quarenta e cinco"
                if (norm in TENS && i + 2 < words.size && normalize(words[i + 1]) == "e") {
                    val u2 = UNITS[normalize(words[i + 2])]
                    if (u2 != null && u2 in 1..9) {
                        out.add(Tok("$raw e ${words[i + 2]}", "${unit + u2}", unit + u2))
                        i += 3
                        continue
                    }
                }
                out.add(Tok(raw, norm, unit))
                i++
                continue
            }

            out.add(Tok(raw, norm))
            i++
        }
        return out
    }

    /** minúsculas, sem acentos, sem pontuação, espaços simples. */
    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
}
