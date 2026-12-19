package com.jarvis.assistant.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_settings")

/**
 * Acesso único às configurações. Use [get] para obter a instância
 * (funciona na Activity, no JarvisService e em qualquer lugar).
 *
 *  - [settings]  : Flow que emite sempre que algo muda (ideal para o Compose).
 *  - [current]   : leitura pontual (ideal para o Service).
 *  - [update]    : alteração atômica: `repo.update { it.copy(wakeWord = "Friday") }`.
 */
class SettingsRepository private constructor(context: Context) {

    private val store: DataStore<Preferences> = context.applicationContext.jarvisDataStore

    val settings: Flow<JarvisSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it.toSettings() }

    suspend fun current(): JarvisSettings = settings.first()

    suspend fun update(transform: (JarvisSettings) -> JarvisSettings) {
        store.edit { prefs ->
            prefs.write(transform(prefs.toSettings()))
        }
    }

    // ------------------------------------------------------------------
    // Chaves
    // ------------------------------------------------------------------
    private object Keys {
        val LISTENING_ENABLED = booleanPreferencesKey("listening_enabled")
        val WAKE_WORD = stringPreferencesKey("wake_word")
        val VOSK_MODEL_PATH = stringPreferencesKey("vosk_model_path")
        val VOSK_MODEL_NAME = stringPreferencesKey("vosk_model_name")

        val VOICE_RATE = floatPreferencesKey("voice_rate")
        val VOICE_PITCH = floatPreferencesKey("voice_pitch")

        val MUSIC_URI = stringPreferencesKey("music_uri")
        val MUSIC_NAME = stringPreferencesKey("music_name")
        val MUSIC_LEAD_SECONDS = intPreferencesKey("music_lead_seconds")
        val MUSIC_VOLUME = floatPreferencesKey("music_volume")

        val WEATHER_CITY = stringPreferencesKey("weather_city")
        val LATITUDE = doublePreferencesKey("latitude")
        val LONGITUDE = doublePreferencesKey("longitude")

        val FAVORITE_NAME = stringPreferencesKey("favorite_name")
        val FAVORITE_PHONE = stringPreferencesKey("favorite_phone")
        val GOOD_MORNING_TEXT = stringPreferencesKey("good_morning_text")
        val MESSAGE_CHANNEL = stringPreferencesKey("message_channel")

        val AI_MODEL_PATH = stringPreferencesKey("ai_model_path")
        val AI_MODEL_NAME = stringPreferencesKey("ai_model_name")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val AI_MAX_TOKENS = intPreferencesKey("ai_max_tokens")
        val AI_TEMPERATURE = floatPreferencesKey("ai_temperature")
    }

    // ------------------------------------------------------------------
    // Conversão Preferences <-> JarvisSettings (com limites de segurança)
    // ------------------------------------------------------------------
    private fun Preferences.toSettings(): JarvisSettings {
        val d = JarvisSettings()
        return JarvisSettings(
            listeningEnabled = this[Keys.LISTENING_ENABLED] ?: d.listeningEnabled,
            wakeWord = (this[Keys.WAKE_WORD] ?: d.wakeWord).ifBlank { JarvisSettings.DEFAULT_WAKE_WORD },
            voskModelPath = this[Keys.VOSK_MODEL_PATH] ?: d.voskModelPath,
            voskModelName = this[Keys.VOSK_MODEL_NAME] ?: d.voskModelName,

            voiceRate = (this[Keys.VOICE_RATE] ?: d.voiceRate).coerceIn(0.5f, 2.0f),
            voicePitch = (this[Keys.VOICE_PITCH] ?: d.voicePitch).coerceIn(0.5f, 2.0f),

            musicUri = this[Keys.MUSIC_URI] ?: d.musicUri,
            musicName = this[Keys.MUSIC_NAME] ?: d.musicName,
            musicLeadSeconds = (this[Keys.MUSIC_LEAD_SECONDS] ?: d.musicLeadSeconds).coerceIn(0, 600),
            musicVolume = (this[Keys.MUSIC_VOLUME] ?: d.musicVolume).coerceIn(0f, 1f),

            weatherCity = this[Keys.WEATHER_CITY] ?: d.weatherCity,
            latitude = (this[Keys.LATITUDE] ?: d.latitude).coerceIn(-90.0, 90.0),
            longitude = (this[Keys.LONGITUDE] ?: d.longitude).coerceIn(-180.0, 180.0),

            favoriteName = this[Keys.FAVORITE_NAME] ?: d.favoriteName,
            favoritePhone = this[Keys.FAVORITE_PHONE] ?: d.favoritePhone,
            goodMorningText = this[Keys.GOOD_MORNING_TEXT] ?: d.goodMorningText,
            messageChannel = runCatching { MessageChannel.valueOf(this[Keys.MESSAGE_CHANNEL] ?: "") }
                .getOrDefault(d.messageChannel),

            aiModelPath = this[Keys.AI_MODEL_PATH] ?: d.aiModelPath,
            aiModelName = this[Keys.AI_MODEL_NAME] ?: d.aiModelName,
            systemPrompt = (this[Keys.SYSTEM_PROMPT] ?: d.systemPrompt).ifBlank { JarvisSettings.DEFAULT_SYSTEM_PROMPT },
            aiMaxTokens = (this[Keys.AI_MAX_TOKENS] ?: d.aiMaxTokens).coerceIn(32, 1024),
            aiTemperature = (this[Keys.AI_TEMPERATURE] ?: d.aiTemperature).coerceIn(0f, 1.5f),
        )
    }

    private fun MutablePreferences.write(s: JarvisSettings) {
        this[Keys.LISTENING_ENABLED] = s.listeningEnabled
        this[Keys.WAKE_WORD] = s.wakeWord.trim()
        this[Keys.VOSK_MODEL_PATH] = s.voskModelPath
        this[Keys.VOSK_MODEL_NAME] = s.voskModelName

        this[Keys.VOICE_RATE] = s.voiceRate
        this[Keys.VOICE_PITCH] = s.voicePitch

        this[Keys.MUSIC_URI] = s.musicUri
        this[Keys.MUSIC_NAME] = s.musicName
        this[Keys.MUSIC_LEAD_SECONDS] = s.musicLeadSeconds
        this[Keys.MUSIC_VOLUME] = s.musicVolume

        this[Keys.WEATHER_CITY] = s.weatherCity
        this[Keys.LATITUDE] = s.latitude
        this[Keys.LONGITUDE] = s.longitude

        this[Keys.FAVORITE_NAME] = s.favoriteName
        this[Keys.FAVORITE_PHONE] = s.favoritePhone
        this[Keys.GOOD_MORNING_TEXT] = s.goodMorningText
        this[Keys.MESSAGE_CHANNEL] = s.messageChannel.name

        this[Keys.AI_MODEL_PATH] = s.aiModelPath
        this[Keys.AI_MODEL_NAME] = s.aiModelName
        this[Keys.SYSTEM_PROMPT] = s.systemPrompt
        this[Keys.AI_MAX_TOKENS] = s.aiMaxTokens
        this[Keys.AI_TEMPERATURE] = s.aiTemperature
    }

    companion object {
        @Volatile
        private var instance: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            instance ?: synchronized(this) {
                instance ?: SettingsRepository(context.applicationContext).also { instance = it }
            }
    }
}
