package com.jarvis.assistant.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.MainActivity
import com.jarvis.assistant.R
import com.jarvis.assistant.WakeActivity
import com.jarvis.assistant.ai.LlamaEngine
import com.jarvis.assistant.data.SettingsRepository
import com.jarvis.assistant.overlay.OverlayController
import com.jarvis.assistant.overlay.OverlayHost
import com.jarvis.assistant.routine.MorningRoutine
import com.jarvis.assistant.routine.MusicPlayer
import com.jarvis.assistant.voice.SpeechListener
import com.jarvis.assistant.voice.TtsManager
import com.jarvis.assistant.voice.VoskModelHolder
import com.jarvis.assistant.voice.WakeWordDetector
import com.jarvis.assistant.voice.WakeWordListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min

/** O que o serviço está fazendo (a tela principal mostra isso). */
enum class JarvisStatus { OFF, STARTING, LISTENING, ROUTINE, ERROR }

data class JarvisServiceState(val status: JarvisStatus = JarvisStatus.OFF, val message: String? = null)

/**
 * Serviço em primeiro plano que:
 *  1. mantém o microfone ouvindo a palavra de ativação (Vosk offline), até com a tela apagada;
 *  2. ao ouvi-la, acorda o aparelho e roda a [MorningRoutine];
 *  3. quando a rotina termina, volta a escutar.
 *
 * Toda a lógica roda na thread principal; o trabalho pesado (carregar modelos, rede, IA,
 * captura de áudio) acontece em threads/dispatchers próprios dos componentes.
 */
