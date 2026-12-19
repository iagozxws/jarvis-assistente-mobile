package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.media.AudioRecord
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.vosk.Recognizer
import kotlin.coroutines.resume

/**
 * Ouve a resposta do usuário nos passos 4, 5, 6 e 7 da rotina.
 *
 * Ordem de tentativa:
 *  1. `SpeechRecognizer` do Android (o que você pediu), em pt-BR, preferindo offline;
 *  2. se ele não existir / falhar (comum em alguns celulares Xiaomi sem o app do Google),
 *     cai automaticamente para o Vosk offline, que já está instalado.
 *
 * IMPORTANTE: o microfone só atende um por vez. Antes de chamar [listen], pause o
 * detector com `WakeWordDetector.pauseAndAwait()` e retome com `resume()` no fim.
 */
class SpeechListener(
    context: Context,
    private val modelHolder: VoskModelHolder,
    private val preferSystemRecognizer: Boolean = true,
) {
    private val appContext = context.applicationContext

    /** Depois de uma falha "séria" do reconhecedor do sistema, não perde tempo tentando de novo. */
    @Volatile private var systemRecognizerBroken = false

    /**
     * Ouve uma frase.
     * @param silenceTimeoutMs tempo máximo esperando o usuário COMEÇAR a falar.
     * @return o texto reconhecido, ou null se o usuário ficou em silêncio / não foi entendido.
     */
    suspend fun listen(silenceTimeoutMs: Long = 8_000): String? {
        if (!VoskAudio.hasMicPermission(appContext)) {
            Log.w(TAG, "Sem permissão de microfone")
            return null
        }

        if (preferSystemRecognizer && !systemRecognizerBroken && SpeechRecognizer.isRecognitionAvailable(appContext)) {
            when (val outcome = listenWithSystem(silenceTimeoutMs)) {
                is SystemOutcome.Text -> return outcome.value
                SystemOutcome.Silence -> return null
                is SystemOutcome.Failed -> {
                    Log.w(TAG, "SpeechRecognizer falhou (erro ${outcome.code}); usando Vosk")
                    systemRecognizerBroken = true
                }
            }
        }
        return listenWithVosk(silenceTimeoutMs)
    }

    // ------------------------------------------------------------------
    // 1) SpeechRecognizer do Android
    // ------------------------------------------------------------------
    private sealed interface SystemOutcome {
        data class Text(val value: String) : SystemOutcome
        data object Silence : SystemOutcome
        data class Failed(val code: Int) : SystemOutcome
    }

    private suspend fun listenWithSystem(silenceTimeoutMs: Long): SystemOutcome =
        withContext(Dispatchers.Main.immediate) {          // SpeechRecognizer exige a thread principal
            val recognizer = try {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } catch (e: Exception) {
                Log.w(TAG, "Não foi possível criar o SpeechRecognizer", e)
                return@withContext SystemOutcome.Failed(-1)
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
            }

            try {
                withTimeoutOrNull(silenceTimeoutMs + 12_000) {
                    suspendCancellableCoroutine<SystemOutcome> { cont ->
                        recognizer.setRecognitionListener(object : android.speech.RecognitionListener {
                            override fun onResults(results: Bundle?) {
                                val best = results
                                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                    ?.firstOrNull { it.isNotBlank() }
                                if (cont.isActive) {
                                    cont.resume(if (best != null) SystemOutcome.Text(best) else SystemOutcome.Silence)
                                }
                            }

                            override fun onError(error: Int) {
                                if (!cont.isActive) return
                                cont.resume(
                                    when (error) {
                                        SpeechRecognizer.ERROR_NO_MATCH,
                                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SystemOutcome.Silence
                                        else -> SystemOutcome.Failed(error)
                                    }
                                )
                            }

                            override fun onReadyForSpeech(params: Bundle?) = Unit
                            override fun onBeginningOfSpeech() = Unit
                            override fun onRmsChanged(rmsdB: Float) = Unit
                            override fun onBufferReceived(buffer: ByteArray?) = Unit
                            override fun onEndOfSpeech() = Unit
                            override fun onPartialResults(partialResults: Bundle?) = Unit
                            override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        })
                        recognizer.startListening(intent)
                    }
                } ?: SystemOutcome.Silence
            } finally {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }

    // ------------------------------------------------------------------
    // 2) Plano B: Vosk offline (reconhecimento livre, sem palavra-chave)
    // ------------------------------------------------------------------
    private suspend fun listenWithVosk(silenceTimeoutMs: Long): String? = withContext(Dispatchers.IO) {
        val model = modelHolder.model
        if (model == null) {
            Log.w(TAG, "Vosk indisponível para ouvir a resposta")
            return@withContext null
        }

        var recognizer: Recognizer? = null
        var recorder: AudioRecord? = null
        try {
            recognizer = Recognizer(model, VoskAudio.SAMPLE_RATE.toFloat())
            recorder = VoskAudio.openRecorder()
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) return@withContext null

            val buffer = ShortArray(VoskAudio.CHUNK_SAMPLES)
            val startedAt = SystemClock.elapsedRealtime()
            var spoke = false
            var lastPartial = ""

            while (true) {
                ensureActive()
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                if (!spoke && elapsed > silenceTimeoutMs) return@withContext null   // ninguém falou
                if (elapsed > silenceTimeoutMs + MAX_SPEECH_MS) break                // fala longa demais

                val n = recorder.read(buffer, 0, buffer.size)
                if (n < 0) break
                if (n == 0) continue

                if (recognizer.acceptWaveForm(buffer, n)) {
                    // O Vosk detectou uma pausa: a frase terminou.
                    val text = VoskAudio.text(recognizer.getResult())
                    if (text.isNotBlank()) return@withContext text
                } else {
                    val partial = VoskAudio.partial(recognizer.getPartialResult())
                    if (partial.isNotBlank()) {
                        spoke = true
                        lastPartial = partial
                    }
                }
            }
            VoskAudio.text(recognizer.getFinalResult()).ifBlank { lastPartial }.ifBlank { null }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Falha ao ouvir com o Vosk", t)
            null
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            runCatching { recognizer?.close() }
        }
    }

    private companion object {
        const val TAG = "SpeechListener"
        const val MAX_SPEECH_MS = 12_000L
    }
}
