package com.jarvis.assistant.data

/** Canal usado para a mensagem de bom dia ao contato favorito. */
enum class MessageChannel { WHATSAPP, SMS }

/**
 * Todas as configurações do Jarvis, salvas localmente via Preferences DataStore
 * (ver [SettingsRepository]). Os valores padrão valem na primeira execução.
 */
data class JarvisSettings(
    // ---- Escuta ----
    /** Usuário quer a escuta contínua ligada (inclusive com a tela apagada). */
    val listeningEnabled: Boolean = false,
    /** Palavra de ativação (comparada sem diferenciar maiúsculas/acentos). */
    val wakeWord: String = DEFAULT_WAKE_WORD,
    /** Pasta interna (filesDir) onde o modelo Vosk foi copiado. Vazio = não configurado. */
    val voskModelPath: String = "",
    val voskModelName: String = "",

    // ---- Voz (TextToSpeech) ----
    val voiceRate: Float = 1.0f,    // 0.5 .. 2.0
    val voicePitch: Float = 1.0f,   // 0.5 .. 2.0

    // ---- Música de abertura ----
    val musicUri: String = "",      // content:// escolhido no seletor de arquivos
    val musicName: String = "",
    /** Segundos de música antes de o Jarvis começar a falar. */
    val musicLeadSeconds: Int = 20,
    val musicVolume: Float = 0.8f,  // 0.0 .. 1.0

    // ---- Clima (Open-Meteo) ----
    val weatherCity: String = "São Paulo",
    val latitude: Double = -23.5505,
    val longitude: Double = -46.6333,

    // ---- Contato favorito ----
    val favoriteName: String = "",
    val favoritePhone: String = "",
    val goodMorningText: String = "Bom dia! Espero que o seu dia seja ótimo.",
    val messageChannel: MessageChannel = MessageChannel.WHATSAPP,

    // ---- IA local (llama.cpp) ----
    /** Arquivo .gguf copiado para a memória interna do app. Vazio = não configurado. */
    val aiModelPath: String = "",
    val aiModelName: String = "",
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    val aiMaxTokens: Int = 200,        // 32 .. 1024
    val aiTemperature: Float = 0.7f,   // 0.0 .. 1.5
) {
    val hasMusic: Boolean get() = musicUri.isNotBlank()
    val hasFavoriteContact: Boolean get() = favoritePhone.isNotBlank()
    val hasVoskModel: Boolean get() = voskModelPath.isNotBlank()
    val hasAiModel: Boolean get() = aiModelPath.isNotBlank()

    companion object {
        const val DEFAULT_WAKE_WORD = "Jarvis"

        const val DEFAULT_SYSTEM_PROMPT =
            "Você é o Jarvis, um assistente pessoal por voz. " +
                "Responda sempre em português do Brasil, de forma natural e curta " +
                "(no máximo 3 frases). Não use markdown, listas, símbolos nem emojis, " +
                "porque a sua resposta será lida em voz alta."
    }
}
