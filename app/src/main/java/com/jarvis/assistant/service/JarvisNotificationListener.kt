package com.jarvis.assistant.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.jarvis.assistant.ai.forSpeech
import com.jarvis.assistant.voice.SpeechParser
import kotlin.math.min

/**
 * Escuta as notificações do celular e guarda as 15 mais recentes na MEMÓRIA (nada vai para o
 * disco nem para a internet). O modo assistente (Passo 7) as lê em voz alta quando você pede
 * "ler notificações" — veja [NotificationReader].
 *
 * O Android só liga este serviço depois que você ativa o Jarvis em
 * Configurações > Notificações > Acesso a notificações (botão nas configurações do app).
 */
class JarvisNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        Log.i(TAG, "Leitor de notificações conectado")

        // Primeira conexão: aproveita o que já está na barra de notificações.
        if (NotificationStore.size() == 0) {
            runCatching {
                activeNotifications
                    ?.sortedBy { it.postTime }
                    ?.forEach { capture(it) }
            }.onFailure { Log.w(TAG, "Não foi possível ler as notificações atuais", it) }
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        Log.i(TAG, "Leitor de notificações desconectado")
        // Pede ao sistema para religar o serviço (ele pode ser desligado por economia de bateria).
        runCatching { requestRebind(ComponentName(this, JarvisNotificationListener::class.java)) }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) capture(sbn)
    }

    /** Se você dispensou/abriu a notificação no celular, ela já foi vista: sai da lista. */
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.key?.let { NotificationStore.removeByKey(it) }
    }

    private fun capture(sbn: StatusBarNotification) {
        NotificationFilter.toItem(applicationContext, sbn)?.let { NotificationStore.add(it) }
    }

    companion object {
        private const val TAG = "JarvisNotifListener"

        @Volatile
        var connected: Boolean = false
            private set

        /** O usuário já ativou o Jarvis em "Acesso a notificações"? */
        fun isAccessGranted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?: return false
            return enabled.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it.packageName == context.packageName }
        }

        /** Abre a tela do sistema onde se liga o acesso a notificações. */
        fun openAccessSettings(context: Context): Boolean = try {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "Não foi possível abrir o acesso a notificações", e)
            false
        }
    }
}

// ======================================================================
// Dados e memória
// ======================================================================

data class NotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postedAt: Long,
)

/** Últimas notificações, da mais antiga para a mais nova. Todas as operações são thread-safe. */
object NotificationStore {

    const val CAPACITY = 15

    private val lock = Any()
    private val items = ArrayDeque<NotificationItem>()

    fun add(item: NotificationItem) = synchronized(lock) {
        // Os apps reenviam a mesma notificação ao atualizá-la: guarda só uma cópia.
        items.removeAll { it.key == item.key && it.title == item.title && it.text == item.text }
        items.addLast(item)
        while (items.size > CAPACITY) items.removeFirst()
    }

    fun removeByKey(key: String) = synchronized(lock) { items.removeAll { it.key == key } }

    fun snapshot(): List<NotificationItem> = synchronized(lock) { items.toList() }

    fun size(): Int = synchronized(lock) { items.size }

    /** Tira da lista (e devolve) as [count] mais antigas: é o que "limpa a lista lida". */
    fun takeOldest(count: Int): List<NotificationItem> = synchronized(lock) {
        val taken = ArrayList<NotificationItem>()
        repeat(min(count, items.size)) { taken.add(items.removeFirst()) }
        taken
    }

    fun clear() = synchronized(lock) { items.clear() }
}

// ======================================================================
// Filtro: só notificações de pessoas e apps (nada de sistema)
// ======================================================================
internal object NotificationFilter {

    private val IGNORED_PACKAGES = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.providers.downloads",
        "com.android.providers.media", "com.android.vending", "com.android.packageinstaller",
        "com.google.android.packageinstaller", "com.google.android.gms", "com.android.bluetooth",
        "com.miui.securitycenter", "com.miui.system", "com.miui.powerkeeper", "com.miui.core",
        "com.miui.notification", "com.miui.guardprovider", "com.xiaomi.xmsf",
    )

    private val IGNORED_CATEGORIES = setOf(
        Notification.CATEGORY_SERVICE, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_STATUS,
    )

    private const val IGNORED_FLAGS =
        Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY

    /** null = descartar. */
    fun toItem(context: Context, sbn: StatusBarNotification): NotificationItem? {
        val notification = sbn.notification ?: return null
        val pkg = sbn.packageName ?: return null

        if (pkg == context.packageName || pkg in IGNORED_PACKAGES) return null
        if (notification.flags and IGNORED_FLAGS != 0) return null     // fixas, serviços e resumos de grupo
        if (notification.category in IGNORED_CATEGORIES) return null

        val extras = notification.extras ?: return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val body = if (big.length > text.length) big else text
        if (title.isEmpty() && body.isEmpty()) return null

        return NotificationItem(
            key = sbn.key ?: "$pkg:${sbn.id}",
            packageName = pkg,
            appName = appLabel(context, pkg),
            title = title,
            text = body,
            postedAt = sbn.postTime,
        )
    }

    @Suppress("DEPRECATION")
    private fun appLabel(context: Context, pkg: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}

