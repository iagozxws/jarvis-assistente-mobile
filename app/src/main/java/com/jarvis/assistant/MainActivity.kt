package com.jarvis.assistant

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.jarvis.assistant.actions.AppPermission
import com.jarvis.assistant.actions.PermissionHelper
import com.jarvis.assistant.actions.XiaomiHelper
import com.jarvis.assistant.data.ImportException
import com.jarvis.assistant.data.JarvisSettings
import com.jarvis.assistant.data.ModelImporter
import com.jarvis.assistant.data.SettingsRepository
import com.jarvis.assistant.service.JarvisService
import com.jarvis.assistant.service.JarvisStatus
import com.jarvis.assistant.ui.ImportUiState
import com.jarvis.assistant.ui.MainScreen
import com.jarvis.assistant.ui.SettingsActions
import com.jarvis.assistant.ui.SettingsScreen
import com.jarvis.assistant.ui.theme.HudTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Única Activity do app (a WakeActivity é só a tela de despertar). Ela cuida do que exige uma
 * Activity: pedir permissões, abrir os seletores de arquivo e as telas de ajustes do sistema.
 * A tela principal e a de configurações são Compose puro e só chamam [SettingsActions].
 */
class MainActivity : ComponentActivity(), SettingsActions {

    private enum class Screen { MAIN, SETTINGS }

    /** Etapas do botão "Conceder permissões", executadas uma após a outra. */
    private enum class GrantStep { RUNTIME, OVERLAY, BATTERY }

    private val repo by lazy { SettingsRepository.get(this) }

    private var screen by mutableStateOf(Screen.MAIN)
    private var importUi by mutableStateOf(ImportUiState())

    /** Incrementado a cada volta à tela, para a interface reler o estado das permissões. */
    private var permissionTick by mutableIntStateOf(0)

    private val grantQueue = ArrayDeque<GrantStep>()
    private var awaitingSettingsReturn = false
    private var importJob: Job? = null

