package com.jarvis.assistant.actions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jarvis.assistant.data.SystemStatusReader
import com.jarvis.assistant.voice.SpeechParser
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Comandos rápidos do aparelho, respondidos NA HORA (sem passar pela IA local):
 *
 *  - lanterna:  "ligar a lanterna", "apagar a lanterna", "lanterna"
 *  - volume:    "aumentar o volume", "diminuir o volume em 20 por cento", "volume em 50",
 *               "volume no máximo", "mutar", "tirar do mudo", "qual é o volume"
 *  - apps:      "abrir o YouTube", "abrir configurações", "abre o zap"
 *  - bateria:   "qual é a bateria?", "o celular está carregando?"
 *
 * Uso: `val reply = helper.tryHandle(textoFalado)`. Se for null, não era um comando do
 * aparelho e o texto segue para a IA. Se não for null, o comando JÁ foi executado e [reply]
 * é a frase para o Jarvis falar.
 *
 * Crie a instância na thread principal (ela registra um callback da lanterna) e chame
 * [release] ao encerrar.
 */
class DeviceControlHelper(context: Context) {

    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val cameraManager = appContext.getSystemService(CameraManager::class.java)

    // ------------------------------------------------------------------
    // Lanterna: o Android não informa o estado sob demanda, só por callback.
    // ------------------------------------------------------------------
    private val torchCameraId: String? = findTorchCameraId()

