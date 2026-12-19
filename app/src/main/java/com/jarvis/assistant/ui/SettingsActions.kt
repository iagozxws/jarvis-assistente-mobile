package com.jarvis.assistant.ui

import com.jarvis.assistant.data.JarvisSettings

/** Progresso da cópia de um modelo grande (.gguf, Vosk) para a memória do app. */
data class ImportUiState(
    val active: Boolean = false,
    val label: String = "",
    /** 0f..1f, ou -1f se o tamanho total é desconhecido. */
    val progress: Float = 0f,
    val error: String? = null,
)

/**
 * Tudo que a tela de configurações pede à Activity (seletores de arquivo, permissões,
 * atalhos da Xiaomi...). A MainActivity implementa; a tela só chama.
 */
interface SettingsActions {
    fun onBack()
    fun onUpdate(transform: (JarvisSettings) -> JarvisSettings)
    fun onToggleListening()
    fun onGrantPermissions()
    fun onOpenAppSettings()

    fun onPickMusic()
    fun onPickAiModel()
    fun onPickVoskFolder()
    fun onPickVoskZip()

    fun onOpenAutostart()
    fun onOpenBatterySaver()
    fun onOpenBackgroundPopups()
}