    // ------------------------------------------------------------------
    // Seletores (precisam ser registrados antes de a Activity iniciar)
    // ------------------------------------------------------------------
    private val runtimePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            continueGrantFlow()
        }

    private val musicPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onMusicPicked(uri)
        }

    private val aiModelPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runImport("IA local") { progress ->
                    val model = ModelImporter.importGguf(this, uri, progress)
                    repo.update { it.copy(aiModelPath = model.path, aiModelName = model.displayName) }
                }
            }
        }

    private val voskFolderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runImport("Modelo de voz") { progress ->
                    val model = ModelImporter.importVoskFolder(this, uri, progress)
                    repo.update { it.copy(voskModelPath = model.path, voskModelName = model.displayName) }
                }
            }
        }

    private val voskZipPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runImport("Modelo de voz") { progress ->
                    val model = ModelImporter.importVoskZip(this, uri, progress)
                    repo.update { it.copy(voskModelPath = model.path, voskModelName = model.displayName) }
                }
            }
        }

    // ------------------------------------------------------------------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        savedInstanceState?.getString(STATE_SCREEN)?.let { name ->
            screen = runCatching { Screen.valueOf(name) }.getOrDefault(Screen.MAIN)
        }

        setContent {
            HudTheme {
                val settings by repo.settings.collectAsState(initial = JarvisSettings())
                val serviceState by JarvisService.state.collectAsState()

                // O contador é a chave: ao voltar das telas do sistema a lista é recalculada.
                val missing = remember(permissionTick) { PermissionHelper.missing(this@MainActivity) }

                BackHandler(enabled = screen == Screen.SETTINGS) { screen = Screen.MAIN }

                when (screen) {
                    Screen.MAIN -> MainScreen(
                        state = serviceState,
                        settings = settings,
                        missingPermissions = missing,
                        onToggleListening = ::onToggleListening,
                        onTestRoutine = ::testRoutine,
                        onOpenSettings = { screen = Screen.SETTINGS },
                        onGrantPermissions = ::onGrantPermissions,
                    )
                    Screen.SETTINGS -> SettingsScreen(
                        settings = settings,
                        serviceState = serviceState,
                        missingPermissions = missing,
                        importState = importUi,
                        actions = this@MainActivity,
                    )
                }
            }
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        permissionTick++
        if (awaitingSettingsReturn) {
            awaitingSettingsReturn = false
            continueGrantFlow()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SCREEN, screen.name)
    }

    /** Toque na notificação "toque para reativar" (depois de reiniciar o celular). */
    private fun handleIntent(intent: Intent?) {
        val received = intent ?: return
        if (!received.getBooleanExtra(EXTRA_AUTO_START, false)) return
        received.removeExtra(EXTRA_AUTO_START)
        getSystemService(NotificationManager::class.java).cancel(JarvisApp.NOTIFICATION_ID_REACTIVATE)
        startListening()
    }

    // ------------------------------------------------------------------
    // Ligar / desligar / testar
    // ------------------------------------------------------------------
    override fun onToggleListening() {
        val status = JarvisService.state.value.status
        if (status == JarvisStatus.OFF || status == JarvisStatus.ERROR) {
            startListening()
        } else {
            JarvisService.stop(this)
        }
    }

    private fun startListening() {
        if (!PermissionHelper.isGranted(this, AppPermission.MICROPHONE)) {
            toast("Conceda a permissão de microfone para ligar a escuta.")
            onGrantPermissions()
            return
        }
        lifecycleScope.launch {
            if (!repo.current().hasVoskModel) {
                toast("Escolha o modelo de voz (Vosk) nas configurações.")
                screen = Screen.SETTINGS
                return@launch
            }
            JarvisService.start(this@MainActivity)
        }
    }

    private fun testRoutine() {
        if (!PermissionHelper.isGranted(this, AppPermission.MICROPHONE)) {
            toast("Conceda a permissão de microfone para testar a rotina.")
            onGrantPermissions()
            return
        }
        if (!PermissionHelper.isGranted(this, AppPermission.OVERLAY)) {
            toast("Sem \"Sobrepor a outros apps\", os cards não aparecem: só a voz.")
        }
        JarvisService.runRoutineNow(this)
    }

    // ------------------------------------------------------------------
    // Botão "Conceder permissões": uma etapa por vez, sem laços infinitos
    // ------------------------------------------------------------------
    override fun onGrantPermissions() {
        grantQueue.clear()
        if (PermissionHelper.missingRuntimePermissions(this).isNotEmpty()) grantQueue.add(GrantStep.RUNTIME)
        if (!PermissionHelper.isGranted(this, AppPermission.OVERLAY)) grantQueue.add(GrantStep.OVERLAY)
        if (!PermissionHelper.isGranted(this, AppPermission.BATTERY)) grantQueue.add(GrantStep.BATTERY)
        continueGrantFlow()
    }

    private fun continueGrantFlow() {
        permissionTick++
        when (grantQueue.removeFirstOrNull()) {
            null -> finishGrantFlow()
            GrantStep.RUNTIME -> {
                val missing = PermissionHelper.missingRuntimePermissions(this)
                if (missing.isEmpty()) continueGrantFlow() else runtimePermissionLauncher.launch(missing)
            }
            GrantStep.OVERLAY -> {
                if (PermissionHelper.isGranted(this, AppPermission.OVERLAY)) {
                    continueGrantFlow()
                } else {
                    toast("Ative \"Permitir sobreposição\" para o Jarvis e volte.")
                    awaitingSettingsReturn = true
                    startActivity(PermissionHelper.overlayIntent(this))
                }
            }
            GrantStep.BATTERY -> {
                if (PermissionHelper.isGranted(this, AppPermission.BATTERY)) {
                    continueGrantFlow()
                } else {
                    awaitingSettingsReturn = true
                    startActivity(PermissionHelper.batteryIntent(this))
                }
            }
        }
    }

    private fun finishGrantFlow() {
        val missing = PermissionHelper.missing(this)
        if (missing.isEmpty()) {
            toast("Todas as permissões concedidas ✓")
        } else {
            toast(
                "Ainda faltam: ${missing.joinToString { it.title }}. " +
                    "Você pode conceder manualmente nas informações do app."
            )
        }
    }

    // ------------------------------------------------------------------
    // SettingsActions
    // ------------------------------------------------------------------
    override fun onBack() {
        screen = Screen.MAIN
    }

    override fun onUpdate(transform: (JarvisSettings) -> JarvisSettings) {
        lifecycleScope.launch { repo.update(transform) }
    }

    override fun onOpenAppSettings() {
        startActivity(PermissionHelper.appDetailsIntent(this))
    }

    override fun onPickMusic() = musicPicker.launch(arrayOf("audio/*"))

    override fun onPickAiModel() = aiModelPicker.launch(arrayOf("*/*"))

    override fun onPickVoskFolder() = voskFolderPicker.launch(null)

    override fun onPickVoskZip() = voskZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed"))

    override fun onOpenAutostart() {
        if (!XiaomiHelper.openAutostart(this)) toast("Não consegui abrir essa tela neste aparelho.")
    }

    override fun onOpenBatterySaver() {
        if (!XiaomiHelper.openBatterySaver(this)) toast("Não consegui abrir essa tela neste aparelho.")
    }

    override fun onOpenBackgroundPopups() {
        if (!XiaomiHelper.openBackgroundPopups(this)) toast("Não consegui abrir essa tela neste aparelho.")
    }

    // ------------------------------------------------------------------
    // Arquivos escolhidos
    // ------------------------------------------------------------------
    private fun onMusicPicked(uri: Uri) {
        // Sem isto o Android revoga o acesso ao MP3 e a rotina não consegue tocá-lo depois.
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val name = ModelImporter.displayName(this, uri).substringBeforeLast('.')
        lifecycleScope.launch {
            repo.update { it.copy(musicUri = uri.toString(), musicName = name) }
        }
        toast("Música selecionada: $name")
    }

    /**
     * Copia um modelo grande para a memória do app, mostrando o progresso na tela de
     * configurações. A tela fica acesa durante a cópia (o .gguf tem ~2,7 GB).
     */
    private fun runImport(label: String, block: suspend ((Float) -> Unit) -> Unit) {
        if (importJob?.isActive == true) {
            toast("Aguarde a importação atual terminar.")
            return
        }
        importJob = lifecycleScope.launch {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            importUi = ImportUiState(active = true, label = label, progress = 0f)
            try {
                block { progress -> importUi = importUi.copy(progress = progress) }
                importUi = ImportUiState()
                toast("$label importado ✓")
            } catch (e: CancellationException) {
                importUi = ImportUiState()
                throw e
            } catch (e: ImportException) {
                importUi = ImportUiState(error = e.message)
            } catch (e: Exception) {
                importUi = ImportUiState(error = "Falha na importação: ${e.message}")
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        /** Enviado pela notificação do BootReceiver para religar a escuta ao abrir o app. */
        const val EXTRA_AUTO_START = "com.jarvis.assistant.extra.AUTO_START"
        private const val STATE_SCREEN = "screen"
    }
}
