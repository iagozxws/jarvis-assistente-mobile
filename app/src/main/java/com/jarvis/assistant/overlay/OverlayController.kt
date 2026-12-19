package com.jarvis.assistant.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.jarvis.assistant.ui.theme.HudTheme
import kotlinx.coroutines.channels.Channel
import kotlin.math.roundToInt

/**
 * Janela flutuante (SYSTEM_ALERT_WINDOW) que aparece por cima de qualquer app e mostra
 * o card HUD do passo atual da rotina.
 *
 * Uso típico (tudo na thread principal, como o serviço já faz):
 *
 *   overlay.show()
 *   overlay.update { it.copy(card = HudCard.Greeting(...), step = 2) }
 *   val tap = overlay.nextAction()      // toque do usuário em um botão
 *   overlay.hide()
 *
 * Os toques nos botões chegam por [nextAction] / [tryNextAction]. O canal guarda só o
 * último toque, então use [drainActions] antes de cada pergunta para descartar toques velhos.
 */
class OverlayController(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    // Lido pelo Compose: qualquer mudança redesenha o card.
    private var uiState by mutableStateOf(OverlayUiState())

    private var rootView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null

    private val actionChannel = Channel<HudAction>(Channel.CONFLATED)

    /**
     * true = o HUD é desenhado dentro da WakeActivity (usado com a tela BLOQUEADA, onde o
     * Android não mostra janelas flutuantes), e não na janela flutuante.
     */
    @Volatile
    var activityHosted: Boolean = false

    /** Estado atual, lido pela WakeActivity para desenhar o mesmo HUD. */
    val state: OverlayUiState get() = uiState

    /** Toque vindo da WakeActivity (equivale a tocar num botão da janela flutuante). */
    fun dispatch(action: HudAction) = emitAction(action)

    val isShowing: Boolean get() = rootView != null || activityHosted

    /** A permissão "Sobrepor a outros apps" está concedida? */
    fun canShow(): Boolean = Settings.canDrawOverlays(appContext)

    // ------------------------------------------------------------------
    // Janela
    // ------------------------------------------------------------------

    /** Mostra a janela (se ainda não estiver). Retorna false se faltar a permissão. */
    fun show(): Boolean {
        if (activityHosted) return true      // a WakeActivity desenha o HUD
        if (!canShow()) return false
        runOnMain { addWindow() }
        return true
    }

    fun hide() = runOnMain {
        if (activityHosted) uiState = OverlayUiState()
        val view = rootView ?: return@runOnMain
        rootView = null

        // Destrói o ciclo de vida ANTES de remover: o Compose descarta a composição.
        lifecycleOwner?.destroy()
        lifecycleOwner = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "A janela já tinha sido removida", e)
        }
        uiState = OverlayUiState()
    }

    // ------------------------------------------------------------------
    // Estado dos cards
    // ------------------------------------------------------------------

    /** Altera o estado de qualquer thread; a mudança é aplicada na thread principal. */
    fun update(transform: (OverlayUiState) -> OverlayUiState) = runOnMain {
        uiState = transform(uiState)
    }

    fun setCard(card: HudCard, step: Int = uiState.step) = update { it.copy(card = card, step = step) }

    fun setListening(listening: Boolean) = update {
        it.copy(listening = listening, heard = if (listening) it.heard else "")
    }

    fun setHeard(text: String) = update { it.copy(heard = text) }

    // ------------------------------------------------------------------
    // Toques do usuário
    // ------------------------------------------------------------------

    /** Espera o próximo toque em um botão do overlay. */
    suspend fun nextAction(): HudAction = actionChannel.receive()

    fun tryNextAction(): HudAction? = actionChannel.tryReceive().getOrNull()

    /** Descarta toques antigos (chame antes de cada pergunta). */
    fun drainActions() {
        while (actionChannel.tryReceive().isSuccess) { /* descarta */ }
    }

    private fun emitAction(action: HudAction) {
        actionChannel.trySend(action)
    }

    // ------------------------------------------------------------------
    // Implementação
    // ------------------------------------------------------------------
    private fun addWindow() {
        if (rootView != null) return

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(appContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                HudTheme {
                    HudOverlay(state = uiState, onAction = { emitAction(it) })
                }
            }
        }

        owner.start()   // precisa estar RESUMED antes de a janela ser anexada
        try {
            windowManager.addView(view, buildLayoutParams())
            rootView = view
            lifecycleOwner = owner
            Log.i(TAG, "Overlay exibido")
        } catch (e: Exception) {
            Log.e(TAG, "Não foi possível exibir o overlay", e)
            owner.destroy()
        }
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // NOT_FOCUSABLE: não rouba o teclado/foco do app de trás.
            // NOT_TOUCH_MODAL: toques fora do card passam para o app de trás.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBarHeight() + dp(8)
            title = "JarvisOverlay"
        }

    private fun statusBarHeight(): Int {
        val id = appContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) appContext.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).roundToInt()

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private companion object {
        const val TAG = "OverlayController"
    }
}

/**
 * O Compose exige um "dono de ciclo de vida" na árvore de views. Numa Activity ele já existe;
 * numa janela criada por um Service, não. Esta classe faz esse papel.
 */
private class OverlayLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {

    private val registry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val viewModelStore: ViewModelStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    init {
        // Ordem obrigatória: attach + restore antes de o ciclo de vida sair de INITIALIZED.
        savedStateController.performAttach()
        savedStateController.performRestore(null)
    }

    fun start() {
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

/**
 * Ponto de encontro entre o JarvisService (dono do [OverlayController]) e a WakeActivity,
 * que precisa do mesmo controlador para desenhar o HUD sobre a tela de bloqueio.
 */
object OverlayHost {
    @Volatile
    var controller: OverlayController? = null
}