    @Volatile
    private var torchOn = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) torchOn = enabled
        }

        override fun onTorchModeUnavailable(cameraId: String) = Unit
    }

    init {
        if (torchCameraId != null) {
            runCatching { cameraManager.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper())) }
        }
    }

    fun release() {
        runCatching { cameraManager.unregisterTorchCallback(torchCallback) }
    }

    // ------------------------------------------------------------------
    /** @return a frase a falar, ou null se [text] não for um comando do aparelho. */
    fun tryHandle(text: String): String? {
        val command = DeviceCommandParser.parse(text) ?: return null
        Log.i(TAG, "Comando do aparelho: $command")
        return try {
            execute(command)
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao executar $command", e)
            "Não consegui executar esse comando."
        }
    }

    private fun execute(command: DeviceCommand): String = when (command) {
        is DeviceCommand.Torch -> setTorch(command.on)
        is DeviceCommand.VolumeChange -> changeVolume(command.up, command.percent)
        is DeviceCommand.VolumeSet -> setVolumePercent(command.percent)
        DeviceCommand.Mute -> mute()
        DeviceCommand.Unmute -> unmute()
        DeviceCommand.VolumeQuery -> "O volume está em ${currentPercent()} por cento."
        is DeviceCommand.OpenApp -> openApp(command.name)
        DeviceCommand.Battery -> batteryReport()
    }

    // ------------------------------------------------------------------
    // Lanterna
    // ------------------------------------------------------------------
    private fun findTorchCameraId(): String? = try {
        val manager = appContext.getSystemService(CameraManager::class.java)
        val withFlash = manager.cameraIdList.filter { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        // Prefere a câmera traseira (onde fica o flash).
        withFlash.firstOrNull { id ->
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: withFlash.firstOrNull()
    } catch (e: Exception) {
        Log.w(TAG, "Não foi possível procurar a lanterna", e)
        null
    }

    private fun setTorch(on: Boolean?): String {
        val id = torchCameraId ?: return "Este aparelho não tem lanterna."
        val target = on ?: !torchOn
        return try {
            cameraManager.setTorchMode(id, target)
            torchOn = target
            if (target) "Lanterna ligada." else "Lanterna desligada."
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Lanterna indisponível", e)
            "Não consegui acessar a lanterna agora. A câmera pode estar em uso."
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Lanterna indisponível", e)
            "Não consegui acessar a lanterna deste aparelho."
        }
    }

    // ------------------------------------------------------------------
    // Volume de mídia (a voz do Jarvis também sai por este volume)
    // ------------------------------------------------------------------
    private val stream = AudioManager.STREAM_MUSIC

    private fun maxIndex(): Int = audio.getStreamMaxVolume(stream).coerceAtLeast(1)

    private fun currentPercent(): Int = (audio.getStreamVolume(stream) * 100f / maxIndex()).roundToInt()

    private fun setIndex(index: Int): String {
        val clamped = index.coerceIn(0, maxIndex())
        audio.setStreamVolume(stream, clamped, AudioManager.FLAG_SHOW_UI)
        return if (clamped == 0) "Volume no mínimo." else "Volume em ${currentPercent()} por cento."
    }

    private fun setVolumePercent(percent: Int): String {
        val index = (percent.coerceIn(0, 100) / 100f * maxIndex()).roundToInt()
        // Pedido > 0 nunca vira mudo por arredondamento.
        return setIndex(if (percent > 0) index.coerceAtLeast(1) else 0)
    }

    private fun changeVolume(up: Boolean, percent: Int?): String {
        if (up && audio.isStreamMute(stream)) audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)

        val max = maxIndex()
        // Sem número: passo de ~10% (no mínimo 1 nível do aparelho).
        val steps = if (percent != null) {
            ceil(percent.coerceIn(1, 100) / 100f * max).toInt().coerceAtLeast(1)
        } else {
            ceil(max * 0.10f).toInt().coerceAtLeast(1)
        }
        val current = audio.getStreamVolume(stream)
        val target = if (up) current + steps else current - steps

        if (up && current >= max) return "O volume já está no máximo."
        if (!up && current <= 0) return "O volume já está no mínimo."
        return setIndex(target)
    }

    private fun mute(): String {
        audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
        return "Som silenciado."
    }

    private fun unmute(): String {
        audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
        if (audio.getStreamVolume(stream) == 0) setIndex(1)
        return "Som reativado. Volume em ${currentPercent()} por cento."
    }

    // ------------------------------------------------------------------
    // Abrir aplicativos pelo nome falado
    // ------------------------------------------------------------------
    @Suppress("DEPRECATION")
    private fun openApp(spokenName: String): String {
        val pm = appContext.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = pm.queryIntentActivities(launcherIntent, 0).map {
            AppMatcher.Candidate(it.loadLabel(pm).toString(), it.activityInfo.packageName)
        }
        if (installed.isEmpty()) {
            return "Não consegui listar os aplicativos. Confira se o manifest tem a consulta de apps."
        }

        val match = AppMatcher.best(spokenName, installed)
            ?: return "Não encontrei um aplicativo chamado $spokenName."

        val launch = pm.getLaunchIntentForPackage(match.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return "Não consegui abrir ${match.label}."

        return try {
            appContext.startActivity(launch)
            "Abrindo ${match.label}."
        } catch (e: ActivityNotFoundException) {
            "Não consegui abrir ${match.label}."
        } catch (e: SecurityException) {
            Log.w(TAG, "Android bloqueou a abertura de ${match.packageName}", e)
            "O Android bloqueou a abertura de ${match.label}. Libere os pop-ups em segundo plano nas permissões do Jarvis."
        }
    }

    // ------------------------------------------------------------------
    // Bateria
    // ------------------------------------------------------------------
    private fun batteryReport(): String {
        val status = SystemStatusReader.read(appContext)
        val level = status.batteryPercent
        val head = if (level >= 100) "A bateria está completa, em 100 por cento." else "A bateria está em $level por cento"
        return when {
            level >= 100 -> if (status.charging) "$head O celular ainda está ligado no carregador." else head
            status.charging -> "$head e o celular está carregando."
            level <= 15 -> "$head e o celular não está carregando. Está baixa, vale colocar para carregar."
            else -> "$head e o celular não está carregando."
        }
    }

    private companion object {
        const val TAG = "DeviceControlHelper"
    }
}

// ======================================================================
// Interpretação do texto falado (Kotlin puro, testável fora do Android)
// ======================================================================

internal sealed interface DeviceCommand {
    /** on = null significa "alternar". */
    data class Torch(val on: Boolean?) : DeviceCommand

    /** percent = null: passo padrão (~10%). */
    data class VolumeChange(val up: Boolean, val percent: Int?) : DeviceCommand

    data class VolumeSet(val percent: Int) : DeviceCommand
    data object Mute : DeviceCommand
    data object Unmute : DeviceCommand
    data object VolumeQuery : DeviceCommand
    data class OpenApp(val name: String) : DeviceCommand
    data object Battery : DeviceCommand
}

internal object DeviceCommandParser {

    private val TORCH_ON = setOf("ligar", "liga", "ligue", "acender", "acende", "acenda", "ativar", "ativa", "ative", "abrir", "abre", "abra")
    private val TORCH_OFF = setOf("desligar", "desliga", "desligue", "apagar", "apaga", "apague", "desativar", "desativa", "desative")

    private val VOLUME_UP = setOf("aumentar", "aumenta", "aumente", "subir", "sobe", "suba", "elevar", "eleva", "eleve")
    private val VOLUME_DOWN = setOf("diminuir", "diminui", "diminua", "abaixar", "abaixa", "abaixe", "baixar", "baixa", "baixe", "reduzir", "reduz", "reduza")
    private val MUTE_WORDS = setOf("mutar", "muta", "mute", "silenciar", "silencia", "silencie", "mudo")
    private val UNMUTE_WORDS = setOf("desmutar", "desmuta", "desmute", "desmutado")
    private val UNMUTE_PHRASES = listOf("tirar do mudo", "tirar o mudo", "sair do mudo", "voltar o som", "ligar o som", "ativar o som", "reativar o som")

    private val BATTERY_NOT_A_STATUS_QUESTION = listOf(
        "economizar", "economia", "durar", "duracao", "melhorar", "trocar", "cuidar", "vida util", "estragar", "viciar",
    )

    private val OPEN_VERBS = setOf("abrir", "abre", "abra", "iniciar", "inicia", "inicie", "executar", "execute", "lancar", "lance")
    private val LEADING_NOISE = setOf("jarvis", "por", "favor", "pode", "poderia", "voce", "consegue", "quero", "queria", "gostaria", "preciso", "de", "que", "ai", "ei", "entao", "agora")
    private val APP_FILLERS = setOf("o", "a", "os", "as", "aplicativo", "app", "aplicacao", "programa", "do", "da", "de", "no", "na", "meu", "minha", "pra", "para", "por", "favor", "ai")

    private val NUMBER_PREPOSITIONS = setOf("em", "para", "no", "na", "a", "ate")

    private val UNITS = mapOf(
        "zero" to 0, "um" to 1, "uma" to 1, "dois" to 2, "duas" to 2, "tres" to 3, "quatro" to 4, "cinco" to 5,
        "seis" to 6, "sete" to 7, "oito" to 8, "nove" to 9, "dez" to 10, "onze" to 11, "doze" to 12, "treze" to 13,
        "catorze" to 14, "quatorze" to 14, "quinze" to 15, "dezesseis" to 16, "dezessete" to 17, "dezoito" to 18,
        "dezenove" to 19, "vinte" to 20, "trinta" to 30, "quarenta" to 40, "cinquenta" to 50, "sessenta" to 60,
        "setenta" to 70, "oitenta" to 80, "noventa" to 90, "cem" to 100, "cento" to 100,
    )
    private val TENS = setOf("vinte", "trinta", "quarenta", "cinquenta", "sessenta", "setenta", "oitenta", "noventa")

    fun parse(text: String): DeviceCommand? {
        val norm = SpeechParser.normalize(text)
        if (norm.isEmpty()) return null
        val words = norm.split(' ')
        val wordSet = words.toSet()

        fun has(vararg candidates: String) = candidates.any { it in wordSet }
        fun hasAny(candidates: Set<String>) = words.any { it in candidates }
        fun phrase(vararg parts: String) = parts.any { norm.contains(it) }

        // --- lanterna ---
        if (has("lanterna") || phrase("luz do celular", "luz do telefone")) {
            return when {
                hasAny(TORCH_OFF) -> DeviceCommand.Torch(false)
                hasAny(TORCH_ON) -> DeviceCommand.Torch(true)
                else -> DeviceCommand.Torch(null)
            }
        }

        // --- bateria ---
        val asksBattery = has("bateria") ||
            (has("carregando") && has("celular", "telefone", "estou", "esta"))
        if (asksBattery && BATTERY_NOT_A_STATUS_QUESTION.none { norm.contains(it) }) {
            return DeviceCommand.Battery
        }

        // --- mudo ---
        if (hasAny(UNMUTE_WORDS) || UNMUTE_PHRASES.any { norm.contains(it) }) return DeviceCommand.Unmute
        if (hasAny(MUTE_WORDS) || phrase("tirar o som", "zerar o volume")) return DeviceCommand.Mute

        // --- volume ---
        if (has("volume", "som")) {
            val up = hasAny(VOLUME_UP) || phrase("mais alto", "mais forte")
            val down = hasAny(VOLUME_DOWN) || phrase("mais baixo", "mais fraco")

            if (has("volume") && has("maximo")) return DeviceCommand.VolumeSet(100)
            if (has("volume") && has("minimo")) return DeviceCommand.VolumeSet(5)

            val number = findNumber(words, norm)
            if (number != null && number.value in 0..100) {
                val absolute = number.previous == "para" || number.previous == "ate"
                return when {
                    up && !down && !absolute -> DeviceCommand.VolumeChange(true, number.value)
                    down && !up && !absolute -> DeviceCommand.VolumeChange(false, number.value)
                    else -> DeviceCommand.VolumeSet(number.value)
                }
            }
            if (up && !down) return DeviceCommand.VolumeChange(true, null)
            if (down && !up) return DeviceCommand.VolumeChange(false, null)
            if (has("volume") && has("qual", "quanto")) return DeviceCommand.VolumeQuery
        }

        // --- abrir aplicativo ---
        val rest = words.dropWhile { it in LEADING_NOISE }
        if (rest.isNotEmpty() && rest.first() in OPEN_VERBS) {
            val name = rest.drop(1).filter { it !in APP_FILLERS }
            if (name.isNotEmpty() && name.size <= 5) return DeviceCommand.OpenApp(name.joinToString(" "))
        }
        return null
    }

    private class Found(val value: Int, val previous: String?)

    /**
     * Primeiro número da frase (algarismos ou por extenso). Para não confundir "um pouco" com
     * "1%", números por extenso só valem com "por cento" ou depois de em/para/no/na/a/até.
     */
    private fun findNumber(words: List<String>, norm: String): Found? {
        val hasPercentWord = norm.contains("por cento")
        var i = 0
        while (i < words.size) {
            val word = words[i]
            val previous = words.getOrNull(i - 1)

            val digits = word.toIntOrNull()
            if (digits != null && word.length <= 3) return Found(digits, previous)

            val unit = UNITS[word]
            if (unit != null) {
                var value = unit
                var consumed = 1
                if (word in TENS && words.getOrNull(i + 1) == "e") {
                    val extra = UNITS[words.getOrNull(i + 2) ?: ""]
                    if (extra != null && extra in 1..9) {
                        value = unit + extra
                        consumed = 3
                    }
                }
                val isArticle = (word == "um" || word == "uma") && !hasPercentWord
                if (!isArticle && (hasPercentWord || previous in NUMBER_PREPOSITIONS)) {
                    return Found(value, previous)
                }
                i += consumed
                continue
            }
            i++
        }
        return null
    }
}

/** Escolhe, entre os apps instalados, o que melhor combina com o nome falado. */
internal object AppMatcher {

    data class Candidate(val label: String, val packageName: String)

    /** Apelidos (sem acento e sem espaço) -> nome real. */
    private val ALIASES = mapOf(
        "zap" to "whatsapp", "zapzap" to "whatsapp", "whats" to "whatsapp", "wpp" to "whatsapp",
        "insta" to "instagram", "face" to "facebook", "ajustes" to "configuracoes",
        "config" to "configuracoes", "configuracao" to "configuracoes", "setting" to "configuracoes",
        "settings" to "configuracoes", "yt" to "youtube", "ytmusic" to "youtubemusic",
        "mapa" to "maps", "mapas" to "maps", "alarme" to "relogio",
    )

    fun best(spoken: String, candidates: List<Candidate>): Candidate? {
        var s = compact(spoken)
        if (s.isEmpty()) return null
        s = ALIASES[s] ?: s

        var best: Candidate? = null
        var bestScore = 0
        for (candidate in candidates) {
            val label = compact(candidate.label)
            if (label.isEmpty()) continue
            val score = score(s, label)
            val better = score > bestScore ||
                (score == bestScore && best != null && candidate.label.length < best.label.length)
            if (score >= MIN_SCORE && better) {
                best = candidate
                bestScore = score
            }
        }
        return best
    }

    private fun score(spoken: String, label: String): Int = when {
        spoken == label -> 100
        spoken.length >= 3 && label.length >= 3 && (label.startsWith(spoken) || spoken.startsWith(label)) -> 80
        spoken.length >= 5 && editDistance(spoken, label) <= 1 -> 75
        spoken.length >= 4 && label.contains(spoken) -> 60
        spoken.length >= 8 && editDistance(spoken, label) <= 2 -> 65
        else -> 0
    }

    private fun compact(text: String): String = SpeechParser.normalize(text).replace(" ", "")

    private fun editDistance(a: String, b: String): Int {
        if (abs(a.length - b.length) > 3) return 99
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            val tmp = previous
            previous = current
            current = tmp
        }
        return previous[b.length]
    }

    private const val MIN_SCORE = 60
}
