package com.jarvis.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

/**
 * Classe Application (registrada no manifest como ".JarvisApp").
 * Cria os canais de notificação assim que o processo nasce, para que o
 * JarvisService possa chamar startForeground() sem risco de crash.
 */
class JarvisApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)

        // Notificação fixa do serviço de escuta: discreta, sem som e sem badge.
        val service = NotificationChannel(
            CHANNEL_SERVICE,
            "Escuta do Jarvis",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém o Jarvis ouvindo a palavra de ativação em segundo plano."
            setShowBadge(false)
        }

        // Avisos pontuais (ex.: reativar a escuta depois de reiniciar o celular).
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Avisos do Jarvis",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Avisos importantes, como a necessidade de reativar a escuta."
        }

        manager.createNotificationChannels(listOf(service, alerts))
    }

    companion object {
        const val CHANNEL_SERVICE = "jarvis_service"
        const val CHANNEL_ALERTS = "jarvis_alerts"

        const val NOTIFICATION_ID_SERVICE = 1001
        const val NOTIFICATION_ID_REACTIVATE = 1002
    }
}
