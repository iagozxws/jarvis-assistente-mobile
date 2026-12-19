package com.jarvis.assistant

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jarvis.assistant.overlay.HudAction
import com.jarvis.assistant.overlay.HudOverlay
import com.jarvis.assistant.overlay.OverlayController
import com.jarvis.assistant.overlay.OverlayHost
import com.jarvis.assistant.ui.theme.HudTheme

/**
 * Tela transparente com duas funções:
 *
 *  1. ACORDAR o aparelho (turnScreenOn) e aparecer sobre a tela de bloqueio (showWhenLocked);
 *  2. com o aparelho BLOQUEADO, desenhar o HUD ela mesma: o Android não mostra janelas
 *     flutuantes sobre a tela de bloqueio, mas mostra uma Activity com showWhenLocked.
 *
 * Com o aparelho desbloqueado quem desenha o HUD é a janela flutuante (OverlayController),
 * e esta tela só acende a tela e se fecha sozinha.
 */
class WakeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this

        // Reforça o que o manifest já declara (necessário em alguns fabricantes).
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()

        val controller = OverlayHost.controller
        if (controller == null || !controller.activityHosted) {
            // Só precisávamos acender a tela.
            Handler(Looper.getMainLooper()).postDelayed({ finish() }, 800)
            return
        }

        // Botão "voltar" equivale a ✕ (encerra a rotina).
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                controller.dispatch(HudAction.CLOSE)
            }
        })

        setContent {
            HudTheme { WakeContent(controller) }
        }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: WakeActivity? = null

        val isOpen: Boolean get() = instance != null

        /** Chamado pelo serviço quando a rotina termina. */
        fun finishIfOpen() {
            val activity = instance ?: return
            activity.runOnUiThread { activity.finish() }
        }
    }
}

@Composable
private fun WakeContent(controller: OverlayController) {
    Box(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 8.dp)
    ) {
        // Lê o estado do controlador: cada mudança dele redesenha o HUD aqui.
        HudOverlay(state = controller.state, onAction = { controller.dispatch(it) })
    }
}