// ======================================================================
// Pergunta falada -> resposta falada
// ======================================================================

/**
 * Entende "ler notificações", "o que chegou de mensagem?", "tenho notificações?" e
 * "limpar notificações", e monta o texto que o Jarvis fala.
 *
 * Lê as 5 mais antigas por vez e as remove da lista; se sobrarem, avisa e você pede de novo.
 */
object NotificationReader {

    private const val MAX_READ = 5
    private const val MAX_CHARS = 140

    /** @return a frase a falar, ou null se [text] não for sobre notificações. */
    fun tryHandle(context: Context, text: String): String? {
        if (isClearQuery(text)) {
            NotificationStore.clear()
            return "Pronto, limpei a lista de notificações."
        }
        if (!isReadQuery(text)) return null

        if (!JarvisNotificationListener.isAccessGranted(context)) {
            return "Para ler as suas notificações eu preciso de acesso. " +
                "Ative o Jarvis em acesso a notificações, nas configurações do aplicativo."
        }
        val read = NotificationStore.takeOldest(MAX_READ)
        if (read.isEmpty()) return "Você não tem notificações novas."
        return buildSummary(read, NotificationStore.snapshot())
    }

    // ------------------------------------------------------------------
    internal fun isReadQuery(text: String): Boolean {
        val words = SpeechParser.normalize(text).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val set = words.toSet()
        fun has(vararg w: String) = w.any { it in set }

        // "mandar mensagem", "responder mensagem", "desativar notificações"... não são leitura.
        if (has("enviar", "envie", "envia", "mandar", "mande", "manda", "escrever", "escreva", "responder", "responda", "responde")) return false
        if (has("desativar", "desative", "ativar", "ative", "ligar", "desligar", "silenciar", "bloquear", "configurar", "permitir")) return false

        if (has("notificacao", "notificacoes")) {
            val intent = has(
                "ler", "leia", "le", "leitura", "ver", "veja", "mostrar", "mostre", "resumir", "resuma", "resumo",
                "falar", "fale", "diga", "conte", "tenho", "tem", "quais", "qual", "alguma", "algum", "nova",
                "novas", "novo", "novos", "chegou", "chegaram", "recebi", "recebeu", "existe", "ha",
            )
            return intent || words.size <= 2
        }
        if (has("mensagem", "mensagens", "recado", "recados")) {
            val arrived = has("chegou", "chegaram", "recebi", "recebeu", "nova", "novas", "novo", "novos", "pendente", "pendentes", "lida", "lidas")
            val readMine = has("ler", "leia", "le") && has("minha", "minhas")
            return arrived || readMine
        }
        return false
    }

    internal fun isClearQuery(text: String): Boolean {
        val set = SpeechParser.normalize(text).split(' ').toSet()
        return ("notificacao" in set || "notificacoes" in set) &&
            setOf("limpar", "limpe", "limpa", "apagar", "apague", "apaga", "zerar").any { it in set }
    }

    /**
     * @param read      o que será lido agora (já removido da lista)
     * @param remaining o que continua na lista
     */
    internal fun buildSummary(read: List<NotificationItem>, remaining: List<NotificationItem>): String {
        val all = read + remaining
        val parts = ArrayList<String>()

        if (all.size == 1) {
            parts.add("Você tem 1 notificação.")
        } else {
            val perApp = all.groupBy { it.appName }.map { (app, list) -> "$app com ${list.size}" }
            parts.add("Você tem ${all.size} notificações: ${joinNatural(perApp)}.")
        }

        for (item in read) parts.add(describe(item))

        if (remaining.isNotEmpty()) {
            val n = remaining.size
            parts.add(
                if (n == 1) "Ainda resta 1. Peça de novo para ouvir."
                else "Ainda restam $n. Peça de novo para ouvir o resto."
            )
        }
        return parts.joinToString(" ")
    }

    private fun describe(item: NotificationItem): String {
        val title = speakable(item.title)
        val text = shorten(speakable(item.text))
        return when {
            title.isNotEmpty() && text.isNotEmpty() -> "${item.appName}, $title: ${endSentence(text)}"
            text.isNotEmpty() -> "${item.appName}: ${endSentence(text)}"
            else -> "${item.appName}: ${endSentence(title)}"
        }
    }

    private fun speakable(raw: String): String =
        raw.replace(Regex("https?://\\S+"), "link").forSpeech()

    /** Corta em [MAX_CHARS], sem partir palavra no meio. */
    private fun shorten(text: String): String {
        if (text.length <= MAX_CHARS) return text
        val cut = text.substring(0, MAX_CHARS)
        return cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':', '-')
    }

    private fun endSentence(text: String): String =
        if (text.isEmpty() || text.last() in ".!?…") text else "$text."

    /** "A", "A e B", "A, B e C". */
    private fun joinNatural(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> items.dropLast(1).joinToString(", ") + " e " + items.last()
    }
}
