package com.jarvis.assistant.ai

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * [AiEngine] baseado em llama.cpp, otimizado para resposta rápida em CPU mobile (Redmi 15).
 */
class LlamaEngine(
    private val contextSize: Int = 1024,
    private val threads: Int = defaultThreads(),
) : AiEngine {

    private val dispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "jarvis-llama").apply { priority = Thread.MAX_PRIORITY }
        }.asCoroutineDispatcher()

    private val lock = Any()

    @Volatile private var handle: Long = 0L
    @Volatile private var loadedPath: String? = null
    @Volatile private var history: List<ChatTurn> = emptyList()

    override val isLoaded: Boolean get() = handle != 0L

    // ------------------------------------------------------------------
    override suspend fun load(modelPath: String): Result<Unit> = withContext(dispatcher) {
        if (handle != 0L && loadedPath == modelPath) {
            return@withContext Result.success(Unit)
        }
        freeModel()

        val file = File(modelPath)
        if (!file.isFile || file.length() < MIN_MODEL_BYTES) {
            return@withContext Result.failure(
                IllegalStateException("Arquivo do modelo de IA não encontrado. Escolha o .gguf nas configurações.")
            )
        }

        val h = try {
            LlamaBridge.nativeLoad(modelPath, contextSize, threads)
        } catch (t: Throwable) {
            Log.e(TAG, "Biblioteca nativa indisponível", t)
            return@withContext Result.failure(
                IllegalStateException("Biblioteca nativa do llama.cpp indisponível neste build.", t)
            )
        }
        if (h == 0L) {
            return@withContext Result.failure(IllegalStateException(lastNativeError()))
        }

        synchronized(lock) { handle = h }
        loadedPath = modelPath
        history = emptyList()
        Log.i(TAG, "Modelo carregado: ${file.name} (ctx=$contextSize, threads=$threads)")
        Result.success(Unit)
    }

    // ------------------------------------------------------------------
    override suspend fun chat(
        userMessage: String,
        systemPrompt: String,
        maxTokens: Int,
        temperature: Float,
        onPartial: ((String) -> Unit)?,
    ): Result<String> = withContext(dispatcher) {
        val h = handle
        if (h == 0L) {
            return@withContext Result.failure(IllegalStateException("Modelo de IA não carregado."))
        }
        val message = userMessage.trim()
        if (message.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Mensagem vazia."))
        }

        val job: Job? = currentCoroutineContext()[Job]
        var turns: List<ChatTurn> = history.takeLast(MAX_HISTORY_TURNS)
        var attempt = 0

        // Limita a resposta a no máximo 140 tokens para evitar longas esperas na voz
        val effectiveMaxTokens = maxTokens.coerceIn(32, 140)

        while (attempt++ < MAX_ATTEMPTS) {
            val prompt = Llama3Prompt.build(systemPrompt, turns, message)
            val out = ByteArrayOutputStream()

            val rc = LlamaBridge.nativeGenerate(
                h,
                prompt.toByteArray(Charsets.UTF_8),
                effectiveMaxTokens,
                temperature,
                TOP_P,
                TokenCallback { bytes ->
                    out.write(bytes)
                    onPartial?.invoke(String(out.toByteArray(), Charsets.UTF_8))
                    job?.isActive != false
                },
            )

            currentCoroutineContext().ensureActive()

            when {
                rc == RC_PROMPT_TOO_LONG && turns.isNotEmpty() -> {
                    turns = turns.drop(2)
                }
                rc < 0 -> {
                    return@withContext Result.failure(
                        IllegalStateException(
                            if (rc == RC_PROMPT_TOO_LONG) "O System Prompt é grande demais para o contexto."
                            else lastNativeError()
                        )
                    )
                }
                else -> {
                    val reply = String(out.toByteArray(), Charsets.UTF_8).trim()
                    if (reply.isEmpty()) {
                        return@withContext Result.failure(IllegalStateException("O modelo não gerou resposta."))
                    }
                    history = (turns + ChatTurn(ChatRole.USER, message) + ChatTurn(ChatRole.ASSISTANT, reply))
                        .takeLast(MAX_HISTORY_TURNS)
                    return@withContext Result.success(reply)
                }
            }
        }
        Result.failure(IllegalStateException("Não foi possível montar o prompt dentro do contexto."))
    }

    // ------------------------------------------------------------------
    override fun cancel() {
        synchronized(lock) {
            if (handle != 0L) LlamaBridge.nativeCancel(handle)
        }
    }

    override fun resetConversation() {
        history = emptyList()
    }

    override suspend fun unload() {
        cancel()
        withContext(dispatcher) { freeModel() }
    }

    // ------------------------------------------------------------------
    private fun freeModel() {
        val h = synchronized(lock) {
            val current = handle
            handle = 0L
            current
        }
        if (h != 0L) LlamaBridge.nativeUnload(h)
        loadedPath = null
        history = emptyList()
    }

    private fun lastNativeError(): String =
        runCatching { LlamaBridge.nativeLastError() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "Erro desconhecido no motor de IA."

    companion object {
        private const val TAG = "LlamaEngine"
        private const val TOP_P = 0.9f
        private const val MAX_HISTORY_TURNS = 2          // Apenas a última troca (evita reprocessar texto antigo)
        private const val MAX_ATTEMPTS = 4
        private const val RC_PROMPT_TOO_LONG = -2
        private const val MIN_MODEL_BYTES = 10L * 1024 * 1024

        /** 4 threads (os 4 núcleos de desempenho Cortex-A73 do Snapdragon 685 no Redmi 15). */
        fun defaultThreads(): Int = 4
    }
}
