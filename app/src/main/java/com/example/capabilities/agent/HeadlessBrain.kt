package com.example.capabilities.agent

import android.content.Context
import com.example.browser.MurBrowserController
import com.example.capabilities.background.Routine
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.guard.MurGuard
import com.example.capabilities.mcp.McpManager
import com.example.configureAppCheck
import com.example.data.BodyAwarenessSnapshot
import com.example.data.MurBrainRepository
import com.example.data.MurLocalStore
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.MurTools
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.flow.first

/**
 * Cerebro sin interfaz (Fase 3.6): reconstruye el mismo pipeline que la app viva
 * —store, guard, MCP, tools y brain— para que las rutinas y el feed se ejecuten
 * con la app cerrada, sin depender del ViewModel.
 *
 * Diferencias honestas frente a la app abierta:
 *  - Las herramientas que exigen pantalla (navegador, video, correo, poses,
 *    acciones Android) se desactivan y lo dicen ([MurTools] modo headless).
 *  - Nadie puede aprobar: el guard deniega lo sensible con un mensaje claro en
 *    vez de colgarse esperando una tarjeta que no se ve.
 *  - App Check se instala a mano, porque normalmente lo hace [MainActivity].
 */
object HeadlessBrain {

    class Runtime(
        val context: Context,
        val store: MurLocalStore,
        val tools: MurTools,
        val brain: MurBrainRepository,
        val runtime: AgentRuntime,
        val guard: MurGuard,
    ) {
        /** Punto único de ejecución segura en segundo plano respetando Sentinel ([MurGuard]). */
        suspend fun guardedExecute(
            name: String,
            args: Map<String, kotlinx.serialization.json.JsonElement>,
        ): String {
            if (!guard.authorize(name, args)) {
                return guard.denialMessage
            }
            return tools.execute(name, args)
        }

        /** Ejecuta la instrucción de una rutina con el cerebro guardado del usuario. */
        suspend fun runRoutine(routine: Routine): String {
            val prefs = runCatching { store.userPrefsFlow.first() }.getOrNull()
            val mode = prefs?.brainMode ?: BrainMode.GEMINI
            val config = prefs?.openAiConfig ?: OpenAiApiConfig()
            val geminiConfig = prefs?.geminiConfig ?: GeminiApiConfig()
            return runCatching {
                val result = runtime.runTurn(
                    AgentTurnRequest(
                        userText = routine.instruction,
                        history = emptyList(),
                        moodState = MoodState(),
                        bodyState = BodyAwarenessSnapshot(),
                        mode = mode,
                        openAiConfig = config,
                        geminiConfig = geminiConfig,
                    ),
                )
                val reply = result.director.reply
                if (reply.isNotBlank()) {
                    store.appendMemory("Rutina \"${routine.name}\": ${reply.take(200)}")
                }
                reply.ifBlank { "Rutina ejecutada sin respuesta." }
            }.getOrElse { err ->
                "No pude ejecutar la rutina \"${routine.name}\": ${err.message ?: "error inesperado"}"
            }
        }
    }

    @Volatile
    private var cached: Runtime? = null

    fun get(context: Context): Runtime =
        cached ?: synchronized(this) {
            cached ?: build(context.applicationContext).also { cached = it }
        }

    private fun build(context: Context): Runtime {
        // App Check lo instala MainActivity; en un worker sin UI hay que hacerlo aquí.
        runCatching { configureAppCheck(context, null) }

        val store = MurLocalStore(context)
        val configStore = MurConfigStore(context)
        val guard = MurGuard(configStore).apply {
            denialMessage = "Esta acción necesita la aprobación de la persona y ahora no hay interfaz abierta. " +
                "No la repitas: dile que te pida que la ejecute cuando esté usando MUR."
        }
        val mcp = McpManager(configStore)
        val tools = MurTools(context, store, MurBrowserController(context), { null }, mcp, headless = true)
        val brain = MurBrainRepository(store, tools, guard = guard)
        return Runtime(context, store, tools, brain, DefaultAgentRuntime(brain), guard)
    }
}
