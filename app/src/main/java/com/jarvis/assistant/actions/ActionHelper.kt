package com.jarvis.assistant.actions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.TimeZone
import android.Manifest
import android.app.SearchManager                      // ← NOVO
import android.content.ActivityNotFoundException
import android.provider.CalendarContract.Reminders
import android.provider.MediaStore                    // ← NOVO
import android.util.Log

/**
 * Ações do Android usadas pelos passos 4, 5 e 6 da rotina matinal.
 *
 * Todas as Intents levam FLAG_ACTIVITY_NEW_TASK porque são disparadas pelo serviço/overlay
 * (fora de uma Activity). No Android 10+ isso só funciona em segundo plano porque o app tem
 * a permissão "Sobrepor a outros apps"; no Xiaomi/HyperOS também é preciso liberar
 * "Exibir pop-ups durante execução em segundo plano" nas permissões do app.
 */
object ActionHelper {

    private const val TAG = "ActionHelper"
    private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

    enum class SendOutcome { WHATSAPP, SMS, FAILED }

    // ------------------------------------------------------------------
    // Passo 4: mensagem de bom dia
    // ------------------------------------------------------------------

    /**
     * Abre o WhatsApp (ou o app de SMS) com a conversa e o texto prontos.
     * O WhatsApp NÃO permite envio automático: o usuário só precisa tocar em "enviar".
     */
    fun sendGoodMorning(context: Context, phone: String, text: String, preferWhatsApp: Boolean): SendOutcome {
        if (preferWhatsApp && openWhatsApp(context, phone, text)) return SendOutcome.WHATSAPP
        return if (openSms(context, phone, text)) SendOutcome.SMS else SendOutcome.FAILED
    }

    fun openWhatsApp(context: Context, phone: String, text: String): Boolean {
        val number = normalizePhone(phone)
        if (number.isEmpty()) return false
        val uri = Uri.parse("https://wa.me/$number?text=${Uri.encode(text)}")
        for (pkg in WHATSAPP_PACKAGES) {
            if (!isInstalled(context, pkg)) continue
            val intent = Intent(Intent.ACTION_VIEW, uri)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (start(context, intent)) return true
        }
        return false
    }

