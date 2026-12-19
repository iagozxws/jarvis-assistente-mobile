package com.jarvis.assistant.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

// ======================================================================
// Modelo Vosk (carregado uma vez e compartilhado)
// ======================================================================

/**
 * Guarda o modelo Vosk (pasta copiada pelo ModelImporter). Carregar leva alguns
 * segundos, então é feito uma única vez e reaproveitado pelo [WakeWordDetector] e
 * pelo [SpeechListener].
 *
 * Ao fechar: pare o detector (`stopAndAwait`) ANTES de chamar [close].
 */
class VoskModelHolder {

    @Volatile
    var model: Model? = null
        private set

    @Volatile
    private var loadedPath: String? = null

    suspend fun load(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (model != null && loadedPath == path) return@withContext Result.success(Unit)
        close()

        if (!File(path, "am/final.mdl").isFile) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Modelo Vosk não encontrado. Escolha a pasta ou o .zip do vosk-model-small-pt-0.3 nas configurações."
                )
            )
        }
        try {
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            model = Model(path)
            loadedPath = path
            Result.success(Unit)
        } catch (t: Throwable) {
            Log.e("VoskModelHolder", "Falha ao carregar o modelo", t)
            Result.failure(IllegalStateException("Falha ao carregar o modelo Vosk: ${t.message}", t))
        }
    }

    fun close() {
        val m = model
        model = null
        loadedPath = null
        m?.close()
    }
}

// ======================================================================
// Utilitários de áudio/JSON compartilhados com o SpeechListener
// ======================================================================
internal object VoskAudio {

    const val SAMPLE_RATE = 16_000

    /** 200 ms de áudio por leitura. */
    const val CHUNK_SAMPLES = 3_200

    /** Abre o microfone em 16 kHz mono PCM16 (formato exigido pelo Vosk). */
    @SuppressLint("MissingPermission")
    fun openRecorder(): AudioRecord {
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) throw IOException("Microfone indisponível neste aparelho.")

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBytes, SAMPLE_RATE)           // ~0,5 s de buffer
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("Não foi possível abrir o microfone (permissão negada ou em uso por outro app).")
        }
        return recorder
    }

    fun hasMicPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** {"text": "..."} -> "..." */
    fun text(json: String): String =
        runCatching { JSONObject(json).optString("text") }.getOrDefault("")

    /** {"partial": "..."} -> "..." */
    fun partial(json: String): String =
        runCatching { JSONObject(json).optString("partial") }.getOrDefault("")
}

// ======================================================================
// Detector da palavra de ativação
// ======================================================================

interface WakeWordListener {
    /** Chamado na thread principal. O detector já se pausou sozinho (microfone liberado). */
    fun onWakeWord(heard: String)

    /** Chamado na thread principal. O detector parou; o serviço decide se tenta de novo. */
    fun onFailure(message: String)
}

/**
 * Escuta contínua e offline com o Vosk, procurando a palavra de ativação.
 *
 * Usamos nosso próprio laço de captura (AudioRecord + Recognizer) em vez do SpeechService
 * do Vosk porque, se o microfone falha, o SpeechService derruba o app inteiro com uma
 * exceção numa thread interna. Aqui qualquer erro vira [WakeWordListener.onFailure].
 *
 * Ao detectar a palavra, o detector se PAUSA sozinho e libera o microfone, para que a
 * rotina possa usá-lo (SpeechListener). Chame [resume] quando a rotina terminar.
 */
class WakeWordDetector(
    context: Context,
    private val modelHolder: VoskModelHolder,
    private val listener: WakeWordListener,
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private class Session {
        val stop = AtomicBoolean(false)

        @Volatile
        var thread: Thread? = null
    }

    @Volatile private var session: Session? = null
    @Volatile private var wakeWord: String = ""

    val isRunning: Boolean get() = session != null

    /** Começa (ou reinicia, com outra palavra) a escuta. */
    @Synchronized
    fun start(wakeWord: String): Boolean {
        stopSession()
        this.wakeWord = wakeWord

        val model = modelHolder.model
        if (model == null) {
            postFailure("O modelo Vosk não está carregado.")
            return false
        }
        if (!VoskAudio.hasMicPermission(appContext)) {
            postFailure("Permissão de microfone não concedida.")
            return false
        }

        val s = Session()
        session = s
        val t = Thread({ runSession(s, model, wakeWord) }, "jarvis-wake")
        s.thread = t
        t.start()
        return true
    }

    /** Volta a escutar com a última palavra configurada. */
    @Synchronized
    fun resume(): Boolean = if (wakeWord.isNotBlank()) start(wakeWord) else false

    /** Pausa sem esperar (a thread termina sozinha em até ~200 ms e libera o microfone). */
    @Synchronized
    fun pause() = stopSession()

    /** Pausa e espera o microfone ser realmente liberado. Use antes de ouvir respostas. */
    suspend fun pauseAndAwait() {
        val s = synchronized(this) {
            val current = session
            session = null
            current
        } ?: return
        s.stop.set(true)
        val t = s.thread ?: return
        withContext(Dispatchers.IO) { t.join(2_000) }
    }

    fun stop() = pause()

    private fun stopSession() {
        session?.stop?.set(true)
        session = null
    }

    // ------------------------------------------------------------------
    private fun runSession(s: Session, model: Model, word: String) {
        var recognizer: Recognizer? = null
        var recorder: AudioRecord? = null
        try {
            recognizer = Recognizer(model, VoskAudio.SAMPLE_RATE.toFloat())
            recorder = VoskAudio.openRecorder()
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("O microfone está em uso por outro app.")
            }
            Log.i(TAG, "Escutando a palavra de ativação \"$word\"")

            val buffer = ShortArray(VoskAudio.CHUNK_SAMPLES)
            var readErrors = 0

            while (!s.stop.get()) {
                val n = recorder.read(buffer, 0, buffer.size)
                if (n < 0) {
                    // Erro de leitura (ex.: sistema de áudio reiniciou). Tolera alguns, depois desiste.
                    if (++readErrors > 5) throw IOException("Falha ao ler o microfone (código $n).")
                    Thread.sleep(100)
                    continue
                }
                readErrors = 0
                if (n == 0) continue

                val heard = if (recognizer.acceptWaveForm(buffer, n)) {
                    VoskAudio.text(recognizer.getResult())
                } else {
                    VoskAudio.partial(recognizer.getPartialResult())
                }

                if (heard.isNotBlank() && WakeWordMatcher.matches(heard, word)) {
                    // Só o primeiro a parar a sessão avisa (evita aviso duplicado).
                    if (!s.stop.getAndSet(true)) {
                        synchronized(this) { if (session === s) session = null }
                        Log.i(TAG, "Palavra de ativação detectada em: \"$heard\"")
                        mainHandler.post { listener.onWakeWord(heard) }
                    }
                    break
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Escuta interrompida", t)
            if (!s.stop.getAndSet(true)) {
                synchronized(this) { if (session === s) session = null }
                postFailure(t.message ?: "Erro desconhecido na escuta.")
            }
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            runCatching { recognizer?.close() }
        }
    }

    private fun postFailure(message: String) {
        mainHandler.post { listener.onFailure(message) }
    }

    private companion object {
        const val TAG = "WakeWordDetector"
    }
}
