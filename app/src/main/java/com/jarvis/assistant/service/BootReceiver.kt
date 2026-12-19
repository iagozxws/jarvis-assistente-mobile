package com.jarvis.assistant.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Depois de reiniciar o celular (ou atualizar o app), avisa que a escuta precisa ser reativada.
 *
 * Não dá para religar a escuta sozinho: o Android não permite que um serviço de microfone seja
 * iniciado a partir do boot (e no Android 14+ nem o microfone funcionaria). Por isso a
 * notificação leva você ao app, que religa a escuta com um toque.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val settings = SettingsRepository.get(context).current()
                if (settings.listeningEnabled) postReactivateNotification(context)
            } finally {
                pending.finish()
            }
        }
    }

    private fun postReactivateNotification(context: Context) {
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_AUTO_START, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(context, JarvisApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_jarvis_notification)
            .setContentTitle("Jarvis desligado")
            .setContentText("O celular foi reiniciado. Toque para reativar a escuta.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        context.getSystemService(NotificationManager::class.java)
            .notify(JarvisApp.NOTIFICATION_ID_REACTIVATE, notification)
    }
}