    fun openSms(context: Context, phone: String, text: String): Boolean {
        val number = phone.trim()
        if (number.isEmpty()) return false
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}"))
            .putExtra("sms_body", text)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(context, intent)
    }

    /**
     * Deixa só dígitos no formato internacional do wa.me. Números brasileiros sem código
     * de país (10 ou 11 dígitos, com DDD) ganham o "55".
     */
    fun normalizePhone(raw: String): String {
        val trimmed = raw.trim()
        var digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        if (trimmed.startsWith("+")) return digits
        if (digits.startsWith("00")) return digits.removePrefix("00")
        digits = digits.trimStart('0')
        return if (digits.length in 10..11) "55$digits" else digits
    }

    // ------------------------------------------------------------------
    // Passo 5: agenda (CalendarContract)
    // ------------------------------------------------------------------

    fun hasCalendarPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /**
     * Salva o compromisso direto no calendário nativo, com lembrete.
     * @return Result com o id do evento, ou falha com mensagem pronta para o usuário.
     */
    fun addCalendarEvent(
        context: Context,
        title: String,
        startMillis: Long,
        durationMinutes: Int = 60,
        reminderMinutes: Int = 10,
    ): Result<Long> {
        if (!hasCalendarPermission(context)) {
            return Result.failure(SecurityException("Permissão de agenda não concedida."))
        }
        return try {
            val calendarId = findWritableCalendarId(context)
                ?: return Result.failure(IllegalStateException("Nenhuma agenda disponível neste celular."))

            val values = ContentValues().apply {
                put(Events.CALENDAR_ID, calendarId)
                put(Events.TITLE, title)
                put(Events.DTSTART, startMillis)
                put(Events.DTEND, startMillis + durationMinutes * 60_000L)
                put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                put(Events.HAS_ALARM, 1)
            }
            val eventUri = context.contentResolver.insert(Events.CONTENT_URI, values)
                ?: return Result.failure(IllegalStateException("O calendário recusou o novo compromisso."))
            val eventId = ContentUris.parseId(eventUri)

            runCatching {
                val reminder = ContentValues().apply {
                    put(Reminders.EVENT_ID, eventId)
                    put(Reminders.MINUTES, reminderMinutes)
                    put(Reminders.METHOD, Reminders.METHOD_ALERT)
                }
                context.contentResolver.insert(Reminders.CONTENT_URI, reminder)
            }.onFailure { Log.w(TAG, "Compromisso salvo, mas sem lembrete", it) }

            Result.success(eventId)
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao salvar compromisso", e)
            Result.failure(e)
        }
    }

    /** Plano B: abre a tela "novo evento" do calendário já preenchida. */
    fun openCalendarInsertScreen(context: Context, title: String, startMillis: Long, durationMinutes: Int = 60): Boolean {
        val intent = Intent(Intent.ACTION_INSERT, Events.CONTENT_URI)
            .putExtra(Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMillis + durationMinutes * 60_000L)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(context, intent)
    }

    /** Prefere a agenda principal; senão a primeira visível em que dá para escrever. */
    private fun findWritableCalendarId(context: Context): Long? {
        context.contentResolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND ${Calendars.VISIBLE} = 1",
            arrayOf(Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            "${Calendars.IS_PRIMARY} DESC, ${Calendars._ID} ASC"
        )?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        return null
    }

    // ------------------------------------------------------------------
    // Passo 6: alarme nativo
    // ------------------------------------------------------------------

    /**
     * Cria o alarme no app Relógio do celular, sem abrir a tela dele.
     * @return true se o pedido foi aceito pelo sistema (o Android não devolve confirmação
     *         de que o alarme foi realmente criado).
     */
    fun setAlarm(context: Context, hour: Int, minute: Int, label: String = "Jarvis"): Boolean {
        if (hour !in 0..23 || minute !in 0..59) return false
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(context, intent)
    }

    // ↓↓↓ COLE A PARTIR DAQUI ↓↓↓
    // ------------------------------------------------------------------
    // Habilidade: tocar música pelo nome
    // ------------------------------------------------------------------

    /**
     * Pede ao app de música instalado (Spotify, YouTube Music...) para tocar [query]: música,
     * artista, álbum ou playlist ("tocar Legião Urbana", "colocar Bohemian Rhapsody").
     *
     * @return true se algum app aceitou o pedido. O Android não confirma que a música começou
     *         a tocar: quem decide isso é o app (o Spotify, por exemplo, pode abrir a busca e
     *         exigir que o app já tenha sido aberto e esteja logado ao menos uma vez).
     */
    fun playMusicByName(context: Context, query: String): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return false

        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")   // busca livre
            putExtra(SearchManager.QUERY, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // Prefere o Spotify, depois o YouTube Music, depois qualquer outro app que aceite o pedido.
        val preferred = listOf("com.spotify.music", "com.google.android.apps.youtube.music")
        @Suppress("DEPRECATION")
        val handlers = context.packageManager.queryIntentActivities(intent, 0).map { it.activityInfo.packageName }
        val chosen = preferred.firstOrNull { it in handlers } ?: handlers.firstOrNull()
        if (chosen == null) {
            Log.w(TAG, "Nenhum app de música aceita tocar por busca")
            return false
        }
        intent.setPackage(chosen)
        return start(context, intent)
    }
    // ↑↑↑ ATÉ AQUI ↑↑↑

    // ------------------------------------------------------------------
    // Internos
    // ------------------------------------------------------------------
    // ------------------------------------------------------------------
    // Internos
    // ------------------------------------------------------------------
    @Suppress("DEPRECATION")
    private fun isInstalled(context: Context, packageName: String): Boolean =
        try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }

    private fun start(context: Context, intent: Intent): Boolean =
        try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Nenhum app para ${intent.action}", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Sem permissão para abrir ${intent.action}", e)
            false
        }
}