class JarvisService : Service(), WakeWordListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var repo: SettingsRepository
    private lateinit var voskHolder: VoskModelHolder
    private lateinit var tts: TtsManager
    private lateinit var speechListener: SpeechListener
    private lateinit var overlay: OverlayController
    private lateinit var music: MusicPlayer
    private lateinit var ai: LlamaEngine
    private lateinit var routine: MorningRoutine
    private lateinit var detector: WakeWordDetector

    private var routineJob: Job? = null
    private var settingsJob: Job? = null
    private var restartJob: Job? = null

    private var listeningWanted = false
    private var foregroundStarted = false
    private var cleanedUp = false
    private var loadedVoskPath: String? = null
    private var currentWakeWord = "Jarvis"
    private var failureCount = 0
    private var detectorStartedAt = 0L

    private var listenLock: PowerManager.WakeLock? = null
    private var screenLock: PowerManager.WakeLock? = null

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------
    override fun onCreate() {
        super.onCreate()
        repo = SettingsRepository.get(this)
        voskHolder = VoskModelHolder()
        tts = TtsManager(this)
        speechListener = SpeechListener(this, voskHolder)
        overlay = OverlayController(this)
        music = MusicPlayer(this)
        ai = LlamaEngine()
        routine = MorningRoutine(this, tts, speechListener, overlay, music, ai)
        detector = WakeWordDetector(this, voskHolder, this)
        OverlayHost.controller = overlay
        Log.i(TAG, "Serviço criado")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_RUN_ROUTINE -> {
                if (!ensureForeground()) return START_NOT_STICKY
                startRoutine()
            }
            else -> {   // ACTION_START, ou reinício automático do sistema (intent nulo)
                if (!ensureForeground()) return START_NOT_STICKY
                beginListening()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "Serviço sendo destruído")
        scope.cancel()
        runBlocking {
            withTimeoutOrNull(3_000) { cleanup() }
        }
        if (_state.value.status != JarvisStatus.ERROR) _state.value = JarvisServiceState()
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // Escuta
    // ------------------------------------------------------------------
    private fun beginListening() {
        listeningWanted = true
        settingsJob?.cancel()
        scope.launch {
            updateState(JarvisStatus.STARTING)
            repo.update { it.copy(listeningEnabled = true) }
            if (startDetectorFromSettings()) observeSettings()
        }
    }

    /** Lê as configurações, carrega o modelo Vosk se mudou e liga o detector. */
    private suspend fun startDetectorFromSettings(): Boolean {
        if (cleanedUp) return false
        val s = repo.current()
        if (!s.hasVoskModel) {
            fail("Escolha o modelo de voz (Vosk) nas configurações.")
            return false
        }
        if (loadedVoskPath != s.voskModelPath) {
            detector.pauseAndAwait()
            val loaded = voskHolder.load(s.voskModelPath)
            if (loaded.isFailure) {
                fail(loaded.exceptionOrNull()?.message ?: "Falha ao carregar o modelo Vosk.")
                return false
            }
            loadedVoskPath = s.voskModelPath
        }
        currentWakeWord = s.wakeWord
        return startDetector(s.wakeWord)
    }

    private fun startDetector(word: String): Boolean {
        val started = detector.start(word)
        if (started) {
            detectorStartedAt = SystemClock.elapsedRealtime()
            acquireListenLock()
            updateState(JarvisStatus.LISTENING)
        }
        return started   // se falhou, o detector já avisou por onFailure
    }

    /** Se a palavra de ativação ou o modelo mudarem nas configurações, reinicia a escuta. */
    private fun observeSettings() {
        settingsJob?.cancel()
        settingsJob = scope.launch {
            repo.settings
                .map { it.wakeWord to it.voskModelPath }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    // Durante a rotina, a mudança é aplicada quando ela terminar.
                    if (listeningWanted && routineJob?.isActive != true) startDetectorFromSettings()
                }
        }
    }

    // ------------------------------------------------------------------
    // WakeWordListener (chamados na thread principal)
    // ------------------------------------------------------------------
    override fun onWakeWord(heard: String) {
        Log.i(TAG, "Palavra de ativação ouvida: \"$heard\"")
        failureCount = 0
        startRoutine()
    }

    override fun onFailure(message: String) {
        Log.w(TAG, "A escuta falhou: $message")
        if (!listeningWanted || routineJob?.isActive == true || cleanedUp) return

        if (SystemClock.elapsedRealtime() - detectorStartedAt > 60_000) failureCount = 0
        failureCount++
        if (failureCount > MAX_RESTARTS) {
            fail("A escuta parou: $message")
            return
        }
        val waitMs = min(2_000L * (1L shl (failureCount - 1)), 30_000L)
        updateState(JarvisStatus.STARTING, "Reiniciando a escuta…")
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(waitMs)
            if (listeningWanted && routineJob?.isActive != true) startDetectorFromSettings()
        }
    }

    // ------------------------------------------------------------------
    // Rotina
    // ------------------------------------------------------------------
    private fun startRoutine() {
        if (routineJob?.isActive == true) return
        restartJob?.cancel()

        routineJob = scope.launch {
            updateState(JarvisStatus.ROUTINE)
            try {
                detector.pauseAndAwait()      // o microfone passa a ser do SpeechListener
                delay(300)                    // folga para o áudio ser realmente liberado
                val settings = repo.current()
                wakeDevice()
                routine.run(settings)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "A rotina falhou", e)
            } finally {
                withContext(NonCancellable) {
                    releaseScreen()
                    if (cleanedUp) return@withContext
                    if (listeningWanted) {
                        failureCount = 0
                        startDetectorFromSettings()
                    } else {
                        // Teste rápido sem escuta ligada: nada mais a fazer.
                        updateState(JarvisStatus.OFF)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    /**
     * Acende a tela e, se o aparelho estiver bloqueado, abre a WakeActivity (que aparece sobre
     * a tela de bloqueio e desenha o HUD). Com o aparelho desbloqueado o HUD é a janela flutuante.
     */
    @Suppress("DEPRECATION")
    private suspend fun wakeDevice() {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        val interactive = pm.isInteractive
        val locked = km.isKeyguardLocked
        overlay.activityHosted = locked

        screenLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "Jarvis:routineScreen"
        ).apply { acquire(SCREEN_LOCK_TIMEOUT_MS) }

        if (!interactive || locked) {
            try {
                startActivity(
                    Intent(this, WakeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Não foi possível abrir a WakeActivity", e)
            }
            if (locked) {
                delay(1_200)
                if (!WakeActivity.isOpen) {
                    // O sistema bloqueou a abertura (ex.: HyperOS sem a permissão de pop-ups em
                    // segundo plano): usa a janela flutuante como plano B.
                    Log.w(TAG, "WakeActivity não abriu; usando a janela flutuante")
                    overlay.activityHosted = false
                }
            }
        }
    }

    private fun releaseScreen() {
        runCatching { screenLock?.takeIf { it.isHeld }?.release() }
        screenLock = null
        WakeActivity.finishIfOpen()
        overlay.activityHosted = false
    }

    // ------------------------------------------------------------------
    // Encerramento
    // ------------------------------------------------------------------
    private fun stopEverything() {
        listeningWanted = false
        scope.launch {
            repo.update { it.copy(listeningEnabled = false) }
            routineJob?.cancel()
            cleanup()
            updateState(JarvisStatus.OFF)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Erro que impede a escuta: guarda a mensagem para a tela principal e encerra o serviço. */
    private fun fail(message: String) {
        Log.e(TAG, message)
        listeningWanted = false
        releaseListenLock()
        updateState(JarvisStatus.ERROR, message)
        scope.launch {
            repo.update { it.copy(listeningEnabled = false) }
            cleanup()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Libera tudo (idempotente). O detector é parado ANTES de fechar o modelo Vosk. */
    private suspend fun cleanup() {
        if (cleanedUp) return
        cleanedUp = true
        settingsJob?.cancel()
        restartJob?.cancel()
        detector.pauseAndAwait()
        music.release()
        tts.shutdown()
        overlay.setListening(false)
        overlay.hide()
        WakeActivity.finishIfOpen()
        ai.unload()
        voskHolder.close()
        releaseListenLock()
        runCatching { screenLock?.takeIf { it.isHeld }?.release() }
        screenLock = null
        OverlayHost.controller = null
    }

    // ------------------------------------------------------------------
    // Primeiro plano, notificação e travas de energia
    // ------------------------------------------------------------------
    private fun ensureForeground(): Boolean {
        if (foregroundStarted) return true
        return try {
            val notification = buildNotification("Iniciando…")
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(JarvisApp.NOTIFICATION_ID_SERVICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(JarvisApp.NOTIFICATION_ID_SERVICE, notification)
            }
            foregroundStarted = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "O Android não permitiu iniciar o serviço em primeiro plano", e)
            _state.value = JarvisServiceState(
                JarvisStatus.ERROR,
                "O Android não permitiu iniciar a escuta. Confira a permissão de microfone."
            )
            stopSelf()
            false
        }
    }

    private fun updateState(status: JarvisStatus, message: String? = null) {
        _state.value = JarvisServiceState(status, message)
        if (!foregroundStarted) return
        val text = when (status) {
            JarvisStatus.LISTENING -> "Ouvindo \"$currentWakeWord\"…"
            JarvisStatus.ROUTINE -> "Rotina em andamento"
            JarvisStatus.STARTING -> message ?: "Iniciando…"
            JarvisStatus.ERROR -> message ?: "Erro"
            JarvisStatus.OFF -> "Desligado"
        }
        getSystemService(NotificationManager::class.java)
            .notify(JarvisApp.NOTIFICATION_ID_SERVICE, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, JarvisService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_jarvis_notification), "Parar", stop
        ).build()

        return Notification.Builder(this, JarvisApp.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_jarvis_notification)
            .setContentTitle("Jarvis Assistant")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(stopAction)
            .build()
    }

    /**
     * Mantém a CPU acordada com a tela apagada, senão o Android "dorme" e a escuta para.
     * É o que mais gasta bateria: solte-a desligando a escuta nas configurações.
     */
    private fun acquireListenLock() {
        if (listenLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        listenLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:listening").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseListenLock() {
        runCatching { listenLock?.takeIf { it.isHeld }?.release() }
        listenLock = null
    }

    // ------------------------------------------------------------------
    companion object {
        private const val TAG = "JarvisService"
        private const val MAX_RESTARTS = 5
        private const val SCREEN_LOCK_TIMEOUT_MS = 20L * 60 * 1000

        const val ACTION_START = "com.jarvis.assistant.action.START"
        const val ACTION_STOP = "com.jarvis.assistant.action.STOP"
        const val ACTION_RUN_ROUTINE = "com.jarvis.assistant.action.RUN_ROUTINE"

        private val _state = MutableStateFlow(JarvisServiceState())

        /** Estado atual, observado pela tela principal. */
        val state: StateFlow<JarvisServiceState> = _state.asStateFlow()

        /** Liga a escuta. Chame com o app visível (o Android 14+ exige isso para usar o microfone). */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, JarvisService::class.java).setAction(ACTION_START))
        }

        /** Desliga a escuta. */
        fun stop(context: Context) {
            context.startService(Intent(context, JarvisService::class.java).setAction(ACTION_STOP))
        }

        /** "Teste rápido": roda a rotina agora, sem precisar dizer a palavra de ativação. */
        fun runRoutineNow(context: Context) {
            context.startForegroundService(Intent(context, JarvisService::class.java).setAction(ACTION_RUN_ROUTINE))
        }
    }
}
