package com.jarvis.assistant.routine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Toca o MP3 de abertura (passo 1) com controle de volume e fade-out.
 *
 * Pede o foco de áudio ao começar, o que pausa outros apps de música durante a rotina;
 * o foco é devolvido em [release].
 *
 * O arquivo vem de uma URI `content://` do seletor de documentos: a tela de configurações
 * precisa ter chamado `takePersistableUriPermission` ao escolher o arquivo.
 */
class MusicPlayer(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    @Volatile private var player: MediaPlayer? = null
    @Volatile private var focusRequest: AudioFocusRequest? = null
    @Volatile private var volume: Float = 1f
    @Volatile private var completed: Boolean = false

    val isPlaying: Boolean
        get() = !completed && runCatching { player?.isPlaying == true }.getOrDefault(false)

    /** Duração total da faixa em ms (0 se desconhecida). */
    val durationMs: Long
        get() = runCatching { (player?.duration ?: 0).toLong() }.getOrDefault(0L).coerceAtLeast(0L)

    /** Prepara e toca. Retorna false se o arquivo não abriu (sem permissão, apagado, formato inválido). */
    suspend fun start(uri: Uri, initialVolume: Float): Boolean = withContext(Dispatchers.Main) {
        release()
        volume = initialVolume.coerceIn(0f, 1f)
        completed = false
        requestFocus()

        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(appContext, uri)
            mp.isLooping = false
            mp.setVolume(volume, volume)
            mp.setOnCompletionListener { completed = true }

            val prepared = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    mp.setOnPreparedListener { if (cont.isActive) cont.resume(true) }
                    mp.setOnErrorListener { _, what, extra ->
                        Log.w(TAG, "Erro ao preparar a música: what=$what extra=$extra")
                        if (cont.isActive) cont.resume(false)
                        true
                    }
                    mp.prepareAsync()
                }
            } ?: false

            if (!prepared) {
                mp.release()
                abandonFocus()
                return@withContext false
            }

            mp.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Erro durante a reprodução: what=$what extra=$extra")
                completed = true
                true
            }
            mp.start()
            player = mp
            true
        } catch (e: CancellationException) {
            mp.release()
            abandonFocus()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Não foi possível tocar a música", e)
            mp.release()
            abandonFocus()
            false
        }
    }

    fun setVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        runCatching { player?.setVolume(volume, volume)
        // Abaixa o volume da música para 18% (fundo suave) em vez de desligar
music.setVolume((s.musicVolume * 0.18f).coerceAtLeast(0.05f))
        }
    }

    /** Baixa o volume gradualmente até zero e para a música. */
    suspend fun fadeOut(durationMs: Long = 3_000) {
        val mp = player ?: return
        val startVolume = volume
        val steps = 30
        val stepMs = (durationMs / steps).coerceAtLeast(16)
        for (i in 1..steps) {
            val v = startVolume * (1f - i / steps.toFloat())
            runCatching { mp.setVolume(v, v) }
            delay(stepMs)
        }
        stop()
    }

    fun stop() {
        runCatching { player?.stop() }
        completed = true
    }

    /** Para, libera o player e devolve o foco de áudio. */
    fun release() {
        val mp = player
        player = null
        if (mp != null) {
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        completed = true
        abandonFocus()
    }

    private fun requestFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { _ -> }
            .build()
        focusRequest = request
        audioManager?.requestAudioFocus(request)
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private companion object {
        const val TAG = "MusicPlayer"
        const val PREPARE_TIMEOUT_MS = 12_000L
    }
}
