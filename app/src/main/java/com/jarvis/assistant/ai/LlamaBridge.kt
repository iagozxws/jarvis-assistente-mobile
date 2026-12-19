package com.jarvis.assistant.ai

/**
 * Chamado pelo código nativo (llama_jni.cpp) a cada trecho de texto gerado.
 * Os bytes são UTF-8 completo (nunca um caractere cortado no meio).
 * Retorne `false` para interromper a geração.
 */
fun interface TokenCallback {
    fun onToken(bytes: ByteArray): Boolean
}

/**
 * Ponte JNI com o llama.cpp. Os nomes das funções precisam bater exatamente com
 * `Java_com_jarvis_assistant_ai_LlamaBridge_*` em cpp/llama_jni.cpp.
 *
 * Use [LlamaEngine] em vez de chamar isto diretamente.
 */
object LlamaBridge {

    init {
        System.loadLibrary("jarvis_llama")
    }

    /** Retorna um handle (> 0) ou 0 em caso de erro (veja [nativeLastError]). */
    external fun nativeLoad(modelPath: String, nCtx: Int, nThreads: Int): Long

    /**
     * Retorna: >= 0 tokens gerados | -1 erro | -2 prompt maior que o contexto.
     */
    external fun nativeGenerate(
        handle: Long,
        prompt: ByteArray,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        callback: TokenCallback,
    ): Int

    external fun nativeCancel(handle: Long)

    external fun nativeUnload(handle: Long)

    external fun nativeLastError(): String
}
