package com.jarvis.assistant.actions

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * Atalhos para as telas de Xiaomi / Redmi / POCO (MIUI e HyperOS) que decidem se o sistema
 * mata o serviço de escuta quando a tela apaga. Essas telas não têm API pública: tentamos os
 * endereços conhecidos e, se nenhum abrir, caímos para uma tela padrão do Android.
 */
object XiaomiHelper {

    private const val TAG = "XiaomiHelper"
    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val POWER_KEEPER = "com.miui.powerkeeper"

    val isXiaomiFamily: Boolean
        get() {
            val maker = Build.MANUFACTURER.lowercase()
            val brand = Build.BRAND.lowercase()
            return listOf("xiaomi", "redmi", "poco").any { maker.contains(it) || brand.contains(it) }
        }

    /** "Início automático": permite ao app iniciar sozinho em segundo plano. */
    fun openAutostart(context: Context): Boolean = startFirst(
        context,
        listOf(
            Intent().setComponent(ComponentName(SECURITY_CENTER, "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
        ),
        fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:${context.packageName}")),
    )

    /** "Economia de bateria" do app: escolha "Sem restrições". */
    fun openBatterySaver(context: Context): Boolean = startFirst(
        context,
        listOf(
            Intent().setComponent(ComponentName(POWER_KEEPER, "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
                .putExtra("package_name", context.packageName)
                .putExtra("package_label", "Jarvis Assistant"),
            Intent("miui.intent.action.POWER_HIDE_MODE_APP_LIST").addCategory(Intent.CATEGORY_DEFAULT),
        ),
        fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
    )

    /**
     * Permissões do app na MIUI/HyperOS, onde fica "Exibir pop-ups durante execução em segundo
     * plano": sem ela o sistema bloqueia a abertura do WhatsApp, da agenda e do alarme.
     */
    fun openBackgroundPopups(context: Context): Boolean = startFirst(
        context,
        listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName(SECURITY_CENTER, "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", context.packageName),
            Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName(SECURITY_CENTER, "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
                .putExtra("extra_pkgname", context.packageName),
        ),
        fallback = PermissionHelper.appDetailsIntent(context),
    )

    /** Tenta cada Intent em ordem; se nenhuma abrir, usa [fallback]. Retorna true se alguma abriu. */
    private fun startFirst(context: Context, candidates: List<Intent>, fallback: Intent): Boolean {
        for (intent in candidates) {
            if (tryStart(context, intent)) return true
        }
        Log.w(TAG, "Tela específica da Xiaomi indisponível; usando a tela padrão do Android")
        return tryStart(context, fallback)
    }

    private fun tryStart(context: Context, intent: Intent): Boolean =
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: Exception) {
            Log.d(TAG, "Não abriu: ${intent.component ?: intent.action}", e)
            false
        }
}
