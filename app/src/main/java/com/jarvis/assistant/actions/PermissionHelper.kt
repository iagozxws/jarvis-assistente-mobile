package com.jarvis.assistant.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/** As permissões que o Jarvis precisa para funcionar por completo. */
enum class AppPermission(val title: String, val reason: String) {
    MICROPHONE("Microfone", "Ouvir a palavra de ativação e as suas respostas"),
    NOTIFICATIONS("Notificações", "Mostrar o aviso fixo da escuta em segundo plano"),
    CALENDAR("Calendário", "Salvar compromissos na agenda"),
    ALARMS("Alarmes", "Criar alarmes no app Relógio"),
    OVERLAY("Sobrepor a outros apps", "Exibir os cards do Jarvis por cima de qualquer tela"),
    BATTERY("Sem restrição de bateria", "Impedir que o sistema encerre a escuta com a tela apagada"),
}

object PermissionHelper {

    private const val SET_ALARM = "com.android.alarm.permission.SET_ALARM"

    private fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun isGranted(context: Context, permission: AppPermission): Boolean = when (permission) {
        AppPermission.MICROPHONE -> granted(context, Manifest.permission.RECORD_AUDIO)
        AppPermission.NOTIFICATIONS ->
            Build.VERSION.SDK_INT < 33 || granted(context, Manifest.permission.POST_NOTIFICATIONS)
        AppPermission.CALENDAR ->
            granted(context, Manifest.permission.READ_CALENDAR) && granted(context, Manifest.permission.WRITE_CALENDAR)
        AppPermission.ALARMS -> granted(context, SET_ALARM)     // concedida na instalação
        AppPermission.OVERLAY -> Settings.canDrawOverlays(context)
        AppPermission.BATTERY ->
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }

    /** Permissões que ainda faltam, na ordem em que aparecem na tela. */
    fun missing(context: Context): List<AppPermission> =
        AppPermission.values().filter { !isGranted(context, it) }

    /** Permissões de execução (diálogo do Android) que ainda faltam, para pedir todas de uma vez. */
    fun missingRuntimePermissions(context: Context): Array<String> {
        val list = ArrayList<String>()
        if (!granted(context, Manifest.permission.RECORD_AUDIO)) list.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!granted(context, Manifest.permission.READ_CALENDAR)) list.add(Manifest.permission.READ_CALENDAR)
        if (!granted(context, Manifest.permission.WRITE_CALENDAR)) list.add(Manifest.permission.WRITE_CALENDAR)
        return list.toTypedArray()
    }

    /** Tela "Sobrepor a outros apps" já apontando para este app. */
    fun overlayIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    /** Diálogo "Ignorar otimização de bateria" para este app. */
    fun batteryIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Tela "Informações do app", onde tudo pode ser concedido manualmente. */
    fun appDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
}
