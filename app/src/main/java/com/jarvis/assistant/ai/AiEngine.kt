package com.jarvis.assistant.ai

/**
 * Interface do motor de IA do passo 7 ("No que posso ajudar?").
 * A implementação padrão é [LlamaEngine] (llama.cpp + .gguf); qualquer outra
 * (outro modelo, outro backend) pode ser plugada sem mexer no resto do app.
 */
interface AiEngine {

    val isLoaded: Boolean

    /** Carrega o modelo. Se já estiver carregado com o mesmo arquivo, não faz nada. */
    suspend fun load(modelPath: String): Result<Unit>

    /**
     * Envia uma mensagem e devolve a resposta completa. O histórico da conversa é mantido
     * internamente (veja [resetConversation]).
     *
     * @param onPartial recebe o texto acumulado enquanto é gerado (chamado fora da thread
     *                  principal).
     */
    suspend fun chat(
        userMessage: String,
        systemPrompt: String,
        maxTokens: Int = 200,
        temperature: Float = 0.7f,
        onPartial: ((String) -> Unit)? = null,
    ): Result<String>

    /** Interrompe a geração em andamento (pode ser chamado de qualquer thread). */
    fun cancel()

    /** Esquece o histórico (nova conversa). */
    fun resetConversation()

    /** Libera o modelo da memória. */
    suspend fun unload()
}

/**
 * Limpa o texto do modelo para a voz: remove markdown, marcadores de lista e emojis,
 * que o TextToSpeech leria em voz alta ("asterisco asterisco...").
 */
fun String.forSpeech(): String = this
    .replace(Regex("(?m)^\\s*([-•]|\\d+[.)])\\s+"), "")
    .replace(Regex("[*_#`>~|]+"), " ")
    .replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]"), "")
    .replace(Regex("\\s+"), " ")
    .trim()
