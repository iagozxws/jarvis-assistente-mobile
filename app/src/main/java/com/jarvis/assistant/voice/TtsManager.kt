package com.jarvis.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Voz do Jarvis (TextToSpeech nativo do Android, gratuito e offline quando a voz
 * pt-BR está instalada).
 *
 * Uso:
 *   val tts = TtsManager(context)
 *   if (tts.init()) tts.speak("Bom dia!", rate = 1.0f, pitch = 1.0f)   // suspende até terminar
 *
 * [speak] só retorna depois que a fala acabou, então a rotina matinal pode simplesmente
 * chamar um passo após o outro. Cancelar a coroutine interrompe a fala na hora.
 */
class TtsManager(context: Context) {

    private val appContext = context.applicationContext

    @Volatile private var tts: TextToSpeech? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val counter = AtomicLong()

    @Volatile var isReady: Boolean = false
        private set

    /** false = o celular não tem voz em português instalada (ver [ACTION_INSTALL] na UI). */
    @Volatile var portugueseAvailable: Boolean = false
        private set

    // ------------------------------------------------------------------
    suspend fun init(): Boolean {
        if (isReady) return true

        val status = CompletableDeferred<Int>()
        val engine = TextToSpeech(appContext) { s -> status.complete(s) }
        tts = engine

        val result = withTimeoutOrNull(INIT_TIMEOUT_MS) { status.await() }
        if (result != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TextToSpeech não iniciou (status=$result)")
            engine.shutdown()
            tts = null
            return false
        }

        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        engine.setOnUtteranceProgressListener(listener)

        var lang = engine.setLanguage(Locale.forLanguageTag("pt-BR"))
        if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
            lang = engine.setLanguage(Locale.forLanguageTag("pt"))
        }
        portugueseAvailable = lang != TextToSpeech.LANG_MISSING_DATA && lang != TextToSpeech.LANG_NOT_SUPPORTED
        if (!portugueseAvailable) Log.w(TAG, "Nenhuma voz em português instalada")

        pickBestVoice(engine)
        isReady = true
        return true
    }

    // ------------------------------------------------------------------
    /**
     * Fala [text] e suspende até terminar.
     * @return true se falou até o fim; false se falhou ou foi interrompido por [stop].
     */
    suspend fun speak(text: String, rate: Float = 1.0f, pitch: Float = 1.0f): Boolean {
        val engine = tts
        if (!isReady || engine == null) return false

        val chunks = splitForSpeech(text)
        if (chunks.isEmpty()) return true

        engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        engine.setPitch(pitch.coerceIn(0.5f, 2.0f))

        for (chunk in chunks) {
            if (!speakChunk(engine, chunk)) return false
        }
        return true
    }

    private suspend fun speakChunk(engine: TextToSpeech, chunk: String): Boolean {
        val id = "jarvis-${counter.incrementAndGet()}"
        val done = CompletableDeferred<Boolean>()
        pending[id] = done

        val rc = engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, id)
        if (rc != TextToSpeech.SUCCESS) {
            pending.remove(id)
            return false
        }
        return try {
            done.await()
        } catch (e: CancellationException) {
            engine.stop()               // coroutine cancelada => cala a voz imediatamente
            throw e
        } finally {
            pending.remove(id)
        }
    }

    /** Interrompe a fala atual (quem estava em [speak] recebe false). */
    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        isReady = false
        val engine = tts
        engine?.stop()
        engine?.shutdown()
        tts = null
        pending.values.forEach { it.complete(false) }
        pending.clear()
    }

    // ------------------------------------------------------------------
    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            utteranceId?.let { pending.remove(it)?.complete(true) }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            utteranceId?.let { pending.remove(it)?.complete(false) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            Log.w(TAG, "Erro de TTS: $errorCode")
            utteranceId?.let { pending.remove(it)?.complete(false) }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            utteranceId?.let { pending.remove(it)?.complete(false) }
        }
    }

    /** Prefere voz pt-BR que funcione offline (não depende de internet) e de maior qualidade. */
    private fun pickBestVoice(engine: TextToSpeech) {
        val voices: Set<Voice> = runCatching { engine.voices }.getOrNull().orEmpty()
        val best = voices
            .filter { it.locale.language == "pt" }
            .filter { it.features?.contains("notInstalled") != true }
            .sortedWith(
                compareByDescending<Voice> { it.locale.country == "BR" }
                    .thenBy { it.isNetworkConnectionRequired }
                    .thenByDescending { it.quality }
            )
            .firstOrNull()
        if (best != null) {
            engine.setVoice(best)
            Log.i(TAG, "Voz escolhida: ${best.name} (offline=${!best.isNetworkConnectionRequired})")
        }
    }

    companion object {
        private const val TAG = "TtsManager"
        private const val INIT_TIMEOUT_MS = 10_000L
        private const val MAX_CHUNK = 300

        /** Intent para a UI oferecer a instalação da voz em português quando faltar. */
        const val ACTION_INSTALL = TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA

        /**
         * Quebra o texto em trechos de até [MAX_CHUNK] caracteres, respeitando o fim das
         * frases. O TTS tem limite de tamanho por chamada e trechos curtos começam a falar
         * mais rápido e podem ser interrompidos com mais precisão.
         */
        internal fun splitForSpeech(text: String): List<String> {
            val clean = text.trim()
            if (clean.isEmpty()) return emptyList()

            val chunks = ArrayList<String>()
            val current = StringBuilder()

            fun flush() {
                if (current.isNotEmpty()) {
                    chunks.add(current.toString().trim())
                    current.setLength(0)
                }
            }

            for (sentence in clean.split(Regex("(?<=[.!?…])\\s+"))) {
                if (sentence.length > MAX_CHUNK) {
                    flush()
                    val line = StringBuilder()
                    for (word in sentence.split(' ')) {
                        if (line.isNotEmpty() && line.length + word.length + 1 > MAX_CHUNK) {
                            chunks.add(line.toString())
                            line.setLength(0)
                        }
                        if (line.isNotEmpty()) line.append(' ')
                        line.append(word)
                    }
                    if (line.isNotEmpty()) chunks.add(line.toString())
                } else {
                    if (current.isNotEmpty() && current.length + sentence.length + 1 > MAX_CHUNK) flush()
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(sentence)
                }
            }
            flush()
            return chunks.filter { it.isNotBlank() }
        }
    }
}
