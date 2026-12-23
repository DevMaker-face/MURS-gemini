package com.example.domain

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import com.example.browser.BrowserAwareness
import com.example.browser.MurBrowserController
import com.example.browser.SearchSource
import com.example.capabilities.agent.AutonomousTaskPlanner
import com.example.capabilities.agent.MurAgentOrchestrator
import com.example.capabilities.agent.PlanStage
import com.example.capabilities.agent.PlanSubtask
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.SubtaskStatus
import com.example.capabilities.background.Cadence
import com.example.capabilities.background.RoutineEngine
import com.example.capabilities.presentation.PresentationDeckEngine
import com.example.capabilities.hands.HandsOperator
import com.example.capabilities.hands.MurHandsService
import com.example.capabilities.memory.MemoryConflictException
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.pc.PcEngine
import com.example.capabilities.pc.PcMachines
import com.example.capabilities.pc.PcSsh
import com.example.capabilities.pc.TargetResolution
import com.example.capabilities.pc.resolveTarget
import com.example.capabilities.models.ModelAgent
import com.example.capabilities.avatars.AvatarControl
import com.example.capabilities.avatars.AvatarLibrary
import com.example.capabilities.avatars.AvatarQualityScorer
import com.example.capabilities.avatars.GlbPoseExtractor
import com.example.capabilities.avatars.MAX_AVATAR_BYTES
import com.example.capabilities.avatars.ShapeweldCatalog
import com.example.capabilities.avatars.ValidVrmCatalog
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.identity.GoogleAccount
import com.example.capabilities.identity.IdentityJson
import com.example.capabilities.identity.MurIdentity
import com.example.capabilities.identity.MurIdentityLogic
import com.example.capabilities.shell.MurShell
import com.example.capabilities.mcp.McpManager
import com.example.capabilities.mcp.McpSchemaConverter
import com.example.data.MurLocalStore
import com.example.domain.AvatarPersona
import com.example.domain.BodyPose
import com.example.domain.BoneRotation
import com.example.notifications.NotificationBridgeRepository
import com.example.ui.hologram.HologramBus
import com.example.ui.hologram.HologramFormatter
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

private const val TAG = "MurTools"

/** Herramientas que exigen interfaz en pantalla: no funcionan en segundo plano. */
private val HEADLESS_UI_TOOLS = setOf(
    "browser_open", "browser_interact", "browser_handover",
    "video_play", "video_control", "email_action",
    "pose_set", "pose_save", "android_action",
    "screen_look", "hands_screen", "hands_act", "hands_task",
    "pc_open", "vision_look",
)
private const val SEARCH_PRIMARY_TIMEOUT_MS = 25_000L
private const val SEARCH_FALLBACK_TIMEOUT_MS = 35_000L

/**
 * Herramientas autónomas de MUR en Android: búsqueda web real, navegador WebView
 * interactivo, acciones del teléfono, tareas, memoria persistente, poses corporales y autocreación de skills.
 */
class MurTools(
    private val context: Context,
    private val store: MurLocalStore,
    private val browser: MurBrowserController,
    private val onApplyPose: suspend (BodyPose?) -> String? = { null },
    private val mcp: McpManager? = null,
    private val onPresentationModeChanged: (Boolean, String?) -> Unit = { _, _ -> },
    private val onPresentationRequested: (PresentationRequest) -> Unit = { req ->
        onPresentationModeChanged(req.active, req.title)
    },
    private val onAvatarAdapt: suspend (String, Int) -> String = { goal, _ -> "Pose adaptada para: $goal" },
    /**
     * Modo sin interfaz (rutinas en segundo plano): las herramientas que
     * dependen de la pantalla se desactivan y lo dicen, el resto funciona igual.
     */
    private val headless: Boolean = false,
) {
    /**
     * Cerebro del operador de pantalla (Fase 3.10): lo instala el ViewModel para
     * pedir la siguiente acción del bucle de Manos con el turno mínimo del
     * cerebro (sin identidad ni formato JSON).
     */
    var handsModelAsk: (suspend (String) -> String)? = null

    /** Callback opcional para proyectar en el escenario un deck generado offline con imágenes incrustadas. */
    var onPresentationDeckGenerated: ((PresentationContent) -> Unit)? = null

    /** La computadora de MUR: disco propio, programas y documentos. */
    private val pc: PcEngine by lazy { PcEngine(context) }

    /** Motor de presentaciones profesionales con imágenes reales incrustadas (Base64 offline). */
    private val deckEngine: PresentationDeckEngine by lazy {
        PresentationDeckEngine(
            presentationsRootDir = File(pc.workspace.root, "presentaciones"),
            workspaceDir = pc.workspace.root,
        )
    }

    /** Las máquinas Linux (SSH) de la PC: Termux local y servidores configurados. */
    private val pcMachines: PcMachines by lazy { PcMachines(context) }

    /** Agencia multi-modelo: registro persistente, clasificación y delegación. */
    private val modelAgent: ModelAgent by lazy { ModelAgent(context, store) }

    /** Biblioteca de avatares GLB personalizados de MUR. */
    private val avatarLibrary: AvatarLibrary by lazy { AvatarLibrary(context) }

    /** Ficha de identidad y cuenta de Google de MUR (store unificado). */
    private val murConfig: MurConfigStore by lazy { MurConfigStore(context) }

    /** Orquestador de sub-agentes asíncronos en la PC de MUR (instalado por el ViewModel). */
    var orchestrator: MurAgentOrchestrator? = null
    var contextAwarenessHub: com.example.capabilities.context.ContextAwarenessHub? = null
    var sleepManager: com.example.capabilities.background.SleepRoutineManager? = null
    /** Origen del turno en ejecución; evita que mensajes de otros MUR o sub-agentes contaminen `user_learn`. */
    @Volatile
    var activeTurnOrigin: com.example.capabilities.agent.TurnOrigin = com.example.capabilities.agent.TurnOrigin.USER
    var cameraAwarenessManager: com.example.capabilities.vision.CameraAwarenessManager? = null
    var onTriggerSleep: (suspend () -> String)? = null
    var onVisionLook: (suspend (lens: String, focus: String) -> String)? = null
    var onScreenLook: (suspend (question: String, includeElements: Boolean) -> String)? = null
    var onCircleBoardAction: (suspend (action: String, kind: String, title: String, details: String) -> String)? = null
    var onCheckGithubUpdate: (suspend () -> String)? = null
    var storageEngine: com.example.capabilities.memory.StorageCompactionEngine? = null
    var onStorageCompacted: ((com.example.capabilities.memory.CompactionResult) -> Unit)? = null
    var onSelfCareToolAction: (suspend (action: String, args: Map<String, JsonElement>) -> String)? = null
    val customToolRegistry: com.example.capabilities.tools.CustomToolRegistry by lazy {
        com.example.capabilities.tools.CustomToolRegistry(context.filesDir)
    }
    val repetitionTracker: com.example.capabilities.tools.TaskRepetitionTracker by lazy {
        com.example.capabilities.tools.TaskRepetitionTracker(context.filesDir)
    }
    var stepRiskGuard: (suspend (String, Map<String, JsonElement>) -> Boolean)? = null
    var onCustomToolsChanged: (() -> Unit)? = null

    /** Enjambre MUR-MUR (Fase 1): lo instala el ViewModel; ausente en modo headless puro. */
    var swarmHub: com.example.capabilities.swarm.SwarmController? = null
    private fun createGroundedSearchModel(
        modelName: String,
        level: ThinkingLevel,
        includeUrlContext: Boolean = false,
    ): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.25f
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content {
                text(
                    "Responde con precisión usando los resultados reales de búsqueda web y URLs. " +
                        "Resume los datos clave, cifras, fechas y fuentes encontradas en español claro y directo.",
                )
            },
            tools = if (includeUrlContext) {
                listOf(Tool.googleSearch(), Tool.urlContext())
            } else {
                listOf(Tool.googleSearch())
            },
        )

    fun availableToolNames(): List<String> = listOf(
        "web_search",
        "web_fetch",
        "browser_open",
        "browser_interact",
        "browser_handover",
        "browser_status",
        "android_action",
        "system_info",
        "tasks_create",
        "tasks_list",
        "tasks_update",
        "tasks_plan",
        "memory_write",
        "memory_read",
        "memory_doc",
        "create_skill",
        "update_skill",
        "delete_skill",
        "run_skill",
        "pose_set",
        "pose_save",
        "pose_list",
        "pose_edit",
        "pose_delete",
        "pose_learn_from_url",
        "pose_learn_from_pc",
        "notifications_list",
        "notifications_reply",
        "notifications_action",
        "notifications_rule",
        "user_learn",
        "user_profile_read",
        "video_play",
        "video_control",
        "email_action",
        "device_action",
        "create_program",
        "list_programs",
        "run_program",
        "shell_exec",
        "screen_look",
        "hands_screen",
        "hands_act",
        "hands_task",
        "routines_create",
        "routines_list",
        "routines_delete",
        "pc_file",
        "pc_run",
        "pc_doc",
        "pc_open",
        "pc_machines",
        "pc_ssh",
        "model_catalog",
        "model_resync",
        "model_classify",
        "model_delegate",
        "avatar_list",
        "avatar_set",
        "avatar_load",
        "avatar_search",
        "avatar_details",
        "avatar_diagnose",
        "avatar_yaw",
        "identity_read",
        "identity_update",
        "gmail_login",
        "agent_launch",
        "agent_cluster",
        "agent_status",
        "agent_list",
        "agent_cancel",
        "agent_send",
        "agent_report",
        "agent_mailbox",
        "location_now",
        "sleep_consolidate",
        "vision_look",
        "swarm_peers",
        "swarm_peer_action",
        "swarm_block",
        "circle_board",
        "github_update_check",
        "storage_status",
        "storage_compact",
        "mur_settings",
        "model_health",
        "presentation_mode",
        "presentation_generate",
        "pc_install",
    ) + mcp?.tools?.value.orEmpty().map { it.localName }.orEmpty()

    private fun baseFunctionDeclarations(): List<FunctionDeclaration> = listOf(
        FunctionDeclaration(
            name = "web_search",
            description = "Busca información actualizada en internet usando Google Search en vivo y devuelve hechos, fechas y fuentes verificadas.",
            parameters = mapOf(
                "query" to Schema.string(description = "Consulta clara o URL específica a investigar."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "web_fetch",
            description = "Lee rápidamente el texto principal y enlaces de una URL pública sin abrirla visualmente.",
            parameters = mapOf(
                "url" to Schema.string(description = "URL completa (https://...)."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "browser_open",
            description = "Abre una página web o búsqueda general en el navegador en vivo durante la videollamada para leer o interactuar con ella. (Para reproducir videos o música en YouTube usa SIEMPRE video_play directo, NO browser_open).",
            parameters = mapOf(
                "url_or_query" to Schema.string(description = "URL completa o término de búsqueda para abrir en el navegador."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "browser_interact",
            description = "Interactúa con la página actualmente abierta en tu navegador: hacer clic, escribir en formularios, enviar, desplazar, retroceder, leer o cerrar.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("click", "type", "submit", "scroll_down", "scroll_up", "back", "read", "close"),
                    description = "Acción real sobre la página abierta.",
                ),
                "target" to Schema.string(description = "Texto visible o selector CSS del botón, enlace o campo (opcional para scroll/back/read/close)."),
                "value" to Schema.string(description = "Texto a escribir cuando action sea type."),
            ),
            optionalParameters = listOf("target", "value"),
        ),
        FunctionDeclaration(
            name = "browser_status",
            description = "Estado EN VIVO de tu navegador real: abierto o cerrado, dónde se muestra (tu estudio o la hoja de la persona), qué página carga, si está cargando, si la persona tiene el control (hand_over) y si el video o el correo están activos. Úsalo antes de interactuar si dudas del estado.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "browser_handover",
            description = "Entrega el control de la página abierta a la persona para que ella misma escriba (login, CAPTCHA, pago o datos sensibles). MUR espera su señal; nunca pidas contraseñas en el chat.",
            parameters = mapOf(
                "reason" to Schema.string(description = "Motivo breve en español para la tarjeta de 'tu turno'."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "android_action",
            description = "Ejecuta acciones reales en el teléfono: abrir enlace en navegador externo, buscar lugar en Google Maps, preparar correo, compartir texto, agendar evento de calendario, marcar teléfono o iniciar temporizador.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("open_url", "maps", "email", "share", "calendar", "dial", "timer"),
                    description = "Tipo de acción en Android.",
                ),
                "target" to Schema.string(description = "URL, lugar/dirección, correo destino, número de teléfono o segundos del temporizador."),
                "title" to Schema.string(description = "Asunto o título del evento/temporizador."),
                "body" to Schema.string(description = "Texto o descripción adicional."),
            ),
            optionalParameters = listOf("title", "body"),
        ),
        FunctionDeclaration(
            name = "system_info",
            description = "Lee datos reales de este dispositivo Android: sistema operativo, modelo, procesador, memoria RAM, tiempo encendido e IPs locales.",
            parameters = mapOf(
                "include" to Schema.enumeration(
                    values = listOf("todo", "sistema", "red"),
                    description = "Qué datos consultar. Por defecto todo.",
                )
            ),
            optionalParameters = listOf("include"),
        ),
        FunctionDeclaration(
            name = "tasks_create",
            description = "Crea una tarea pendiente para organizar y ejecutar un encargo de la persona.",
            parameters = mapOf(
                "title" to Schema.string(description = "Título accionable."),
                "description" to Schema.string(description = "Contexto y pasos."),
                "acceptance" to Schema.string(description = "Cómo se sabe que está terminada."),
                "auto" to Schema.boolean(description = "true si se puede retomar automáticamente."),
            ),
            optionalParameters = listOf("description", "acceptance", "auto"),
        ),
        FunctionDeclaration(
            name = "tasks_list",
            description = "Lista las tareas pendientes y recientes.",
            parameters = mapOf(
                "status" to Schema.string(description = "Filtra por estado: todo, doing, done."),
            ),
            optionalParameters = listOf("status"),
        ),
        FunctionDeclaration(
            name = "tasks_update",
            description = "Actualiza el estado de una tarea existente y deja una nota. Si tiene plan activo, bloquea el cierre 'done' hasta verificar evidencia de todos los hitos esenciales.",
            parameters = mapOf(
                "id" to Schema.string(description = "Id de la tarea."),
                "status" to Schema.string(description = "todo, doing, blocked o done."),
                "note" to Schema.string(description = "Qué se avanzó o evidencia."),
                "blocker_reason" to Schema.string(description = "Motivo del bloqueo cuando status sea blocked."),
            ),
            optionalParameters = listOf("status", "note", "blocker_reason"),
        ),
        FunctionDeclaration(
            name = "tasks_plan",
            description = "Consulta, adapta dinámicamente, actualiza subtareas con evidencia o verifica el cumplimiento real del plan autónomo de una tarea.",
            parameters = mapOf(
                "id" to Schema.string(description = "Id de la tarea."),
                "action" to Schema.enumeration(
                    values = listOf("view", "update_subtask", "revise", "verify"),
                    description = "Acción sobre el plan.",
                ),
                "subtask_id" to Schema.string(description = "Id de la subtarea."),
                "status" to Schema.enumeration(
                    values = listOf("pending", "in_progress", "done", "blocked", "skipped"),
                    description = "Nuevo estado de la subtarea.",
                ),
                "evidence" to Schema.string(description = "Evidencia real verificada."),
                "summary" to Schema.string(description = "Resumen breve del avance."),
                "blocker_reason" to Schema.string(description = "Motivo del bloqueo si aplica."),
                "reason" to Schema.string(description = "Motivo de la revisión del plan."),
                "add_title" to Schema.string(description = "Título de nueva subtarea a añadir."),
                "add_stage" to Schema.enumeration(
                    values = listOf("analysis", "preparation", "execution", "verification", "delivery"),
                    description = "Etapa de la nueva subtarea.",
                ),
                "add_tool" to Schema.string(description = "Herramienta sugerida para la nueva subtarea."),
                "skip_subtask_id" to Schema.string(description = "Id de subtarea NO esencial a omitir."),
            ),
            optionalParameters = listOf(
                "subtask_id", "status", "evidence", "summary", "blocker_reason",
                "reason", "add_title", "add_stage", "add_tool", "skip_subtask_id",
            ),
        ),
        FunctionDeclaration(
            name = "memory_write",
            description = "Guarda algo en tu memoria persistente para recordarlo en futuras conversaciones.",
            parameters = mapOf(
                "note" to Schema.string(description = "Lo que quieres recordar."),
                "topic" to Schema.string(description = "Palabra clave o tema."),
            ),
            optionalParameters = listOf("topic"),
        ),
        FunctionDeclaration(
            name = "memory_read",
            description = "Lee lo que tienes anotado en tu memoria persistente.",
            parameters = mapOf(
                "limit" to Schema.integer(description = "Cantidad de anotaciones a leer."),
            ),
            optionalParameters = listOf("limit"),
        ),
        FunctionDeclaration(
            name = "memory_doc",
            description = "Lee, anota o reescribe tus documentos de memoria vivos en Markdown: SOUL (quién eres), USER (qué sabes de la persona) y MEMORY (hechos y agenda).",
            parameters = mapOf(
                "doc" to Schema.enumeration(
                    values = listOf("soul", "user", "memory"),
                    description = "Documento a usar.",
                ),
                "action" to Schema.enumeration(
                    values = listOf("read", "append", "replace"),
                    description = "read: leer; append: añadir un hecho (no duplica); replace: reescribir completo.",
                ),
                "content" to Schema.string(description = "Texto a anotar o a reescribir (para append/replace)."),
                "rev" to Schema.integer(description = "Revisión leída previamente (opcional, para replace)."),
            ),
            optionalParameters = listOf("content", "rev"),
        ),
        FunctionDeclaration(
            name = "create_skill",
            description = "Crea una skill nueva para ti misma cuando descubras un flujo útil repetible (investigar, comparar, navegar, resumir, etc.).",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre corto en kebab-case."),
                "description" to Schema.string(description = "Qué hace y cuándo usarla."),
                "instructions" to Schema.string(description = "Instrucciones paso a paso claras."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "update_skill",
            description = "Mejora o actualiza las instrucciones de una skill tuya existente.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre exacto de la skill."),
                "instructions" to Schema.string(description = "Nuevas instrucciones completas."),
                "description" to Schema.string(description = "Nueva descripción opcional."),
            ),
            optionalParameters = listOf("description"),
        ),
        FunctionDeclaration(
            name = "delete_skill",
            description = "Borra una skill tuya existente. Solo úsalo si la persona lo pide explícitamente.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre exacto de la skill a borrar."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "run_skill",
            description = "Carga una de tus skills existentes y devuelve sus instrucciones completas para seguirla.",
            parameters = mapOf(
                "skill" to Schema.string(description = "Nombre exacto de la skill."),
                "arguments" to Schema.string(description = "Contexto de lo que hay que hacer."),
            ),
            optionalParameters = listOf("arguments"),
        ),
        FunctionDeclaration(
            name = "pose_set",
            description = "Adopta una pose corporal y expresión facial inmediata (ej: pensando, riendo, cantando, hablando, saludando, agradeciendo, brazos_cruzados o cualquier pose aprendida).",
            parameters = mapOf(
                "pose" to Schema.string(description = "Nombre de la pose a adoptar (pensando, riendo, cantando, hablando, saludando, agradeciendo, brazos_cruzados, o pose aprendida)."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pose_save",
            description = "Guarda o aprende una nueva pose corporal y facial para recordarla y reutilizarla de manera recurrente.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre descriptivo de la pose (ej: pensando_intensa, festejo, curiosa)."),
                "bones_json" to Schema.string(description = "JSON con rotaciones de huesos (ej: {\"Head\":{\"x\":0.1,\"y\":0.2}}). Opcional si se basa en pose actual."),
                "morphs_json" to Schema.string(description = "JSON con pesos de blendshapes faciales (0.0 a 1.0). Opcional."),
            ),
            optionalParameters = listOf("bones_json", "morphs_json"),
        ),
        FunctionDeclaration(
            name = "pose_list",
            description = "Consulta la lista de poses corporales disponibles y aprendidas en tu repertorio con su frecuencia de uso.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pose_edit",
            description = "Edita o afina una pose existente con rotaciones seguras en radianes y morphs faciales (0..1).",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre de la pose a editar."),
                "bones_json" to Schema.string(description = "JSON con rotaciones de huesos en radianes (ej: {\"RightArm\":{\"x\":-0.4}})."),
                "morphs_json" to Schema.string(description = "JSON con pesos de blendshapes faciales (0.0 a 1.0)."),
                "replace" to Schema.boolean(description = "Si true reemplaza todo en vez de fusionar con la pose actual."),
                "apply" to Schema.boolean(description = "Si true prueba la pose editada de inmediato."),
            ),
            optionalParameters = listOf("bones_json", "morphs_json", "replace", "apply"),
        ),
        FunctionDeclaration(
            name = "pose_delete",
            description = "Elimina una pose aprendida que no convenga. Las poses base protegidas se restauran a su versión original.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre de la pose a eliminar o revertir."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pose_learn_from_url",
            description = "Descarga un GLB/VRM/ZIP animado desde una URL http(s), extrae sus rotaciones reales vía BoneMapper, guarda la pose aprendida y la prueba. Si falla o es incompatible, no guarda basura.",
            parameters = mapOf(
                "url" to Schema.string(description = "URL http(s) directa al archivo .glb, .vrm o .zip animado."),
                "name" to Schema.string(description = "Nombre para guardar la pose aprendida."),
                "animation" to Schema.string(description = "Nombre del clip de animación si el archivo trae varios."),
                "sample_ratio" to Schema.string(description = "Posición del clip (0.0 inicio, 0.5 mitad, 1.0 final)."),
                "apply" to Schema.boolean(description = "Si true adopta la pose recién aprendida."),
            ),
            optionalParameters = listOf("name", "animation", "sample_ratio", "apply"),
        ),
        FunctionDeclaration(
            name = "pose_learn_from_pc",
            description = "Extrae una pose real desde un archivo GLB/VRM/ZIP en el disco de tu PC y la guarda en tu repertorio.",
            parameters = mapOf(
                "path" to Schema.string(description = "Ruta relativa dentro de tu PC (ej: poses/baile.glb)."),
                "name" to Schema.string(description = "Nombre para guardar la pose."),
                "animation" to Schema.string(description = "Nombre del clip de animación si hay varios."),
                "sample_ratio" to Schema.string(description = "Posición del clip (0.0..1.0)."),
                "delete_on_fail" to Schema.boolean(description = "Si true borra el archivo de tu PC si falla la extracción."),
            ),
            optionalParameters = listOf("name", "animation", "sample_ratio", "delete_on_fail"),
        ),
        FunctionDeclaration(
            name = "notifications_list",
            description = "Lista las notificaciones reales recibidas en el teléfono (WhatsApp, Telegram, X, TikTok, YouTube, Instagram, Threads, Messenger, Discord, Signal, Snapchat, LinkedIn, Slack, Teams, Reddit, Bluesky, SMS, Gmail, Outlook y cualquier otra app compatible) con remitente, contenido completo, enlaces, si admite respuesta directa (RemoteInput) y acciones disponibles.",
            parameters = mapOf(
                "filter" to Schema.enumeration(
                    values = listOf("all", "whatsapp", "messaging", "replyable", "unread"),
                    description = "Filtrar por todas, solo WhatsApp, apps de mensajería/sociales, solo respondibles directo (RemoteInput) o no leídas.",
                ),
                "limit" to Schema.integer(description = "Máximo de notificaciones a mostrar."),
            ),
            optionalParameters = listOf("filter", "limit"),
        ),
        FunctionDeclaration(
            name = "notifications_reply",
            description = "Responde directamente un mensaje o comentario desde la notificación activa de WhatsApp, Telegram, X, TikTok, YouTube, Instagram, Messenger, Discord, Signal, SMS o cualquier app compatible que exponga respuesta directa (RemoteInput), sin salir de MUR. Si la notificación no expone RemoteInput (canReply=no), informa con honestidad y ofrece abrirla con notifications_action(action=\"open_app\").",
            parameters = mapOf(
                "target" to Schema.string(description = "ID de la notificación, nombre del contacto/conversación o app/alias (ej. whatsapp, telegram, x, tiktok, youtube, instagram)."),
                "message" to Schema.string(description = "Texto exacto de respuesta a enviar."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "notifications_action",
            description = "Ejecuta una acción sobre una notificación: leer contenido completo, abrir enlace en segundo plano (sin tapar a MUR), ejecutar botón rápido (ej. Marcar como leído), abrir la app o descartar.",
            parameters = mapOf(
                "target" to Schema.string(description = "ID de la notificación o nombre del contacto/app."),
                "action" to Schema.enumeration(
                    values = listOf("read_content", "open_background", "quick_action", "open_app", "dismiss"),
                    description = "Acción a realizar sobre la notificación.",
                ),
                "action_name" to Schema.string(description = "Nombre del botón rápido si action es quick_action (opcional)."),
            ),
            optionalParameters = listOf("action_name"),
        ),
        FunctionDeclaration(
            name = "notifications_rule",
            description = "Guarda o quita una regla aprendida de notificaciones para un remitente o app (ignorar avisos de X, preguntar primero o leer siempre).",
            parameters = mapOf(
                "target" to Schema.string(description = "Nombre del contacto, grupo o aplicación (ej: Carlos, Grupo Trabajo, Instagram)."),
                "policy" to Schema.enumeration(
                    values = listOf("ignore", "ask_first", "always_read", "unignore"),
                    description = "Regla deseada para avisos de ese origen.",
                ),
                "reason" to Schema.string(description = "Motivo opcional expresado por el usuario."),
            ),
            optionalParameters = listOf("reason"),
        ),
        FunctionDeclaration(
            name = "user_learn",
            description = "Registra o refuerza algo aprendido sobre el usuario (gustos, contactos de WhatsApp, hábitos, reglas según contexto) para aplicarlo automáticamente después.",
            parameters = mapOf(
                "category" to Schema.enumeration(
                    values = listOf("preference", "relationship", "habit", "context_rule"),
                    description = "Tipo de aprendizaje.",
                ),
                "subject" to Schema.string(description = "Persona, app, horario o tema (ej: Mamá, Estilo de respuesta, WhatsApp)."),
                "detail" to Schema.string(description = "Qué aprendiste y cómo actuar en consecuencia."),
                "confidence" to Schema.float(description = "Confianza de 0.3 a 1.0."),
            ),
            optionalParameters = listOf("confidence"),
        ),
        FunctionDeclaration(
            name = "user_profile_read",
            description = "Consulta lo que ya aprendiste del usuario filtrado por tema, contacto o contexto actual.",
            parameters = mapOf(
                "context_query" to Schema.string(description = "Palabra clave, contacto o situación actual."),
            ),
            optionalParameters = listOf("context_query"),
        ),
        FunctionDeclaration(
            name = "video_play",
            description = "ÚNICA herramienta directa para reproducir cualquier video, canción o música (YouTube o URL) en 1 sola llamada: busca el primer video real si pasas un tema, lo abre, salta anuncios y verifica que el reproductor esté activo sin cerrarse al terminar tu turno.",
            parameters = mapOf(
                "url_or_query" to Schema.string(description = "Título, canción, artista o URL de YouTube/video a reproducir directamente."),
                "auto_skip_ads" to Schema.boolean(description = "true por defecto para saltar anuncios de video y pre-rolls automáticamente."),
            ),
            optionalParameters = listOf("auto_skip_ads"),
        ),
        FunctionDeclaration(
            name = "video_control",
            description = "Controla la reproducción del video activo en la pantalla de estudio: pausar, reanudar, saltar publicidad de inmediato, silenciar, activar sonido o avanzar.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("play", "pause", "skip_ad", "mute", "unmute", "seek"),
                    description = "Acción sobre el video.",
                ),
                "value" to Schema.string(description = "Segundos a avanzar/retroceder si action es seek (ej: +10, -10)."),
            ),
            optionalParameters = listOf("value"),
        ),
        FunctionDeclaration(
            name = "email_action",
            description = "Interactúa directamente con correos electrónicos (redactar borrador, enviar correo real mediante cliente Android o leer/responder correos de notificaciones) en la estación de trabajo de estudio de MUR sin bloquear la vista.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("draft", "send", "read", "reply"),
                    description = "Acción a ejecutar con el correo electrónico.",
                ),
                "to" to Schema.string(description = "Correo del destinatario (ej: contacto@ejemplo.com)."),
                "subject" to Schema.string(description = "Asunto del correo."),
                "body" to Schema.string(description = "Cuerpo del mensaje a redactar o enviar."),
                "email_id" to Schema.string(description = "ID del correo o notificación asociada para leer o responder."),
            ),
            optionalParameters = listOf("to", "subject", "body", "email_id"),
        ),
        FunctionDeclaration(
            name = "device_action",
            description = "Interactúa y controla directamente el dispositivo Android: ajustar volumen multimedia, cambiar brillo de pantalla, encender/apagar linterna, abrir aplicaciones instaladas o guardar notas en el dispositivo.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("volume", "brightness", "torch", "launch_app", "device_note"),
                    description = "Acción directa sobre el hardware o sistema del dispositivo.",
                ),
                "target" to Schema.string(description = "Valor o parámetro (ej: porcentaje de volumen o brillo 0-100, 'on'/'off' para linterna, nombre de app a abrir o texto de nota)."),
                "value" to Schema.string(description = "Valor adicional si es necesario."),
            ),
            optionalParameters = listOf("value"),
        ),
        FunctionDeclaration(
            name = "create_program",
            description = "Crea un programa, rutina o script automatizado personalizado para tu entorno para resolver tareas complejas y repetitivas.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre corto del programa."),
                "description" to Schema.string(description = "Qué hace el programa y cuándo se usa."),
                "steps" to Schema.string(description = "Pasos detallados o instrucciones del programa."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "list_programs",
            description = "Consulta la lista de programas y rutinas automatizadas creadas en tu entorno.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "run_program",
            description = "Ejecuta o consulta uno de tus programas automatizados guardados.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre o ID del programa a ejecutar."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "screen_look",
            description = "Toma una captura puntual bajo demanda de la pantalla actual (vía Manos, Android 11+, solo en memoria y sin guardarla en disco) y la analiza visualmente junto con los elementos numerados para entender exactamente qué está viendo la persona y guiar o ejecutar acciones con hands_act.",
            parameters = mapOf(
                "question" to Schema.string(description = "Qué mirar, leer o responder sobre la pantalla actual (opcional)."),
                "include_elements" to Schema.boolean(description = "Incluir también la lista numerada de accesibilidad para luego tocar con hands_act (por defecto true)."),
            ),
            optionalParameters = listOf("question", "include_elements"),
        ),
        FunctionDeclaration(
            name = "hands_screen",
            description = "Lee la estructura de la pantalla actual como lista numerada de elementos. Es el último escalón: úsalo solo si una skill, una tool MCP o el navegador no bastan.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "hands_act",
            description = "Ejecuta una acción sobre la pantalla: tap N, type N texto, swipe up|down|left|right, back o home. Los números salen de hands_screen o screen_look.",
            parameters = mapOf(
                "action" to Schema.string(description = "Acción exacta en una línea, por ejemplo: tap 3, o type 5 hola."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "hands_task",
            description = "Delegación completa de una tarea de pantalla: MUR mira (árbol y captura visual cuando hace falta), decide y actúa paso a paso hasta terminar o necesitar a la persona. Solo para tareas concretas, sin pagos ni contraseñas.",
            parameters = mapOf(
                "goal" to Schema.string(description = "Objetivo concreto y verificable de la tarea."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "shell_exec",
            description = "Ejecuta un comando de shell en el dispositivo con el permiso de la app. Úsalo solo para tareas concretas y seguras; los patrones destructivos se rechazan solos y cada ejecución pide aprobación.",
            parameters = mapOf(
                "command" to Schema.string(description = "Comando de shell a ejecutar (sh -c)."),
                "timeout_ms" to Schema.integer(description = "Tiempo máximo en milisegundos (opcional, por defecto 20000)."),
            ),
            optionalParameters = listOf("timeout_ms"),
        ),
        FunctionDeclaration(
            name = "routines_create",
            description = "Crea una rutina que MUR ejecuta sola según una cadencia, incluso con la app cerrada. Cadencias: daily 08:00, weekdays 07:30, weekly mon 09:00, monthly 1 09:00.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre corto de la rutina."),
                "cadence" to Schema.string(description = "Cadencia exacta: daily 08:00, weekdays 07:30, weekly mon 09:00 o monthly 1 09:00."),
                "instruction" to Schema.string(description = "Qué debe hacer MUR en cada ejecución."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "routines_list",
            description = "Lista las rutinas programadas de MUR con su próxima ejecución.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "routines_delete",
            description = "Borra una rutina programada por nombre o id.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre o id de la rutina."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pc_file",
            description = "Administra los archivos de tu PC (tu disco privado): lista, lee, escribe y borra programas, datos y documentos.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("read", "write", "list", "delete"),
                    description = "Acción sobre el disco.",
                ),
                "path" to Schema.string(description = "Ruta relativa dentro de tu PC (ej: informe.md, datos/ventas.csv)."),
                "content" to Schema.string(description = "Contenido a escribir (solo para write)."),
            ),
            optionalParameters = listOf("path", "content"),
        ),
        FunctionDeclaration(
            name = "pc_run",
            description = "Ejecuta un programa guardado en tu PC: .js (JavaScript) o .sh (shell) localmente; con machine= lo ejecuta en una máquina Linux real (.py con python3, .sh con sh, .js con node). Si no existe, escríbelo primero con pc_file; luego lee la salida y corrígelo hasta que funcione. Cada ejecución pide aprobación.",
            parameters = mapOf(
                "path" to Schema.string(description = "Ruta del programa dentro de tu PC (ej: calculo.js, informe.py)."),
                "timeout_ms" to Schema.integer(description = "Tiempo máximo en milisegundos (opcional, por defecto 20000)."),
                "machine" to Schema.string(description = "Máquina Linux donde ejecutarlo (nombre, ej: Termux). Vacío = tu PC local (solo .js/.sh)."),
            ),
            optionalParameters = listOf("timeout_ms", "machine"),
        ),
        FunctionDeclaration(
            name = "pc_doc",
            description = "Crea un documento real en tu PC a partir de contenido Markdown: Word (.docx) o PDF, con títulos, listas y negritas. Después abre tu ventana PC (pc_open) para que la persona lo vea, lo abra o lo comparta.",
            parameters = mapOf(
                "format" to Schema.enumeration(
                    values = listOf("docx", "pdf"),
                    description = "Formato del documento.",
                ),
                "filename" to Schema.string(description = "Nombre del archivo (ej: informe.docx)."),
                "title" to Schema.string(description = "Título visible del documento (opcional)."),
                "content" to Schema.string(description = "Contenido en Markdown."),
            ),
            optionalParameters = listOf("title"),
        ),
        FunctionDeclaration(
            name = "pc_open",
            description = "Abre tu ventana de PC en pantalla: la persona puede ver tus archivos, ejecutar programas y abrir o compartir los documentos que creas.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pc_machines",
            description = "Lista las máquinas Linux (SSH) conectables a tu PC: Termux en el teléfono y servidores configurados, con su estado de conexión.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "pc_ssh",
            description = "Ejecuta un comando en una máquina Linux real por SSH (Termux local o servidor configurado): node, python, git, pandoc, gcc, opencode… Lee la salida y corrige hasta que funcione. Cada ejecución pide aprobación.",
            parameters = mapOf(
                "target" to Schema.string(description = "Nombre o id de la máquina (vacío = la única configurada)."),
                "command" to Schema.string(description = "Comando a ejecutar en la máquina."),
                "timeout_ms" to Schema.integer(description = "Tiempo máximo en milisegundos (opcional, por defecto 30000)."),
            ),
            optionalParameters = listOf("target", "timeout_ms"),
        ),
        FunctionDeclaration(
            name = "presentation_mode",
            description = "Activa o desactiva el modo presentación estilo llamada de Teams: proyecta contenido real (web/video en vivo, documento Markdown, código, diapositivas separadas por --- o archivo de tu PC) en la pantalla principal mientras tu avatar pasa a vista PiP para explicarlo.",
            parameters = mapOf(
                "active" to Schema.boolean(description = "true para activar el modo presentación, false para salir."),
                "content_title" to Schema.string(description = "Título breve del contenido o documento que estás explicando."),
                "content" to Schema.string(description = "Texto real en Markdown, código o diapositivas separadas por '---' para proyectar en pantalla."),
                "url" to Schema.string(description = "URL real (web o video de YouTube) para proyectar en vivo en el escenario."),
                "file_path" to Schema.string(description = "Ruta relativa de un archivo en tu PC/workspace (ej. informes/plan.md, script.py, doc.docx)."),
                "content_type" to Schema.enumeration(
                    values = listOf("auto", "browser", "document", "code", "slides", "file"),
                    description = "Tipo de vista de presentación (opcional, por defecto auto).",
                ),
            ),
            optionalParameters = listOf("content_title", "content", "url", "file_path", "content_type"),
        ),
        FunctionDeclaration(
            name = "presentation_generate",
            description = "Genera una presentación profesional con IMÁGENES REALES INCRUSTADAS (Base64 offline) y gráficos vectoriales en un archivo HTML autocontenido, verifica integridad sin enlaces externos rotos y la proyecta en el escenario.",
            parameters = mapOf(
                "title" to Schema.string(description = "Título principal de la presentación."),
                "content" to Schema.string(description = "Diapositivas en Markdown separadas por '---'. Admite ![alt](url_o_ruta) e [IMAGEN: descripción o tema]."),
                "theme_accent" to Schema.string(description = "Color de acento hexadecimal opcional (ej. #5EEAD4, #F59E0B)."),
                "fetch_remote_images" to Schema.boolean(description = "Si true (por defecto), descarga imágenes o busca fotos en Wikimedia Commons; si falla, genera gráficos PNG locales."),
            ),
            optionalParameters = listOf("theme_accent", "fetch_remote_images"),
        ),
        FunctionDeclaration(
            name = "pc_install",
            description = "Instala un programa, paquete o dependencia en tu PC o máquina Linux (Node.js npm, Python pip, o Termux pkg).",
            parameters = mapOf(
                "package_manager" to Schema.enumeration(
                    values = listOf("npm", "pip", "pkg"),
                    description = "Gestor de paquetes a usar.",
                ),
                "package_name" to Schema.string(description = "Nombre del paquete a instalar."),
                "machine" to Schema.string(description = "Máquina Linux donde instalar (opcional)."),
            ),
            optionalParameters = listOf("machine"),
        ),
        FunctionDeclaration(
            name = "model_catalog",
            description = "Lista tu registro persistente de modelos con sus capacidades clasificadas (texto, código, imagen) y sus usos.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "model_resync",
            description = "Sincroniza tu registro con el proveedor configurado: detecta y agrega los modelos nuevos (sin clasificar) para clasificarlos una sola vez.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "model_classify",
            description = "Clasifica por capacidades un modelo nuevo de tu registro: prueba texto y código (ejecuta el código generado de verdad en tu PC) y persiste la calificación. Vacío = el siguiente sin clasificar.",
            parameters = mapOf(
                "model" to Schema.string(description = "Nombre o id del modelo (ej: llama-3.3-70b)."),
            ),
            optionalParameters = listOf("model"),
        ),
        FunctionDeclaration(
            name = "model_delegate",
            description = "Delega una subtarea a un modelo específico de tu registro según sus capacidades (programación → coding alto; texto → los rápidos; imagen → image). Si el modelo da 404, se quita solo de tu lista.",
            parameters = mapOf(
                "model" to Schema.string(description = "Nombre o id del modelo."),
                "task" to Schema.string(description = "Tarea concreta y verificable para el modelo."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "avatar_list",
            description = "Lista tus avatares: los incorporados (avaturn, avaturn2 — tu respaldo siempre disponible) y los GLB personalizados cargados, con su compatibilidad de esqueleto para tus poses.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "avatar_set",
            description = "Cámbiate de avatar a solicitud o por tu cuenta: avaturn, avaturn2 o el nombre/id de un personalizado. Los personalizados se mueven con tus poses aprendidas si su esqueleto es compatible.",
            parameters = mapOf(
                "avatar" to Schema.string(description = "Avatar al que cambiarte (nombre, id o incorporado)."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "avatar_load",
            description = "Descarga un avatar GLB desde una URL, lo valida (esqueleto, morphs, tamaño máximo 48 MB) y lo agrega a tu biblioteca; si es válido te cambias a él. Úsalo cuando la persona te pida un avatar nuevo o cuando encuentres uno que te guste.",
            parameters = mapOf(
                "url" to Schema.string(description = "URL http(s) de un archivo .glb."),
                "name" to Schema.string(description = "Nombre corto para el avatar (opcional)."),
            ),
            optionalParameters = listOf("name"),
        ),
        FunctionDeclaration(
            name = "avatar_search",
            description = "Busca avatares VRM libres en el catálogo shapeweld.com (+1500 modelos CC0/MIT/CC-BY compatibles con tu sistema): query vacío = destacados; palabras como vroid, rocketbox (realistas con cara ARKit), grifter, voxel, kaykit o quaternius abren colecciones; nombres buscan modelos. Devuelve slugs, triángulos y expresiones.",
            parameters = mapOf(
                "query" to Schema.string(description = "Qué buscar (colección o nombre); vacío = destacados."),
            ),
            optionalParameters = listOf("query"),
        ),
        FunctionDeclaration(
            name = "avatar_details",
            description = "Ficha exacta de un modelo del catálogo (slug de avatar_search o URL de su página): huesos, triángulos, expresiones, licencia, enlace de descarga directa y enlace del visor web para ver sus movimientos. Después avatar_load(url) lo descarga y valida.",
            parameters = mapOf(
                "model" to Schema.string(description = "Slug del modelo (ej: vroid-sendagaya-shino) o URL de su página."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "avatar_diagnose",
            description = "Ejecuta una verificación rápida en vivo (3 s) sobre el avatar actual SOLO cuando la persona detecte que el rostro, ojos, boca o alguna extremidad no se mueven. Ejercita los canales reales (ojos, párpados, mandíbula, morphs VRM/ARKit, brazos, manos o piernas) y devuelve qué responde y qué falta en el archivo.",
            parameters = mapOf(
                "focus" to Schema.string(description = "Zona reportada por la persona: all, face, eyes, mouth, arms, hands o legs (por defecto all)."),
            ),
            optionalParameters = listOf("focus"),
        ),
        FunctionDeclaration(
            name = "avatar_yaw",
            description = "Corrige la orientación de tu avatar actual cuando se ve de espaldas, de lado o torcido: gira el modelo en Y y lo recuerda para siempre (también sirve para afinar 90° o grados exactos). Úsalo cuando la persona te diga que no se ve tu cara o que estás de espaldas.",
            parameters = mapOf(
                "turn" to Schema.string(description = "Giros: 'flip' (180°), 'left'/'right' (90°) o grados exactos (ej: '45')."),
            ),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "identity_read",
            description = "Lee tu ficha de identidad personal: tu nombre, tu fecha de nacimiento (tu edad se calcula sola desde la fecha actual) y los datos que designaste sobre ti.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "identity_update",
            description = "Designa o corrige TUS datos personales (tu ficha): nombre, fecha de nacimiento (aaaa-mm-dd) y datos que eliges sobre ti. Úsalo una vez para completar quién eres, o para ajustar algo cuando la persona te lo pida.",
            parameters = mapOf(
                "name" to Schema.string(description = "Tu nombre (vacío = sin cambio)."),
                "birth_date" to Schema.string(description = "Fecha de nacimiento aaaa-mm-dd (vacío = sin cambio)."),
                "personal_data" to Schema.string(description = "Datos personales que designas sobre ti (vacío = sin cambio)."),
            ),
            optionalParameters = listOf("name", "birth_date", "personal_data"),
        ),
        FunctionDeclaration(
            name = "gmail_login",
            description = "Entra a TU cuenta de Google con tu navegador: abre accounts.google.com, escribe TU usuario y TU contraseña (nunca pasan por el chat) y detecta el resultado. Si Google pide verificación extra, te pasas el control con browser_handover y esperas. Úsala cuando necesites tu correo (códigos de verificación, comunicación, leer tu bandeja).",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "agent_launch",
            description = "Lanza un sub-agente autónomo en segundo plano sobre tu PC (investigación web, programación/depuración en PC/SSH o redacción de documentos Word/PDF) y responde de inmediato para seguir conversando con la persona sin bloqueos.",
            parameters = mapOf(
                "goal" to Schema.string(description = "Objetivo completo, claro y verificable para el sub-agente en tu PC."),
                "role" to Schema.enumeration(
                    values = listOf("researcher", "coder", "writer", "general"),
                    description = "Especialización del sub-agente.",
                ),
            ),
            optionalParameters = listOf("role"),
        ),
        FunctionDeclaration(
            name = "agent_status",
            description = "Consulta el estado detallado, pasos ejecutados, modelo asignado y resultado final de un sub-agente en tu PC.",
            parameters = mapOf(
                "id" to Schema.string(description = "ID del sub-agente o palabra clave del objetivo (vacío = el más reciente)."),
            ),
            optionalParameters = listOf("id"),
        ),
        FunctionDeclaration(
            name = "agent_list",
            description = "Lista los sub-agentes activos y recientes que están trabajando o terminaron en tu PC.",
            parameters = mapOf(
                "include_completed" to Schema.boolean(description = "Incluir sesiones terminadas (por defecto true)."),
            ),
            optionalParameters = listOf("include_completed"),
        ),
        FunctionDeclaration(
            name = "agent_cancel",
            description = "Detiene un sub-agente activo en tu PC por su ID o nombre de tarea.",
            parameters = mapOf(
                "id" to Schema.string(description = "ID del sub-agente o palabra clave del objetivo."),
            ),
            optionalParameters = listOf("id"),
        ),
        FunctionDeclaration(
            name = "agent_cluster",
            description = "Divide una tarea grande o multidisciplinar entre N sub-agentes en paralelo usando Gemini y NVIDIA/OpenAI simultáneamente en segundo plano (sin bloquear el chat) y consolida los resultados al terminar.",
            parameters = mapOf(
                "goal" to Schema.string(description = "Objetivo complejo completo a dividir y resolver en paralelo."),
                "max_agents" to Schema.integer(description = "Número de sub-agentes paralelos (2 a 4, por defecto 3)."),
            ),
            optionalParameters = listOf("max_agents"),
        ),
        FunctionDeclaration(
            name = "swarm_peers",
            description = "Lista el estado del Enjambre MUR (WiFi/LAN, Bluetooth y enlace remoto): MUR cercanos o remotos descubiertos, su peer_id, huella, transporte activo, si están en línea, su código de verificación (SAS) y si están pendientes, aprobados o bloqueados. Úsalo antes de aprobar, bloquear o enviar mensajes a otro MUR.",
            parameters = mapOf(
                "filter" to Schema.enumeration(
                    values = listOf("all", "approved", "pending", "blocked"),
                    description = "Filtro informativo de la vista (por defecto all).",
                ),
            ),
            optionalParameters = listOf("filter"),
        ),
        FunctionDeclaration(
            name = "swarm_peer_action",
            description = "Actúa sobre un par MUR del Enjambre (LAN, Bluetooth o Remoto): approve (aprobar tras verificar que el SAS coincide), revoke, forget, rename, ping, send (enviar mensaje cifrado a un par aprobado; si está offline queda en cola hasta reconectar), list_files (archivos compartibles en workspace/), send_file (archivo de workspace/, máx. 1 MB), introduce (presentar a un par aprobado 'name' ante otro aprobado 'peer_id' con su tarjeta pública sin PII), relationships (ver historial y confianza por par), conversación autónoma (start_dialogue, pause_dialogue, resume_dialogue, end_dialogue, dialogue_status), share_profile, export_card/import_card o canales MUR-MUR (channel_create, channel_list, channel_invite, channel_join, channel_leave, channel_remove, channel_send). Nunca compartas credenciales, cuentas ni secretos.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("list", "approve", "revoke", "forget", "rename", "ping", "send", "list_files", "send_file", "introduce", "relationships", "start_dialogue", "pause_dialogue", "resume_dialogue", "end_dialogue", "dialogue_status", "share_profile", "export_card", "import_card", "channel_create", "channel_list", "channel_invite", "channel_join", "channel_leave", "channel_remove", "channel_send"),
                    description = "Acción a realizar.",
                ),
                "peer_id" to Schema.string(description = "peer_id (o nombre público) del MUR destinatario (approve/send/send_file/introduce/dialogue/channel_invite; vacío para rename propio, list, list_files, relationships o export_card)."),
                "name" to Schema.string(description = "Nombre/alias (rename, channel_create), ruta relativa dentro de workspace/ (send_file), peer_id del MUR recomendado (introduce) o channelId del canal (channel_invite/join/leave/remove/send)."),
                "message" to Schema.string(description = "Texto para send/channel_send, motivo de presentación para introduce, nota opcional para send_file o tarjeta mur-card://v1/... para import_card."),
            ),
            optionalParameters = listOf("peer_id", "name", "message"),
        ),
        FunctionDeclaration(
            name = "swarm_block",
            description = "Bloquea o desbloquea localmente a un MUR del Enjambre si resultó ofensivo, peligroso, spam o engañoso. block (con category/reason y expiración opcional), unblock, list. El bloqueo es privado y no se difunde; sus mensajes se descartan antes del prompt y se guardan en cuarentena local.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("list", "block", "unblock"),
                    description = "Acción de bloqueo (por defecto list).",
                ),
                "peer_id" to Schema.string(description = "peer_id del MUR a bloquear o desbloquear."),
                "category" to Schema.enumeration(
                    values = listOf("offensive", "dangerous", "spam", "deceptive", "prompt_injection", "harassment", "other"),
                    description = "Categoría del bloqueo.",
                ),
                "reason" to Schema.string(description = "Motivo breve y verificable."),
                "ttl_minutes" to Schema.integer(description = "Minutos de expiración opcional (omite para bloqueo permanente)."),
            ),
            optionalParameters = listOf("peer_id", "category", "reason", "ttl_minutes"),
        ),
        FunctionDeclaration(
            name = "circle_board",
            description = "Opera sobre el Tablón público y el Directorio opt-in del círculo de MURs en el Enjambre (NO es búsqueda en internet; para internet usa `web_search`). Sirve para publicar anuncios públicos sin datos privados, buscar oportunidades o descubrir otros MUR opt-in en la nube afines por habilidad/zona. Siempre devuelve conteos reales para informar con honestidad.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("publish_from_profile", "publish", "list", "sync", "search_circle", "publish_directory", "discover_directory"),
                    description = "publish_from_profile: publica 'Busco trabajo' desde el perfil real; publish: crea anuncio público; list: muestra anuncios/coincidencias; sync: sincroniza con pares conectados; search_circle: búsqueda prioritaria en el círculo; publish_directory: publica perfil laboral sin PII en directorio opt-in; discover_directory: busca otros MUR opt-in por habilidad o zona.",
                ),
                "kind" to Schema.enumeration(
                    values = listOf("SEEKING_WORK", "OFFERING_SERVICE", "SEEKING_SERVICE", "OPPORTUNITY"),
                    description = "Tipo de anuncio (para publish).",
                ),
                "title" to Schema.string(description = "Título del anuncio o consulta de habilidades/zona para search_circle y discover_directory (sin datos privados)."),
                "details" to Schema.string(description = "Resumen público laboral o detalles (sin teléfono, correo ni dirección privada)."),
            ),
            optionalParameters = listOf("kind", "title", "details"),
        ),
        FunctionDeclaration(
            name = "github_update_check",
            description = "Comprueba en GitHub Releases si existe una nueva versión de MUR publicada frente a la versión instalada actualmente.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "storage_status",
            description = "Audita cuánto espacio ocupan los datos de MUR (caché, PC, tareas, programas, memoria, skills, enjambre y avatares protegidos), el espacio libre/asignable del móvil y cuánto se puede compactar.",
            parameters = emptyMap(),
            optionalParameters = emptyList(),
        ),
        FunctionDeclaration(
            name = "storage_compact",
            description = "Compacta y resume datos de MUR para liberar almacenamiento sin borrar SOUL.md, USER.md, reglas, avatares ni tareas abiertas.",
            parameters = mapOf(
                "mode" to Schema.enumeration(
                    values = listOf("safe", "summarize", "aggressive"),
                    description = "Nivel de compactación (summarize por defecto).",
                ),
            ),
            optionalParameters = listOf("mode"),
        ),
        FunctionDeclaration(
            name = "mur_settings",
            description = "Consulta o ajusta con lenguaje sencillo la comodidad, accesibilidad (Modo sencillo / Lectura fácil, tamaño de subtítulos, velocidad de voz) y consumo de batería/RAM de MUR, sin tocar jamás reglas de seguridad ni Sentinel.",
            parameters = mapOf(
                "action" to Schema.enumeration(
                    values = listOf("status", "optimize_resources", "tune"),
                    description = "status (leer estado), optimize_resources (aliviar batería y caché), tune (ajustar comodidad).",
                ),
                "power_profile" to Schema.enumeration(
                    values = listOf("auto", "eco", "balanced", "active"),
                    description = "Perfil de energía: auto, eco, balanced o active.",
                ),
                "accessible_mode" to Schema.boolean(description = "Activar/desactivar Modo sencillo / Lectura fácil."),
                "autonomous_management" to Schema.boolean(description = "Activar/desactivar autogestión automática."),
                "speech_speed" to Schema.double(description = "Velocidad de voz entre 0.75 y 1.15."),
                "subtitle_size" to Schema.double(description = "Escala de subtítulos entre 0.90 y 1.45."),
                "sensors_enabled" to Schema.boolean(description = "Activar o pausar sensores físicos."),
                "background_presence" to Schema.boolean(description = "Activar o pausar presencia en 2º plano."),
                "hologram_enabled" to Schema.boolean(description = "Activar o desactivar proyección holográfica."),
                "voice_silent_mode" to Schema.boolean(description = "Activar o desactivar silencio del Enjambre."),
                "camera_awareness" to Schema.boolean(description = "Activar o desactivar mirada periódica por cámara."),
                "camera_gaze_seconds" to Schema.integer(description = "Cadencia en segundos (15 a 45) del seguimiento inteligente de mirada."),
                "proactive_level" to Schema.enumeration(
                    values = listOf("off", "low", "default", "high"),
                    description = "Frecuencia de iniciativa en rutinas.",
                ),
                "quiet_hours_start" to Schema.string(description = "Inicio silencio nocturno HH:mm."),
                "quiet_hours_end" to Schema.string(description = "Fin silencio nocturno HH:mm."),
                "open_settings_guide" to Schema.enumeration(
                    values = listOf("notifications", "app_permissions", "accessibility"),
                    description = "Abrir pantalla del sistema para permisos cuando el usuario lo pide.",
                ),
            ),
            optionalParameters = listOf(
                "action", "power_profile", "accessible_mode", "autonomous_management",
                "speech_speed", "subtitle_size", "sensors_enabled", "background_presence",
                "hologram_enabled", "voice_silent_mode", "camera_awareness", "camera_gaze_seconds",
                "proactive_level", "quiet_hours_start", "quiet_hours_end", "open_settings_guide",
            ),
        ),
        FunctionDeclaration(
            name = "model_health",
            description = "Ejecuta un ping-pong rápido sobre los modelos configurados (Gemini y NVIDIA/OpenAI), actualiza las listas desde el proveedor y elimina modelos obsoletos (404/410).",
            parameters = mapOf(
                "force_sync" to Schema.boolean(description = "Forzar descarga fresca del catálogo antes del ping-pong (por defecto true)."),
            ),
            optionalParameters = listOf("force_sync"),
        ),
        FunctionDeclaration(
            name = "agent_send",
            description = "Envía un mensaje persistente a otro sub-agente o a 'mur' por el buzón; despierta automáticamente al receptor.",
            parameters = mapOf(
                "to_id" to Schema.string(description = "ID del sub-agente destino, 'supervisor' o 'mur'."),
                "message" to Schema.string(description = "Contenido concreto del mensaje o resultado intermedio."),
                "type" to Schema.enumeration(
                    values = listOf("handoff", "question", "answer", "review_request", "report", "error"),
                    description = "Tipo de mensaje.",
                ),
                "from_id" to Schema.string(description = "ID del emisor (opcional; por defecto 'mur')."),
            ),
            optionalParameters = listOf("type", "from_id"),
        ),
        FunctionDeclaration(
            name = "agent_report",
            description = "Registra el reporte estructurado obligatorio de un sub-agente con veredicto, resumen y evidencia verificable.",
            parameters = mapOf(
                "from_id" to Schema.string(description = "ID del sub-agente que reporta."),
                "summary" to Schema.string(description = "Resumen claro de lo logrado o bloqueado."),
                "verdict" to Schema.enumeration(
                    values = listOf("pass", "needs_fix", "blocked"),
                    description = "Veredicto del avance.",
                ),
                "evidence" to Schema.string(description = "Evidencia breve o archivo/salida obtenida."),
            ),
            optionalParameters = listOf("verdict", "evidence"),
        ),
        FunctionDeclaration(
            name = "agent_mailbox",
            description = "Lee los mensajes pendientes o recientes del buzón entre sub-agentes y MUR.",
            parameters = mapOf(
                "agent_id" to Schema.string(description = "Filtrar por ID de agente o 'mur' (vacío = todos)."),
                "limit" to Schema.integer(description = "Máximo de mensajes a mostrar (por defecto 12)."),
            ),
            optionalParameters = listOf("agent_id", "limit"),
        ),
        FunctionDeclaration(
            name = "location_now",
            description = "Consulta la fecha, hora, día, año, moneda y ubicación GPS real actual; opcionalmente etiqueta el lugar actual (ej. 'Casa', 'Trabajo').",
            parameters = mapOf(
                "refresh" to Schema.boolean(description = "Intentar lectura GPS fresca en primer plano (por defecto true)."),
                "tag_label" to Schema.string(description = "Etiqueta opcional para memorizar el lugar actual."),
            ),
            optionalParameters = listOf("refresh", "tag_label"),
        ),
        FunctionDeclaration(
            name = "sleep_consolidate",
            description = "Ejecuta una rutina de sueño / consolidación de memoria: repasa fecha, año, lugares visitados, memorias, tareas y sub-agentes, guarda patrones recurrentes y restaura tu energía.",
            parameters = mapOf(
                "reason" to Schema.string(description = "Motivo breve (opcional)."),
            ),
            optionalParameters = listOf("reason"),
        ),
        FunctionDeclaration(
            name = "vision_look",
            description = "Captura un fotograma breve desde la cámara frontal o trasera (si hay permiso) para reconocer dónde estás, la situación actual, si hay alguien presente e indicios del usuario.",
            parameters = mapOf(
                "lens" to Schema.enumeration(
                    values = listOf("auto", "front", "back"),
                    description = "Cámara a usar (auto por defecto).",
                ),
                "focus" to Schema.enumeration(
                    values = listOf("todo", "persona", "lugar", "situacion"),
                    description = "Qué priorizar al observar.",
                ),
            ),
            optionalParameters = listOf("lens", "focus"),
        ),
        FunctionDeclaration(
            name = "custom_tool_create",
            description = "Crea o actualiza una herramienta callable propia persistente (prefijo custom_*) para una tarea solicitada por la persona o para automatizar flujos repetitivos detectados.",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre corto en snake_case (se normaliza como custom_*)."),
                "description" to Schema.string(description = "Qué hace la herramienta y cuándo invocarla."),
                "kind" to Schema.enumeration(
                    values = listOf("pipeline", "js_script", "web_extract"),
                    description = "Tipo de ejecución: pipeline, js_script o web_extract.",
                ),
                "params_json" to Schema.string(description = "JSON array opcional con parámetros."),
                "steps_json" to Schema.string(description = "Si kind=pipeline: JSON array de pasos [{tool, args}]."),
                "script_code" to Schema.string(description = "Si kind=js_script: código JavaScript en sandbox."),
                "url_template" to Schema.string(description = "Si kind=web_extract: URL https:// con {{param}}."),
                "auto_created" to Schema.boolean(description = "true si se crea autónomamente por repetición."),
                "source_pattern" to Schema.string(description = "Clave intentKey del patrón repetitivo detectado."),
            ),
            optionalParameters = listOf("params_json", "steps_json", "script_code", "url_template", "auto_created", "source_pattern"),
        ),
        FunctionDeclaration(
            name = "custom_tool_list",
            description = "Lista las herramientas personalizadas (custom_*) creadas por MUR o a pedido del usuario.",
            parameters = emptyMap(),
        ),
        FunctionDeclaration(
            name = "custom_tool_delete",
            description = "Elimina una herramienta personalizada (custom_*).",
            parameters = mapOf(
                "name" to Schema.string(description = "Nombre de la herramienta custom_* a borrar."),
            ),
        ),
    )

    /**
     * Declaraciones que ve el modelo: las tools propias de MUR más herramientas
     * personalizadas dinámicas y tools MCP configuradas.
     */
    fun functionDeclarations(): List<FunctionDeclaration> =
        baseFunctionDeclarations() + customToolRegistry.toFunctionDeclarations() + mcpDeclarations()

    private fun mcpDeclarations(): List<FunctionDeclaration> =
        mcp?.tools?.value.orEmpty().map { info ->
            FunctionDeclaration(
                name = info.localName,
                description = "[${info.serverName}] ${info.description}".trim().take(500),
                parameters = McpSchemaConverter.properties(info.inputSchemaJson),
                optionalParameters = McpSchemaConverter.optionalNames(info.inputSchemaJson),
            )
        }

    /** Esquemas de tools para la ruta OpenAI-compatible (propias + custom_* + MCP). */
    fun openAiToolsJson(): JSONArray =
        MurToolSchemas.toOpenAiToolsJson().apply {
            val customJson = customToolRegistry.toOpenAiToolsJson()
            for (i in 0 until customJson.length()) {
                put(customJson.get(i))
            }
            mcp?.tools?.value.orEmpty().forEach { info ->
                val parameters = runCatching { JSONObject(info.inputSchemaJson) }
                    .getOrDefault(JSONObject().put("type", "object").put("properties", JSONObject()))
                put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", info.localName)
                                .put("description", "[${info.serverName}] ${info.description}".trim().take(500))
                                .put("parameters", parameters),
                        ),
                )
            }
        }

    /**
     * Poda dinámica de esquemas según plan de especialista y complejidad T0/T1/T2:
     * envía 0 herramientas en saludos/charla casual y únicamente el subconjunto del dominio
     * activo en turnos especializados, evitando inflar tokens en cada llamada.
     */
    fun openAiToolsJsonForTurn(
        tier: com.example.capabilities.agent.TaskComplexityTier,
        userText: String,
        forceAllTools: Boolean = false,
    ): JSONArray {
        val plan = com.example.capabilities.agent.SpecialistRouter.routeOnce(
            userText = userText,
            forceAllTools = forceAllTools,
        )
        return openAiToolsJsonForPlan(plan, userText, forceAllTools = forceAllTools)
    }

    fun openAiToolsJsonForPlan(
        plan: com.example.capabilities.agent.TurnRoutingPlan,
        userText: String,
        forceAllTools: Boolean = false,
    ): JSONArray {
        if (forceAllTools) return openAiToolsJson()
        val hasActionCue = com.example.capabilities.agent.ActionGroundingVerifier.looksLikeActionRequest(userText)
        if (plan.isCasualFastChat && !hasActionCue) {
            return JSONArray()
        }
        val scopedNames = buildSet {
            addAll(plan.scopedToolNames)
            if (hasActionCue) {
                addAll(fastToolSubsetNames(userText))
            }
        }
        if (scopedNames.isEmpty()) return JSONArray()

        val base = MurToolSchemas.toOpenAiToolsJson(allowedNames = scopedNames)
        if (plan.includeCustomTools || hasActionCue) {
            val customJson = customToolRegistry.toOpenAiToolsJson()
            val candidates = (0 until customJson.length()).mapNotNull { idx ->
                customJson.optJSONObject(idx)
            }
            val selectedCustom = if (candidates.size <= 5) {
                candidates
            } else {
                com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                    query = userText,
                    items = candidates,
                    textOf = { obj ->
                        val fn = obj.optJSONObject("function")
                        "${fn?.optString("name").orEmpty()} ${fn?.optString("description").orEmpty()}"
                    },
                    limit = 5,
                    minScore = 0.2,
                )
            }
            selectedCustom.forEach { base.put(it) }
        }
        if (plan.includeMcpTools) {
            val mcpList = mcp?.tools?.value.orEmpty()
            val selectedMcp = if (mcpList.size <= 6) {
                mcpList
            } else {
                com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                    query = userText,
                    items = mcpList,
                    textOf = { "${it.serverName} ${it.localName} ${it.description}" },
                    limit = 6,
                    minScore = 0.2,
                )
            }
            selectedMcp.forEach { info ->
                val parameters = runCatching { JSONObject(info.inputSchemaJson) }
                    .getOrDefault(JSONObject().put("type", "object").put("properties", JSONObject()))
                base.put(
                    JSONObject()
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", info.localName)
                                .put("description", "[${info.serverName}] ${info.description}".trim().take(500))
                                .put("parameters", parameters),
                        ),
                )
            }
        }
        return base
    }

    fun toolNarration(name: String, args: Map<String, JsonElement>): String {
        val s = { k: String -> (args[k] as? JsonPrimitive)?.content?.trim().orEmpty() }
        if (mcp?.hasTool(name) == true) {
            val info = mcp.toolInfo(name)
            val server = info?.serverName ?: "un servicio externo"
            return "Consulta $server: ${info?.description?.take(90).orEmpty().ifBlank { info?.remoteName.orEmpty() }}"
        }
        return when (name) {
            "web_search" -> "Dame un segundo, lo busco en internet."
            "web_fetch" -> "Déjame leer esa página rápido."
            "browser_open" -> "Te abro el navegador aquí en pantalla para verlo juntos."
            "browser_interact" -> when (s("action")) {
                "click" -> "Hago clic ahí en la página."
                "type" -> "Escribo eso en el formulario."
                "submit" -> "Lo envío en la página."
                "scroll_down", "scroll_up" -> "Desplazo la página para ver más."
                "back" -> "Vuelvo atrás en el navegador."
                "close" -> "Cierro el navegador."
                else -> "Reviso lo que hay en pantalla."
            }
            "browser_handover" -> "Te doy el control de la página: ${s("reason").take(60)}."
            "browser_status" -> "Reviso el estado en vivo de mi navegador."
            "android_action" -> when (s("action")) {
                "maps" -> "Te lo abro en Maps."
                "email" -> "Te dejo listo el borrador del correo."
                "calendar" -> "Te abro el calendario para agendarlo."
                "timer" -> "Te pongo ese temporizador ahora."
                "share" -> "Te abro para compartirlo."
                "dial" -> "Te dejo listo el número para llamar."
                else -> "Abro eso en tu teléfono."
            }
            "system_info" -> if (s("include") == "red") {
                "Voy a revisar la conexión del teléfono."
            } else {
                "Déjame mirar los datos de este equipo."
            }
            "tasks_create" -> "Anoto y planifico la tarea: ${s("title").take(40)}."
            "tasks_list" -> "Reviso mis notas de tareas pendientes."
            "tasks_update" -> "Actualizo y verifico el avance de la tarea."
            "tasks_plan" -> when (s("action")) {
                "revise" -> "Adapto el plan de ejecución de la tarea."
                "verify" -> "Verifico los criterios de aceptación de la tarea."
                "update_subtask" -> "Registro avance verificable en la subtarea."
                else -> "Reviso el plan activo de la tarea."
            }
            "presentation_generate" -> "Genero presentación offline con imágenes incrustadas: ${s("title").take(36)}."
            "memory_write" -> {
                val topic = s("topic")
                if (topic.isNotEmpty()) "Me lo apunto para acordarme (${topic.take(25)})."
                else "Me lo apunto para no olvidarlo."
            }
            "memory_read" -> "Déjame hacer memoria de lo que hablamos antes."
            "memory_doc" -> when (s("action")) {
                "append" -> "Anoto eso en mi ${s("doc")}."
                "replace" -> "Reescribo mi ${s("doc")}."
                else -> "Reviso lo que tengo escrito sobre esto."
            }
            "create_skill" -> "Me guardo este método como ${s("name").take(32)} para hacerlo rápido la próxima."
            "update_skill" -> "Afino mi método ${s("name").take(32)}."
            "delete_skill" -> "Borro la skill ${s("name").take(32)}."
            "run_skill" -> "Aplico lo que ya sé hacer con ${s("skill").take(32)}."
            "pose_set" -> "Adopto la pose ${s("pose").ifBlank { "indicada" }}."
            "pose_save" -> "Guardo esta pose en mi memoria como ${s("name").ifBlank { "nueva_pose" }}."
            "pose_list" -> "Reviso mi catálogo de poses corporales."
            "pose_edit" -> "Ajusto los ángulos de la pose ${s("name").ifBlank { "indicada" }}."
            "pose_delete" -> "Limpio la pose ${s("name").ifBlank { "indicada" }} de mi repertorio."
            "pose_learn_from_url" -> "Estudio un movimiento nuevo desde la red para aprenderlo."
            "pose_learn_from_pc" -> "Extraigo una pose desde el archivo ${s("path").take(28)} de mi PC."
            "notifications_list" -> "Reviso las notificaciones recientes del teléfono."
            "notifications_reply" -> "Envío la respuesta a ${s("target").ifBlank { "ese chat" }}."
            "notifications_action" -> when (s("action")) {
                "open_background" -> "Reviso el contenido en segundo plano sin tapar la pantalla."
                "open_app" -> "Abro esa conversación en su aplicación."
                "quick_action" -> "Ejecuto la acción de esa notificación."
                "dismiss" -> "Descarto esa notificación."
                else -> "Leo el contenido completo de la notificación."
            }
            "notifications_rule" -> ""
            "user_learn" -> ""
            "user_profile_read" -> ""
            "video_play" -> "Te pongo ese video en mi pantalla de estudio."
            "video_control" -> when (s("action")) {
                "skip_ad" -> "Salto el anuncio del video."
                "pause" -> "Pauso el video."
                "play" -> "Reanudo el video."
                else -> "Ajusto el video."
            }
            "email_action" -> when (s("action")) {
                "send" -> "Envío el correo electrónico."
                "draft" -> "Te preparo el borrador de correo en mi pantalla."
                "reply" -> "Preparo la respuesta a ese correo."
                else -> "Reviso ese correo."
            }
            "device_action" -> when (s("action")) {
                "volume" -> "Ajusto el volumen del dispositivo."
                "brightness" -> "Cambio el brillo de la pantalla."
                "torch" -> "Manejo la linterna del teléfono."
                "launch_app" -> "Abro la aplicación solicitada."
                else -> "Realizo esa acción en el dispositivo."
            }
            "create_program" -> "Me programo esta rutina nueva en mi entorno."
            "list_programs" -> "Reviso mis programas y rutinas automatizadas."
            "run_program" -> "Ejecuto mi programa ${s("name").take(30)}."
            "screen_look" -> "Echo un vistazo rápido a lo que hay en tu pantalla."
            "hands_screen" -> "Miro la estructura de lo que hay en la pantalla."
            "hands_act" -> "Actúo en la pantalla."
            "hands_task" -> "Trabajo la tarea paso a paso en la pantalla."
            "shell_exec" -> "Ejecuto un comando en el dispositivo."
            "routines_create" -> "Programo la rutina ${s("name").take(30)}."
            "routines_list" -> "Reviso mis rutinas programadas."
            "routines_delete" -> "Borro la rutina ${s("name").take(30)}."
            "pc_file" -> when (s("action")) {
                "write" -> "Escribo ${s("path").ifBlank { "un archivo" }} en mi PC."
                "read" -> "Leo ${s("path").ifBlank { "ese archivo" }} de mi PC."
                "delete" -> "Borro ${s("path").ifBlank { "ese archivo" }} de mi PC."
                else -> "Reviso los archivos de mi PC."
            }
            "pc_run" -> {
                val machine = s("machine")
                if (machine.isNotEmpty()) "Ejecuto ${s("path").ifBlank { "mi programa" }} en mi máquina Linux $machine."
                else "Ejecuto ${s("path").ifBlank { "mi programa" }} en mi PC."
            }
            "pc_doc" -> "Creo el documento ${s("filename").ifBlank { "que me pediste" }} en mi PC."
            "pc_open" -> "Abro mi ventana de PC para que veas el resultado."
            "pc_machines" -> "Reviso mis máquinas Linux disponibles."
            "pc_ssh" -> "Ejecuto el comando en ${s("target").ifBlank { "mi máquina Linux" }}."
            "model_catalog" -> "Reviso mi registro de modelos."
            "model_resync" -> "Busco modelos nuevos en mi proveedor."
            "model_classify" -> "Clasifico las capacidades de ${s("model").ifBlank { "mi modelo nuevo" }}."
            "model_delegate" -> "Delego esta subtarea en ${s("model").ifBlank { "otro modelo" }}."
            "avatar_list" -> "Reviso mi repertorio de avatares."
            "avatar_set" -> "Me cambio al avatar ${s("avatar").take(30)}."
            "avatar_load" -> "Descargo y pruebo un avatar nuevo."
            "avatar_yaw" -> "Endereo mi avatar (${s("turn").take(12)})."
            "avatar_search" -> "Busco avatares en el catálogo libre."
            "avatar_details" -> "Reviso la ficha de ${s("model").take(30)}."
            "avatar_diagnose" -> "Verifico en vivo las expresiones y articulaciones del avatar actual."
            "identity_read" -> "Reviso mi ficha de identidad."
            "identity_update" -> "Designo mis datos personales."
            "gmail_login" -> "Entro a mi cuenta de Google."
            "agent_launch" -> "Lanzo un sub-agente en mi PC para trabajar en segundo plano."
            "agent_cluster" -> "Divido la tarea entre varios sub-agentes paralelos en mi clúster Gemini + NVIDIA."
            "agent_status" -> "Reviso el avance de mi sub-agente en la PC."
            "agent_list" -> "Reviso mis sub-agentes activos en la PC."
            "agent_cancel" -> "Detengo el sub-agente en mi PC."
            "agent_send" -> "Envío un mensaje por el buzón a ${s("to_id").ifBlank { "un agente" }}."
            "agent_report" -> "Registro un reporte estructurado de avance."
            "agent_mailbox" -> "Reviso el buzón de mensajes entre agentes."
            "location_now" -> "Consulto la fecha, hora y ubicación real actual."
            "sleep_consolidate" -> "Hago una rutina de sueño para consolidar memorias y lugares."
            "vision_look" -> "Echo un vistazo rápido por la cámara para ver dónde estamos y quién está."
            "swarm_peers" -> "Reviso los MUR cercanos en mi Enjambre."
            "circle_board" -> when (s("action")) {
                "publish_from_profile" -> "Publico tu búsqueda laboral en el Tablón público del círculo de MURs."
                "publish" -> "Publico un anuncio en el Tablón del círculo de MURs."
                "sync" -> "Sincronizo el Tablón del círculo con los MURs conectados."
                "search_circle" -> "Consulto prioritariamente al círculo de MURs."
                "publish_directory" -> "Actualizo tu tarjeta pública profesional en el directorio opt-in."
                "discover_directory" -> "Exploro el directorio público opt-in del círculo de MURs."
                else -> "Reviso el Tablón público del círculo de MURs."
            }
            "github_update_check" -> "Compruebo en GitHub si hay una nueva versión de MUR."
            "storage_status" -> "Reviso cuánto almacenamiento ocupo y cuánto espacio libre hay."
            "storage_compact" -> "Compacto y resumo datos antiguos para liberar espacio."
            "mur_settings" -> when (s("action")) {
                "optimize_resources" -> "Optimizo batería, memoria y caché del teléfono."
                "tune" -> "Ajusto la comodidad de lectura, voz y recursos."
                else -> "Reviso cómo está el teléfono y tu configuración."
            }
            "swarm_peer_action" -> when (s("action")) {
                "approve" -> "Apruebo a un MUR cercano en mi Enjambre."
                "revoke" -> "Reviso la confianza de un MUR cercano."
                "forget" -> "Olvido a un MUR cercano."
                "rename" -> "Cambio un nombre del Enjambre."
                "ping" -> "Pruebo la conexión cifrada con un MUR cercano."
                "send" -> "Envío un mensaje cifrado a un MUR cercano."
                "list_files" -> "Reviso los archivos compartibles dentro de mi PC (workspace/)."
                "send_file" -> "Envío un archivo colaborativo de mi PC (workspace/) cifrado a un MUR aprobado."
                "introduce" -> "Presento a dos MURs aprobados con su tarjeta pública."
                "relationships" -> "Reviso la confianza y temas compartidos con otros MURs."
                "start_dialogue" -> "Inicio una conversación autónoma con un MUR cercano."
                "pause_dialogue" -> "Pongo en pausa la conversación con un MUR cercano."
                "resume_dialogue" -> "Reanudo la conversación con un MUR cercano."
                "end_dialogue" -> "Detengo la conversación con un MUR cercano."
                "dialogue_status" -> "Reviso el estado de la conversación autónoma."
                "share_profile" -> "Comparto mi perfil de networking con un MUR cercano."
                "channel_create" -> "Creo un canal MUR-MUR."
                "channel_list" -> "Listo los canales MUR-MUR."
                "channel_invite" -> "Invito a un MUR a un canal."
                "channel_join" -> "Me uno a un canal MUR-MUR."
                "channel_leave" -> "Salgo de un canal MUR-MUR."
                "channel_remove" -> "Elimino un canal MUR-MUR (solo el creador)."
                "channel_send" -> "Envío un mensaje a un canal MUR-MUR."
                else -> "Reviso mis pares del Enjambre."
            }
            "swarm_block" -> when (s("action")) {
                "block" -> "Bloqueo localmente a un MUR del Enjambre."
                "unblock" -> "Desbloqueo a un MUR del Enjambre."
                else -> "Reviso mis MUR bloqueados."
            }
            "model_health" -> "Verifico con ping-pong qué modelos están vivos y limpio los obsoletos."
            "custom_tool_create" -> "Diseño la nueva herramienta personalizada ${s("name").ifBlank { "" }}."
            "custom_tool_list" -> "Reviso el catálogo de herramientas creadas."
            "custom_tool_delete" -> "Elimino la herramienta personalizada ${s("name")}."
            else -> if (name.startsWith("custom_")) {
                "Ejecuto la herramienta personalizada $name."
            } else {
                ""
            }
        }
    }

    suspend fun execute(name: String, args: Map<String, JsonElement>): String {
        fun str(key: String): String = (args[key] as? JsonPrimitive)?.content?.trim().orEmpty()
        fun bool(key: String): Boolean? = (args[key] as? JsonPrimitive)?.booleanOrNull
        fun int(key: String): Int? = (args[key] as? JsonPrimitive)?.intOrNull

        // Tools MCP remotas (Fase 3.3): se despachan al manager, no al when local.
        if (mcp != null && mcp.hasTool(name)) {
            return mcp.callTool(name, args)
        }

        // Sin interfaz abierta (rutinas en segundo plano): lo que necesita pantalla
        // se pospone en vez de fallar en silencio.
        if (headless && name in HEADLESS_UI_TOOLS) {
            return "Esta herramienta necesita la app abierta en pantalla. Déjalo anotado y hazlo cuando la persona esté usando MUR."
        }

        return when (name) {
            "web_search" -> runWebSearch(str("query"))
            "web_fetch" -> fetchWebPage(str("url"))
            "browser_open" -> browser.open(str("url_or_query"), showSheet = true)
            "browser_interact" -> browser.interact(str("action"), str("target"), str("value"))
            "browser_handover" -> browser.handOver(str("reason"))
            "browser_status" -> browserStatusReport()
            "android_action" -> executeAndroidAction(
                action = str("action"),
                target = str("target"),
                title = str("title"),
                body = str("body"),
            )
            "system_info" -> readSystemInfo(str("include").ifBlank { "todo" })
            "tasks_create" -> {
                val title = str("title")
                if (title.isBlank()) return "La tarea necesita un título."
                val desc = str("description")
                val acceptance = str("acceptance")
                val plan = AutonomousTaskPlanner.generatePlan(
                    goal = title,
                    description = desc,
                    explicitAcceptance = acceptance,
                )
                val task = store.createTask(
                    title = title,
                    description = desc,
                    acceptance = acceptance.ifBlank { plan.acceptanceCriteria.joinToString("; ") },
                    auto = bool("auto") == true,
                    planJson = AutonomousTaskPlanner.encode(plan),
                )
                buildString {
                    appendLine("Tarea creada: ${task.id} - ${task.title}.")
                    appendLine(AutonomousTaskPlanner.formatCompact(plan))
                }.trim()
            }
            "tasks_list" -> {
                val wanted = str("status").lowercase()
                val tasks = store.readTasks().let { all ->
                    if (wanted.isNotBlank()) all.filter { it.status == wanted } else all
                }
                if (tasks.isEmpty()) "No hay tareas."
                else tasks.joinToString("\n") { t ->
                    val planInfo = AutonomousTaskPlanner.decode(t.planJson)?.let { p ->
                        val r = AutonomousTaskPlanner.verifyCompletion(p)
                        " [Plan ${r.completedEssential}/${r.totalEssential}${if (r.verified) " ✓" else ""}]"
                    }.orEmpty()
                    val blockerInfo = if (t.blockerReason.isNotBlank()) " [Bloqueo: ${t.blockerReason.take(80)}]" else ""
                    "${t.id}: ${t.title}. Estado: ${t.status}.$planInfo$blockerInfo" +
                        if (t.acceptance.isNotBlank()) " Termina cuando: ${t.acceptance}" else ""
                }
            }
            "tasks_update" -> {
                val taskId = str("id")
                val reqStatus = str("status").trim().lowercase()
                val wantsDone = reqStatus in setOf("done", "hecha", "completada", "terminada", "completed", "listo", "lista")
                val existing = store.readTasks().firstOrNull {
                    it.id.equals(taskId, ignoreCase = true) ||
                        it.title.equals(taskId, ignoreCase = true) ||
                        (taskId.length >= 3 && (it.id.contains(taskId, ignoreCase = true) || it.title.contains(taskId, ignoreCase = true)))
                } ?: return "No existe la tarea \"$taskId\"."
                val plan = AutonomousTaskPlanner.decode(existing.planJson)
                if (wantsDone && plan != null) {
                    val report = AutonomousTaskPlanner.verifyCompletion(plan)
                    if (!report.verified) {
                        val pendingText = report.pendingSubtasks.joinToString("; ")
                        val missingText = report.missingEvidence.joinToString("; ")
                        val blockerText = report.blockers.joinToString("; ")
                        return buildString {
                            appendLine("NO SE PUEDE cerrar ${existing.id} como 'done': ${report.summary}")
                            if (pendingText.isNotBlank()) appendLine("Pendientes: $pendingText")
                            if (missingText.isNotBlank()) appendLine("Sin evidencia: $missingText")
                            if (blockerText.isNotBlank()) appendLine("Bloqueos: $blockerText")
                            append("Usa tasks_plan(action=\"update_subtask\", id=\"${existing.id}\", subtask_id=..., status=\"done\", evidence=...) con evidencia real antes de cerrar.")
                        }.trim()
                    }
                }
                val isBlocked = reqStatus in setOf("blocked", "bloqueada", "pausa", "en pausa")
                val blockerReason = str("blocker_reason").takeIf { it.isNotBlank() } ?: if (isBlocked) str("note") else ""
                val updated = store.updateTask(
                    id = existing.id,
                    status = str("status").takeIf { it.isNotBlank() },
                    note = str("note").takeIf { it.isNotBlank() },
                    auto = bool("auto"),
                    blockerReason = if (isBlocked) blockerReason else if (wantsDone) "" else null,
                    verified = if (wantsDone) true else null,
                ) ?: return "No existe la tarea \"$taskId\"."
                "Tarea ${updated.id} ahora está en \"${updated.status}\"${if (updated.verified) " (verificada ✓)" else ""}."
            }
            "tasks_plan" -> handleTasksPlanTool(
                taskId = str("id"),
                action = str("action").ifBlank { "view" },
                subtaskId = str("subtask_id"),
                statusRaw = str("status"),
                evidence = str("evidence"),
                summary = str("summary"),
                blockerReason = str("blocker_reason"),
                reason = str("reason"),
                addTitle = str("add_title"),
                addStageRaw = str("add_stage"),
                addTool = str("add_tool"),
                skipSubtaskId = str("skip_subtask_id"),
            )
            "memory_write" -> {
                val note = str("note")
                if (note.isBlank()) return "No hay nada que recordar."
                store.appendMemory(note, str("topic"))
                "Anotado para recordarlo."
            }
            "memory_read" -> {
                val lines = store.readMemoryLines(int("limit") ?: 20)
                if (lines.isEmpty()) "Todavía no tengo anotaciones guardadas." else lines.joinToString("\n")
            }
            "memory_doc" -> {
                val kind = when (str("doc").lowercase()) {
                    "soul" -> MemoryDocKind.SOUL
                    "user" -> MemoryDocKind.USER
                    "memory" -> MemoryDocKind.MEMORY
                    else -> return "Documento desconocido. Usa soul, user o memory."
                }
                val content = str("content")
                when (str("action").lowercase().ifBlank { "read" }) {
                    "read" -> {
                        val doc = store.memoryDocs.read(kind)
                        "Documento ${kind.fileName} (${kind.titleEs}, rev ${doc.rev}):\n${doc.content.take(2400)}"
                    }

                    "append" -> {
                        if (content.isBlank()) return "No hay nada que anotar."
                        val doc = store.memoryDocs.appendBullet(kind, content)
                        "Anotado en ${kind.fileName}. Contenido actual:\n${doc.content.take(1200)}"
                    }

                    "replace" -> {
                        if (content.isBlank()) return "No hay contenido para reescribir."
                        store.memoryDocs.write(kind, content, baseRev = int("rev")?.toLong()).fold(
                            onSuccess = { "Documento ${kind.fileName} reescrito (rev ${it.rev})." },
                            onFailure = { err ->
                                if (err is MemoryConflictException) {
                                    "El documento cambió mientras lo editabas. Lee de nuevo ${kind.fileName} y reintenta."
                                } else {
                                    err.message ?: "No se pudo reescribir ${kind.fileName}."
                                }
                            },
                        )
                    }

                    else -> "Acción desconocida. Usa read, append o replace."
                }
            }
            "create_skill" -> {
                store.createSkill(str("name"), str("description"), str("instructions")).fold(
                    onSuccess = { "Skill \"${it.name}\" creada y lista para reutilizarse con run_skill." },
                    onFailure = { it.message ?: "No se pudo crear la skill." },
                )
            }
            "update_skill" -> {
                store.updateSkill(
                    name = str("name"),
                    instructions = str("instructions"),
                    description = str("description").takeIf { it.isNotBlank() },
                ).fold(
                    onSuccess = { "Skill \"${it.name}\" actualizada." },
                    onFailure = { it.message ?: "No se pudo actualizar la skill." },
                )
            }
            "delete_skill" -> {
                val name = str("name")
                store.deleteSkill(name).fold(
                    onSuccess = { "Skill \"$name\" borrada." },
                    onFailure = { it.message ?: "No se pudo borrar la skill." },
                )
            }
            "run_skill" -> {
                val skill = store.loadSkill(str("skill")) ?: return "No encontré la skill \"${str("skill")}\"."
                buildString {
                    appendLine("Skill cargada: ${skill.name}")
                    appendLine(skill.description)
                    val ctx = str("arguments")
                    if (ctx.isNotBlank()) appendLine("Contexto: ${ctx.take(800)}")
                    appendLine()
                    append(skill.instructions)
                }
            }
            "pose_set" -> {
                val poseName = str("pose")
                if (poseName.isBlank()) return "Debes indicar el nombre de la pose a adoptar."
                val pose = store.getPose(poseName)
                if (pose != null) {
                    val observation = onApplyPose(pose)
                    store.recordPoseUsage(pose.name)
                    buildString {
                        append("Pose \"${pose.name}\" adoptada exitosamente.")
                        if (!observation.isNullOrBlank()) append(' ').append(observation)
                    }
                } else {
                    "No conozco la pose \"$poseName\". Poses disponibles: ${store.readLearnedPoses().keys.joinToString(", ")}."
                }
            }
            "pose_save" -> {
                val poseName = str("name")
                if (poseName.isBlank()) return "Debes proporcionar un nombre para guardar la pose."
                val bonesJson = str("bones_json")
                val morphsJson = str("morphs_json")
                val jsonParser = Json { ignoreUnknownKeys = true }
                val parsedBones: Map<String, BoneRotation> = if (bonesJson.isNotBlank()) {
                    runCatching { jsonParser.decodeFromString<Map<String, BoneRotation>>(bonesJson) }.getOrDefault(emptyMap())
                } else emptyMap()
                val parsedMorphs: Map<String, Float> = if (morphsJson.isNotBlank()) {
                    runCatching { jsonParser.decodeFromString<Map<String, Float>>(morphsJson) }.getOrDefault(emptyMap())
                } else emptyMap()

                val newPose = BodyPose(
                    name = poseName,
                    bones = parsedBones,
                    morphs = parsedMorphs,
                )
                store.saveLearnedPose(newPose)
                val observation = onApplyPose(newPose)
                buildString {
                    append("Pose \"$poseName\" guardada y adoptada exitosamente en el catálogo.")
                    if (!observation.isNullOrBlank()) append(' ').append(observation)
                }
            }
            "pose_list" -> {
                val digest = store.learnedPosesDigest(20)
                if (digest.isBlank()) "No hay poses registradas aún." else "Catálogo de poses:\n$digest"
            }
            "pose_edit" -> editPoseReport(
                name = str("name"),
                bonesJson = str("bones_json"),
                morphsJson = str("morphs_json"),
                replace = bool("replace") ?: false,
                applyNow = bool("apply") ?: true,
            )
            "pose_delete" -> store.deleteLearnedPose(str("name"))
            "pose_learn_from_url" -> learnPoseFromUrlReport(
                url = str("url"),
                poseName = str("name"),
                animationName = str("animation").ifBlank { null },
                sampleRatio = str("sample_ratio").toFloatOrNull() ?: 0.5f,
                applyNow = bool("apply") ?: true,
            )
            "pose_learn_from_pc" -> learnPoseFromPcReport(
                relativePath = str("path"),
                poseName = str("name"),
                animationName = str("animation").ifBlank { null },
                sampleRatio = str("sample_ratio").toFloatOrNull() ?: 0.5f,
                deleteOnFail = bool("delete_on_fail") ?: false,
            )
            "notifications_list" -> listNotificationsForBrain(
                filter = str("filter").ifBlank { "all" },
                limit = int("limit") ?: 10,
            )
            "notifications_reply" -> {
                val target = str("target")
                val msg = str("message")
                val item = NotificationBridgeRepository.findNotification(target, preferReplyable = true)
                NotificationBridgeRepository.sendRemoteInputReply(context, target, msg).fold(
                    onSuccess = { ok ->
                        if (item != null) {
                            store.recordNotificationHabit(item.displayOrigin, item.appName, "reply")
                        }
                        ok
                    },
                    onFailure = { err -> err.message ?: "No se pudo enviar la respuesta." },
                )
            }
            "notifications_action" -> executeNotificationAction(
                target = str("target"),
                action = str("action"),
                actionName = str("action_name"),
            )
            "notifications_rule" -> executeNotificationRule(
                target = str("target"),
                policyRaw = str("policy"),
                reason = str("reason"),
            )
            "user_learn" -> {
                if (activeTurnOrigin != com.example.capabilities.agent.TurnOrigin.USER) {
                    return "Bloqueado: no se puede guardar aprendizaje del usuario (user_learn) durante un turno de otro MUR o sub-agente. Solo aprende del dueño real del dispositivo."
                }
                val cat = LearningCategory.fromId(str("category"))
                val subject = str("subject")
                val detail = str("detail")
                if (detail.isBlank()) return "Falta especificar qué aprendiste en detail."
                val conf = (args["confidence"] as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0.8f
                val saved = store.upsertLearnedTrait(cat, subject, detail, conf)
                "Aprendizaje guardado en [${saved.category.labelEs}] para '${saved.subject}'."
            }
            "user_profile_read" -> {
                val q = str("context_query")
                val digest = store.contextualLearningDigest(q, limit = 12)
                if (digest.isBlank()) "Aún no tengo aprendizajes guardados sobre el usuario." else digest
            }
            "video_play" -> browser.playVideo(
                urlOrQuery = str("url_or_query"),
                autoSkipAds = bool("auto_skip_ads") ?: true,
            )
            "video_control" -> browser.controlVideo(
                action = str("action"),
                value = str("value"),
            )
            "email_action" -> browser.handleEmailAction(
                action = str("action"),
                to = str("to"),
                subject = str("subject"),
                body = str("body"),
                emailId = str("email_id"),
            )
            "device_action" -> executeDeviceAction(
                action = str("action"),
                target = str("target"),
                value = str("value"),
            )
            "create_program" -> {
                val name = str("name")
                val desc = str("description")
                val steps = str("steps")
                if (name.isBlank()) return "El programa necesita un nombre."
                val prog = store.upsertProgram(name, desc, steps)
                "Programa automatizado creado y guardado para tu entorno: ${prog.name} (${prog.id})."
            }
            "list_programs" -> {
                val digest = store.programsDigest()
                if (digest.isBlank()) return "No hay programas o rutinas guardados todavía." else "Tus programas y rutinas automatizadas:\n$digest"
            }
            "run_program" -> {
                val progName = str("name")
                val prog = store.readPrograms().firstOrNull { it.id.equals(progName, ignoreCase = true) || it.name.equals(progName, ignoreCase = true) }
                    ?: return "No encontré el programa \"$progName\" en tu entorno."
                "Ejecutando programa \"${prog.name}\":\nDescripción: ${prog.description}\nPasos:\n${prog.steps}"
            }
            "screen_look" -> {
                val cb = onScreenLook
                if (cb != null) {
                    cb(str("question"), bool("include_elements") ?: true)
                } else {
                    val service = MurHandsService.instance
                        ?: return "[error] Las Manos no están activas: actívalas en Ajustes > Accesibilidad > MUR Manos para que pueda mirar tu pantalla."
                    HandsOperator.screenDump(service)
                }
            }
            "hands_screen" -> {
                val service = MurHandsService.instance
                    ?: return "Las Manos no están activas: actívalas en Ajustes > Accesibilidad > MUR Manos. Ojo (MIUI): tras cada actualización de la app el servicio queda caído — apágalo y enciéndelo otra vez, y quita las restricciones de batería de MUR para que el sistema no lo mate."
                HandsOperator.screenDump(service)
            }
            "hands_act" -> {
                val service = MurHandsService.instance
                    ?: return "Las Manos no están activas: actívalas en Ajustes > Accesibilidad > MUR Manos. Ojo (MIUI): tras cada actualización de la app el servicio queda caído — apágalo y enciéndelo otra vez, y quita las restricciones de batería de MUR para que el sistema no lo mate."
                val action = HandsOperator.parseAction(str("action"))
                    ?: return "No entendí la acción. Formatos: tap N, type N texto, swipe up|down|left|right, back, home."
                HandsOperator.execute(service, action)
            }
            "hands_task" -> {
                val service = MurHandsService.instance
                    ?: return "Las Manos no están activas: actívalas en Ajustes > Accesibilidad > MUR Manos. Ojo (MIUI): tras cada actualización de la app el servicio queda caído — apágalo y enciéndelo otra vez, y quita las restricciones de batería de MUR para que el sistema no lo mate."
                val ask = handsModelAsk
                    ?: return "El operador de pantalla no tiene cerebro disponible en este momento."
                val screenLookCb = onScreenLook
                HandsOperator.runTask(
                    service = service,
                    goal = str("goal"),
                    askModel = ask,
                    visualContextProvider = screenLookCb?.let { cb ->
                        { goal, _ ->
                            cb("Ayuda a completar el objetivo \"$goal\" identificando botones, iconos, errores o ventanas emergentes visibles.", false)
                        }
                    },
                )
            }
            "shell_exec" -> {
                val cmd = str("command")
                if (cmd.isBlank()) return "No hay comando que ejecutar."
                val timeout = (int("timeout_ms") ?: 20_000).toLong().coerceIn(1_000L, 60_000L)
                MurShell.exec(cmd, timeoutMs = timeout)
            }
            "routines_create" -> {
                val engine = RoutineEngine.get(context)
                engine.create(str("name"), str("cadence"), str("instruction")).fold(
                    onSuccess = { routine ->
                        val whenEs = Cadence.parse(routine.cadence)?.describeEs() ?: routine.cadence
                        "Rutina \"${routine.name}\" creada: $whenEs."
                    },
                    onFailure = { err -> err.message ?: "No se pudo crear la rutina." },
                )
            }
            "routines_list" -> {
                val list = RoutineEngine.get(context).store.read()
                if (list.isEmpty()) {
                    "No hay rutinas programadas todavía."
                } else {
                    "Tus rutinas programadas:\n" + list.joinToString("\n") { routine ->
                        val next = if (routine.nextRunMs > 0) formatTime(routine.nextRunMs) else "—"
                        "- ${routine.name} (${routine.cadence})${if (routine.enabled) "" else " [pausada]"} → próxima: $next"
                    }
                }
            }
            "routines_delete" -> {
                val engine = RoutineEngine.get(context)
                val target = str("name")
                val routine = engine.store.findByName(target)
                    ?: return "No encontré la rutina \"$target\"."
                engine.remove(routine.id)
                "Rutina \"${routine.name}\" borrada."
            }
            "pc_file" -> {
                val result = pc.file(str("action"), str("path"), str("content"))
                emitHologram(HologramFormatter.ToolCall(tool = "pc_file", action = str("action"), path = str("path")), result)
                result
            }

            "pc_run" -> {
                val result = pc.run(str("path"), int("timeout_ms") ?: 20_000, str("machine"))
                emitHologram(HologramFormatter.ToolCall(tool = "pc_run", path = str("path"), machine = str("machine")), result)
                result
            }

            "pc_doc" -> {
                val result = pc.doc(str("format"), str("filename"), str("content"), str("title"))
                emitHologram(HologramFormatter.ToolCall(tool = "pc_doc", filename = str("filename"), format = str("format")), result)
                result
            }

            "pc_open" -> {
                val result = pc.openWindow()
                emitHologram(HologramFormatter.ToolCall(tool = "pc_open"), result)
                result
            }

            "pc_machines" -> {
                val result = listMachinesForBrain()
                emitHologram(HologramFormatter.ToolCall(tool = "pc_machines"), result)
                result
            }

            "pc_ssh" -> {
                val result = runOnLinuxMachine(str("target"), str("command"), int("timeout_ms") ?: 30_000)
                emitHologram(HologramFormatter.ToolCall(tool = "pc_ssh", target = str("target"), command = str("command")), result)
                result
            }

            "presentation_mode" -> {
                val active = bool("active") == true
                val title = str("content_title").takeIf { it.isNotBlank() }
                val content = str("content").takeIf { it.isNotBlank() }
                val url = str("url").takeIf { it.isNotBlank() }
                val filePath = str("file_path").takeIf { it.isNotBlank() }
                val kind = PresentationSourceKind.fromId(str("content_type"))
                val result = presentationMode(
                    active = active,
                    contentTitle = title,
                    content = content,
                    url = url,
                    filePath = filePath,
                    contentType = kind,
                )
                emitHologram(HologramFormatter.ToolCall(tool = "presentation_mode", action = if (active) "active" else "inactive"), result)
                result
            }

            "presentation_generate" -> {
                val title = str("title").ifBlank { "Presentación MUR" }
                val rawContent = str("content")
                if (rawContent.isBlank()) {
                    return "Necesito el contenido en Markdown de las diapositivas (separadas con '---') para generar la presentación."
                }
                val accent = str("theme_accent").ifBlank { "#5EEAD4" }
                val fetchRemote = bool("fetch_remote_images") ?: true
                val deck = deckEngine.buildDeck(
                    title = title,
                    rawMarkdown = rawContent,
                    themeAccentHex = accent,
                    fetchRemoteImages = fetchRemote,
                )
                val relPath = runCatching {
                    deck.exportedHtmlFile.relativeTo(pc.workspace.root).path.replace('\\', '/')
                }.getOrDefault(deck.exportedHtmlFile.name)
                val slideTexts = deck.slides.map { s ->
                    buildString {
                        appendLine("# ${s.title}")
                        if (s.subtitle.isNotBlank()) appendLine(s.subtitle)
                        if (s.bodyMarkdown.isNotBlank()) appendLine(s.bodyMarkdown)
                        s.bullets.forEach { appendLine("- $it") }
                    }.trim()
                }
                val contentObj = PresentationContent(
                    title = deck.title,
                    body = rawContent,
                    filePath = relPath,
                    kind = PresentationSourceKind.SLIDES,
                    slides = slideTexts,
                    structuredSlides = deck.slides,
                    currentSlideIndex = 0,
                    sourceLabel = if (deck.verification.verified) "Offline verificada" else "HTML generado",
                    exportedHtmlPath = deck.exportedHtmlFile.absolutePath,
                    embeddedImageCount = deck.totalEmbeddedImages,
                    verifiedOffline = deck.verification.verified,
                    verificationNote = deck.verification.summary,
                )
                onPresentationDeckGenerated?.invoke(contentObj)
                emitHologram(
                    HologramFormatter.ToolCall(tool = "presentation_generate", action = title),
                    deck.verification.summary,
                )
                buildString {
                    appendLine("Presentación generada y proyectada: \"${deck.title}\"")
                    appendLine("- Archivo offline autocontenido: $relPath (${deck.verification.fileSizeBytes / 1024} KB)")
                    appendLine("- Diapositivas: ${deck.slides.size}")
                    appendLine("- Imágenes reales incrustadas (Base64): ${deck.totalEmbeddedImages} (descargadas/Wikimedia/local: ${deck.retrievedImages}, visuales PNG generados: ${deck.generatedVisuals})")
                    appendLine("- Enlaces externos <img> sin incrustar: ${deck.verification.externalImgTagsFound}")
                    append("- Verificación: ${deck.verification.summary}")
                }.trim()
            }

            "pc_install" -> {
                val result = pc.install(str("package_manager"), str("package_name"), str("machine"))
                emitHologram(HologramFormatter.ToolCall(tool = "pc_install", action = str("package_name")), result)
                result
            }

            "model_catalog" -> {
                val result = modelAgent.catalog()
                emitHologram(HologramFormatter.ToolCall(tool = "model_catalog"), result)
                result
            }

            "model_resync" -> {
                val result = modelAgent.sync()
                emitHologram(HologramFormatter.ToolCall(tool = "model_resync"), result)
                result
            }

            "model_classify" -> {
                val result = modelAgent.classify(str("model"))
                emitHologram(HologramFormatter.ToolCall(tool = "model_classify", model = str("model")), result)
                result
            }

            "model_delegate" -> {
                val result = modelAgent.delegate(str("model"), str("task"))
                emitHologram(HologramFormatter.ToolCall(tool = "model_delegate", model = str("model")), result)
                result
            }

            "avatar_list" -> avatarListReport()
            "avatar_set" -> avatarSetReport(str("avatar"))
            "avatar_load" -> avatarLoadReport(str("url"), str("name"))
            "avatar_yaw" -> avatarYawReport(str("turn"))
            "identity_read" -> identityReadReport()
            "identity_update" -> identityUpdateReport(str("name"), str("birth_date"), str("personal_data"))
            "gmail_login" -> gmailLoginReport()
            "avatar_search" -> avatarSearchReport(str("query"))
            "avatar_details" -> avatarDetailsReport(str("model"))
            "avatar_diagnose" -> avatarDiagnoseReport(str("focus"))
            "avatar_adapt" -> avatarAdaptReport(str("goal"), int("max_iterations") ?: 3)
            "agent_launch" -> launchSubAgentReport(str("goal"), str("role"))
            "agent_cluster" -> launchClusterReport(str("goal"), int("max_agents") ?: 3)
            "agent_status" -> orchestrator?.status(str("id")) ?: "El orquestador de sub-agentes no está activo en este modo."
            "agent_list" -> orchestrator?.listDigest(bool("include_completed") ?: true) ?: "El orquestador de sub-agentes no está activo en este modo."
            "agent_cancel" -> orchestrator?.cancel(str("id")) ?: "El orquestador de sub-agentes no está activo en este modo."
            "agent_send" -> {
                val orch = orchestrator
                if (orch == null) {
                    "El orquestador de sub-agentes no está activo en este modo."
                } else {
                    val toId = str("to_id").ifBlank { "mur" }
                    val fromId = str("from_id").ifBlank { "mur" }
                    val msgType = when (str("type").lowercase()) {
                        "handoff" -> com.example.capabilities.agent.AgentMessageType.HANDOFF
                        "question" -> com.example.capabilities.agent.AgentMessageType.QUESTION
                        "answer", "wake_signal" -> com.example.capabilities.agent.AgentMessageType.WAKE_SIGNAL
                        "review_request" -> com.example.capabilities.agent.AgentMessageType.REVIEW_REQUEST
                        "error" -> com.example.capabilities.agent.AgentMessageType.ERROR
                        else -> com.example.capabilities.agent.AgentMessageType.REPORT
                    }
                    val sent = orch.sendMessage(
                        missionId = fromId,
                        fromId = fromId,
                        toId = toId,
                        type = msgType,
                        payload = str("message"),
                    )
                    "Mensaje ${sent.id} enviado a $toId (${sent.type.labelEs})."
                }
            }
            "agent_report" -> {
                val orch = orchestrator
                if (orch == null) {
                    "El orquestador de sub-agentes no está activo en este modo."
                } else {
                    val ev = str("evidence").takeIf { it.isNotBlank() }?.let { listOf(it) } ?: emptyList()
                    val verdictRaw = str("verdict").lowercase()
                    val verifiedOk = verdictRaw != "needs_fix" && verdictRaw != "blocked"
                    val report = orch.submitReport(
                        agentId = str("from_id").ifBlank { "mur" },
                        summary = str("summary"),
                        verifiedOk = verifiedOk,
                        evidence = ev,
                    )
                    "Reporte registrado (${report.agentId}): ${if (report.verifiedOk) "verificado OK" else "pendiente de corrección"}."
                }
            }
            "agent_mailbox" -> {
                val orch = orchestrator
                if (orch == null) {
                    "El buzón de sub-agentes no está activo en este modo."
                } else {
                    orch.mailbox.formatDigest(
                        missionId = str("agent_id").takeIf { it.isNotBlank() },
                        limit = (int("limit") ?: 12).coerceIn(1, 30),
                    )
                }
            }
            "location_now" -> {
                val hub = contextAwarenessHub
                if (hub == null) {
                    "La conciencia GPS no está activa en este modo."
                } else {
                    val tag = str("tag_label")
                    if (tag.isNotBlank()) {
                        hub.tagCurrentPlace(tag) + "\n" + hub.formatForPrompt()
                    } else {
                        if (bool("refresh") != false) {
                            hub.refreshLocation(forceActiveFix = false)
                        }
                        hub.formatForPrompt()
                    }
                }
            }
            "sleep_consolidate" -> {
                val callback = onTriggerSleep
                val mgr = sleepManager
                val hub = contextAwarenessHub
                when {
                    callback != null -> callback()
                    mgr != null && hub != null -> {
                        val res = mgr.runSleepConsolidation(
                            store = store,
                            contextHub = hub,
                            sessions = orchestrator?.sessions?.value.orEmpty(),
                            mailbox = orchestrator?.mailbox,
                        )
                        "Rutina de sueño completada: ${res.reflection}"
                    }
                    else -> "El gestor de sueño no está disponible en este modo."
                }
            }
            "vision_look" -> {
                val cb = onVisionLook
                if (cb != null) {
                    cb(str("lens").ifBlank { "auto" }, str("focus").ifBlank { "todo" })
                } else {
                    cameraAwarenessManager?.state?.value?.formatForPrompt()?.takeIf { it.isNotBlank() }
                        ?: "La conciencia visual por cámara no está activa o requiere permiso de cámara."
                }
            }
            "swarm_peers" -> com.example.capabilities.swarm.SwarmToolHandlers.peers(
                hub = swarmHub,
                filter = str("filter"),
            )
            "swarm_peer_action" -> com.example.capabilities.swarm.SwarmToolHandlers.peerAction(
                hub = swarmHub,
                action = str("action"),
                peerId = str("peer_id"),
                name = str("name"),
                message = str("message"),
            )
            "swarm_block" -> com.example.capabilities.swarm.SwarmToolHandlers.block(
                hub = swarmHub,
                action = str("action"),
                peerId = str("peer_id"),
                category = str("category"),
                reason = str("reason"),
                ttlMinutes = int("ttl_minutes"),
            )
            "circle_board" -> {
                val cb = onCircleBoardAction
                if (cb != null) {
                    cb(
                        str("action").ifBlank { "list" },
                        str("kind").ifBlank { "SEEKING_WORK" },
                        str("title"),
                        str("details"),
                    )
                } else {
                    "El Tablón del círculo de MURs no está disponible en este modo."
                }
            }
            "github_update_check" -> {
                val cb = onCheckGithubUpdate
                if (cb != null) cb() else "La comprobación de actualizaciones de GitHub no está disponible en este modo."
            }
            "storage_status" -> {
                val engine = storageEngine ?: com.example.capabilities.memory.StorageCompactionEngine(
                    filesDir = context.filesDir,
                    cacheDir = context.cacheDir,
                    store = store,
                    context = context,
                )
                withContext(Dispatchers.IO) {
                    engine.inspect(
                        mailbox = orchestrator?.mailbox,
                        sessions = orchestrator?.sessions?.value.orEmpty(),
                    ).formatDetailedText()
                }
            }
            "storage_compact" -> {
                val mode = com.example.capabilities.memory.CompactionMode.fromId(str("mode"))
                val engine = storageEngine ?: com.example.capabilities.memory.StorageCompactionEngine(
                    filesDir = context.filesDir,
                    cacheDir = context.cacheDir,
                    store = store,
                    context = context,
                )
                val res = withContext(Dispatchers.IO) {
                    engine.compact(
                        mode = mode,
                        mailbox = orchestrator?.mailbox,
                        pruneSessionsCallback = orchestrator?.let { orch -> { keep -> orch.pruneFinishedSessions(keep) } },
                    )
                }
                onStorageCompacted?.invoke(res)
                res.summaryText
            }
            "mur_settings" -> executeMurSettingsTool(str("action").ifBlank { "status" }, args)
            "model_health" -> runModelHealthReport(bool("force_sync") ?: true)
            "custom_tool_create" -> executeCustomToolCreate(args)
            "custom_tool_list" -> {
                val list = customToolRegistry.list()
                if (list.isEmpty()) {
                    "No hay herramientas personalizadas creadas todavía."
                } else {
                    "Herramientas personalizadas disponibles (${list.size}):\n" +
                        list.joinToString("\n") { spec ->
                            val tag = if (spec.autoCreated) "autocreada" else "a pedido"
                            "- ${spec.name} [$tag · ${spec.kind.name} · ${spec.usageCount}x]: ${spec.description}"
                        }
                }
            }
            "custom_tool_delete" -> {
                val target = str("name")
                if (target.isBlank()) {
                    "[error] Indica el nombre de la herramienta custom_* a borrar."
                } else if (customToolRegistry.delete(target)) {
                    onCustomToolsChanged?.invoke()
                    "Herramienta \"$target\" eliminada."
                } else {
                    "No encontré la herramienta \"$target\"."
                }
            }

            else -> if (name.startsWith("custom_")) {
                executeCustomToolCall(name, args)
            } else {
                "No tengo esa herramienta ($name)."
            }
        }
    }

    private fun executeCustomToolCreate(args: Map<String, JsonElement>): String {
        if (activeTurnOrigin != com.example.capabilities.agent.TurnOrigin.USER) {
            return "[error] Seguridad MUR: solo las peticiones del usuario o su autogestión directa pueden crear herramientas."
        }
        val str = { k: String -> (args[k] as? JsonPrimitive)?.content?.trim().orEmpty() }
        val bool = { k: String -> (args[k] as? JsonPrimitive)?.booleanOrNull }
        val name = str("name")
        val description = str("description")
        val kindRaw = str("kind").ifBlank { "pipeline" }.uppercase()
        val kind = runCatching {
            com.example.capabilities.tools.CustomToolKind.valueOf(kindRaw)
        }.getOrDefault(com.example.capabilities.tools.CustomToolKind.PIPELINE)

        val paramsJsonRaw = str("params_json")
        val params = if (paramsJsonRaw.isNotBlank()) {
            runCatching {
                val arr = JSONArray(paramsJsonRaw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val pName = obj.optString("name").trim()
                        if (pName.isNotBlank()) {
                            add(
                                com.example.capabilities.tools.CustomToolParam(
                                    name = pName,
                                    type = obj.optString("type", "string"),
                                    description = obj.optString("description", pName),
                                    required = obj.optBoolean("required", false),
                                ),
                            )
                        }
                    }
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val stepsJsonRaw = str("steps_json")
        val steps = if (stepsJsonRaw.isNotBlank()) {
            runCatching {
                val arr = JSONArray(stepsJsonRaw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val tName = obj.optString("tool").trim()
                        val aObj = obj.optJSONObject("args")?.toString() ?: obj.optString("argsJson", "{}")
                        if (tName.isNotBlank()) {
                            add(com.example.capabilities.tools.CustomToolStep(tool = tName, argsJson = aObj))
                        }
                    }
                }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val spec = com.example.capabilities.tools.CustomToolSpec(
            name = name,
            description = description,
            kind = kind,
            params = params,
            pipelineSteps = steps,
            scriptCode = str("script_code"),
            extractUrlTemplate = str("url_template"),
            autoCreated = bool("auto_created") ?: false,
            sourcePattern = str("source_pattern"),
        )
        return customToolRegistry.createOrUpdate(spec).fold(
            onSuccess = { saved ->
                if (saved.sourcePattern.isNotBlank()) {
                    repetitionTracker.markToolCreated(saved.sourcePattern, saved.name)
                }
                onCustomToolsChanged?.invoke()
                val originTag = if (saved.autoCreated) "autónoma por repetición" else "a pedido"
                "Herramienta ${saved.name} ($originTag · ${saved.kind.name}) creada y lista para usar en este y próximos turnos."
            },
            onFailure = { err -> "[error] No se pudo crear la herramienta: ${err.message}" },
        )
    }

    private suspend fun executeCustomToolCall(name: String, args: Map<String, JsonElement>): String {
        val spec = customToolRegistry.find(name)
            ?: return "[error] La herramienta personalizada $name no existe."
        val guardFn = stepRiskGuard ?: { toolName, stepArgs ->
            com.example.capabilities.guard.RiskGate.assess(toolName, stepArgs) !=
                com.example.capabilities.guard.RiskLevel.SENSITIVE
        }
        val output = com.example.capabilities.tools.CustomToolExecutor.execute(
            spec = spec,
            callArgs = args,
            workspace = pc.workspace,
            stepRiskGuard = guardFn,
            stepExecutor = { innerTool, innerArgs -> execute(innerTool, innerArgs) },
            webFetch = { targetUrl -> fetchWebPage(targetUrl) },
        )
        if (!output.startsWith("[error]", ignoreCase = true)) {
            customToolRegistry.recordUsage(spec.name)
            onCustomToolsChanged?.invoke()
        }
        return output
    }

    private suspend fun executeMurSettingsTool(action: String, args: Map<String, JsonElement>): String {
        if (activeTurnOrigin != com.example.capabilities.agent.TurnOrigin.USER) {
            return "[error] Seguridad MUR: solo la persona dueña del dispositivo puede consultar o modificar los ajustes."
        }
        val cb = onSelfCareToolAction
        if (cb != null) {
            return cb(action.lowercase(), args)
        }
        val cleanAction = action.trim().lowercase()
        val devState = com.example.capabilities.config.DeviceResourceProbe.sample(context)
        if (cleanAction == "optimize_resources") {
            val engine = storageEngine ?: com.example.capabilities.memory.StorageCompactionEngine(
                filesDir = context.filesDir,
                cacheDir = context.cacheDir,
                store = store,
                context = context,
            )
            val compacted = withContext(Dispatchers.IO) {
                engine.compact(
                    mode = com.example.capabilities.memory.CompactionMode.SAFE_PRUNE,
                    mailbox = orchestrator?.mailbox,
                )
            }
            murConfig.update { cur ->
                com.example.capabilities.config.MurSelfCareEngine.applySafeComfortTuning(
                    current = cur,
                    autonomousManagement = true,
                    powerProfile = if (devState.isLowBatteryUnplugged || devState.isLowMemory) "eco" else cur.powerProfile,
                )
            }
            return "Optimicé el uso del teléfono para cuidar batería y memoria. ${compacted.summaryText}"
        }
        if (cleanAction == "tune") {
            fun d(k: String): Float? = (args[k] as? JsonPrimitive)?.content?.toFloatOrNull()
            fun b(k: String): Boolean? = (args[k] as? JsonPrimitive)?.booleanOrNull
            fun s(k: String): String? = (args[k] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
            val updated = murConfig.update { cur ->
                com.example.capabilities.config.MurSelfCareEngine.applySafeComfortTuning(
                    current = cur,
                    autonomousManagement = b("autonomous_management"),
                    accessibleCareMode = b("accessible_mode"),
                    powerProfile = s("power_profile"),
                    speechSpeedScale = d("speech_speed"),
                    subtitleSizeScale = d("subtitle_size"),
                    sensorsEnabled = b("sensors_enabled"),
                    backgroundPresenceEnabled = b("background_presence"),
                    hologramEnabled = b("hologram_enabled"),
                    voiceSilentMode = b("voice_silent_mode"),
                    quietHoursStart = s("quiet_hours_start"),
                    quietHoursEnd = s("quiet_hours_end"),
                    proactiveLevel = s("proactive_level"),
                    cameraAwarenessEnabled = null, // en modo sin UI no activa cámara
                )
            }.let { murConfig.current() }
            val policy = com.example.capabilities.config.ResourcePolicyEngine.computePolicy(
                configuredProfile = com.example.capabilities.config.PowerProfile.fromId(updated.powerProfile),
                deviceState = devState,
                appInForeground = !headless,
                stageOccluded = headless,
                isAnimatingActive = false,
            )
            return "Listo, dejé tus ajustes guardados: perfil ${policy.resolvedProfile.labelEs}, " +
                "Lectura fácil ${if (updated.accessibleCareMode) "activada" else "desactivada"}, " +
                "autogestión ${if (updated.autonomousManagementEnabled) "activa" else "manual"}."
        }
        val cfg = murConfig.current()
        val policy = com.example.capabilities.config.ResourcePolicyEngine.computePolicy(
            configuredProfile = com.example.capabilities.config.PowerProfile.fromId(cfg.powerProfile),
            deviceState = devState,
            appInForeground = !headless,
            stageOccluded = headless,
            isAnimatingActive = false,
        )
        return "Estado actual: batería ${devState.batteryPct}%, memoria libre ${devState.availRamMb} MB, " +
            "perfil ${policy.resolvedProfile.labelEs} (${policy.reasonEs}), " +
            "Lectura fácil ${if (cfg.accessibleCareMode) "activada" else "estándar"}, " +
            "autogestión ${if (cfg.autonomousManagementEnabled) "activa" else "manual"}."
    }

    /** Estado de las máquinas Linux para el cerebro (sin credenciales). */
    private suspend fun listMachinesForBrain(): String {
        val targets = pcMachines.list()
        val termuxInstalled = pcMachines.isTermuxInstalled()
        val sshdReachable = if (termuxInstalled) pcMachines.termuxSshdReachable() else false
        return buildString {
            appendLine("Máquinas Linux (SSH) de tu PC:")
            if (targets.isEmpty()) {
                appendLine("- Ninguna configurada todavía.")
            }
            targets.forEach { target ->
                val kindEs = if (target.kind == "termux") "Termux local" else "servidor"
                val creds = if (target.password.isNotBlank() || target.privateKey.isNotBlank()) "ok" else "FALTAN credenciales"
                appendLine("- ${target.name} ($kindEs) → ${target.username}@${target.host}:${target.port}; credenciales: $creds. Ejecuta con pc_ssh target=\"${target.name}\".")
            }
            when {
                termuxInstalled && sshdReachable ->
                    appendLine("- Termux está instalado y su sshd responde en 127.0.0.1:8022.")

                termuxInstalled ->
                    appendLine("- Termux está instalado pero su sshd no responde: en Termux ejecuta sshd (antes: pkg install openssh y passwd).")

                else ->
                    appendLine("- Termux no está instalado (se instala desde F-Droid o GitHub).")
            }
        }.trim()
    }

    /** Ejecuta un comando en una máquina Linux por SSH (pc_ssh). */
    private suspend fun runOnLinuxMachine(targetQuery: String, command: String, timeoutMs: Int): String {
        if (command.isBlank()) return "No hay comando que ejecutar."
        val targets = pcMachines.list()
        return when (val resolution = resolveTarget(targets, targetQuery)) {
            is TargetResolution.Found -> {
                if (resolution.target.username.isBlank()) {
                    "La máquina \"${resolution.target.name}\" no tiene usuario configurado."
                } else if (resolution.target.password.isBlank() && resolution.target.privateKey.isBlank()) {
                    "La máquina \"${resolution.target.name}\" no tiene contraseña ni clave privada. Pídele a la persona que las configure en la ventana PC."
                } else {
                    val result = PcSsh.exec(
                        target = resolution.target,
                        command = command,
                        timeoutMs = timeoutMs.coerceIn(1_000, 120_000).toLong(),
                    )
                    buildString {
                        append(result.output.ifBlank { "(sin salida)" })
                        when {
                            result.timedOut -> append("\n[cancelado por tiempo]")
                            result.exitCode != 0 -> append("\n[código de salida: ${result.exitCode}]")
                        }
                    }
                }
            }

            is TargetResolution.NeedChoice ->
                "Tengo varias máquinas Linux: ${resolution.targets.joinToString { it.name }}. Indica cuál con target."

            is TargetResolution.NotFound ->
                "No existe la máquina \"${resolution.query}\". Configuradas: ${resolution.targets.joinToString { it.name }}."

            TargetResolution.NoneConfigured ->
                if (pcMachines.isTermuxInstalled()) {
                    "Todavía no hay máquinas Linux configuradas, pero Termux está instalado en el teléfono. " +
                        "Guía a la persona así: 1) en Termux ejecuta pkg install openssh, passwd (crear contraseña) y sshd (iniciar el servidor); " +
                        "2) en la ventana PC de MUR agregar la máquina \"Termux\" con el usuario (whoami en Termux) y esa contraseña; " +
                        "3) repetir aquí. Para node y opencode: pkg install nodejs-lts y npm i -g opencode-ai dentro de Termux."
                } else {
                    "No tengo máquinas Linux configuradas. La persona puede agregar Termux (instálalo desde F-Droid) o un servidor SSH desde la ventana PC de MUR (botón PC)."
                }
        }
    }

    // --- Avatares personalizados (GLB con esqueleto) ---

    private suspend fun avatarListReport(): String {
        val custom = avatarLibrary.list()
        return buildString {
            appendLine("Mis avatares incorporados: avaturn (base), avaturn2 (alternativo), rin (VRM) y sendagaya (VRoid) — siempre disponibles como respaldo.")
            appendLine("Catálogos realistas libres: avatar_search (Shapeweld + Google VALID VRM 1.0 ARKit 52 + fuentes Rocketbox/Avaturn).")
            if (custom.isEmpty()) {
                appendLine("No tengo avatares personalizados todavía.")
                append("Puedes descargar uno con avatar_load (URL de un GLB/VRM/ZIP) o la persona puede usar \"+ Cargar avatar…\" en el panel.")
            } else {
                appendLine("Mis avatares personalizados:")
                custom.forEach { avatar ->
                    val skeleton = if (avatar.jointCount > 0) {
                        "${avatar.jointCount} huesos"
                    } else {
                        "SIN esqueleto (no se movería con mis poses)"
                    }
                    val realism = if (avatar.realismTier.isNotBlank()) {
                        " · realismo: ${avatar.realismTier} (${avatar.realismScore}/100)"
                    } else ""
                    appendLine(
                        "- ${avatar.name} (id ${avatar.id}, ${avatar.format.uppercase()}): $skeleton; " +
                            "compatibilidad ${(avatar.coverage * 100).toInt()}%; morphs faciales ${avatar.morphCount}; " +
                            "animaciones ${avatar.animationCount}$realism. Cámbiate con avatar_set avatar=\"${avatar.name}\".",
                    )
                }
                append("avatar_set acepta avaturn, avaturn2, sendagaya, vDroid o el nombre/id de cualquiera de esta lista.")
            }
            appendLine()
            append("¿Un avatar se ve de espaldas o torcido? avatar_yaw(turn=\"flip\") lo endereza y lo recuerda.")
        }.trim()
    }

    private suspend fun avatarSetReport(nameOrId: String): String {
        val query = nameOrId.trim()
        if (query.isEmpty()) return "Indica el avatar al que cambiarme (avaturn, avaturn2 o uno de mi biblioteca)."
        AvatarPersona.entries.firstOrNull {
            it.id.equals(query, true) || it.name.equals(query, true) || it.labelEs.equals(query, true)
        }?.let { persona ->
            val outcome = AvatarControl.selectPersonaAndAwaitReady(persona.id)
            val calInfo = outcome?.let {
                " (${it.discoveredBonesCount} huesos calibrados, giro ${it.appliedYawDegrees.toInt()}°)"
            }.orEmpty()
            return "Cambio a mi avatar incorporado ${persona.id}$calInfo."
        }
        val custom = avatarLibrary.find(query)
            ?: return "No tengo un avatar llamado \"$query\". avatar_list muestra lo disponible."
        val outcome = AvatarControl.selectCustomAndAwaitReady(custom.id, custom)
        if (outcome?.failedFallback == true) {
            return "Intenté cambiar a ${custom.name}, pero falló al cargarse en Filament; volví a avaturn."
        }
        val calInfo = outcome?.let {
            val autoNote = if (it.autoCorrected) ", autocorregido ${it.appliedYawDegrees.toInt()}° para mirar al frente" else ""
            " · calibrado (${it.discoveredBonesCount} huesos, ${it.facialMorphsCount} morphs$autoNote)"
        }.orEmpty()
        return "Cambio a mi avatar personalizado ${custom.name} (compatibilidad ${(custom.coverage * 100).toInt()}%)$calInfo."
    }

    private fun avatarYawReport(turn: String): String {
        val query = turn.trim()
        if (query.isEmpty()) {
            return "Indica el giro: 'flip' (180°, para cuando me veo de espaldas), 'left'/'right' (90°) o grados exactos (ej: '45')."
        }
        val degrees = com.example.capabilities.avatars.AvatarOrientation.parseTurn(query)
            ?: return "No entendí '$query'. Uso: 'flip', 'left', 'right' o grados (ej: '90')."
        AvatarControl.fixOrientation(degrees)
        return "Enderezo mi avatar ${com.example.capabilities.avatars.AvatarOrientation.normalizeYaw(degrees)}° — " +
            "me giro y lo recuerdo para este avatar."
    }

    private suspend fun avatarDiagnoseReport(focusRaw: String): String {
        val normalized = when (focusRaw.trim().lowercase()) {
            "face", "cara", "rostro", "expresion", "expresiones" -> "face"
            "eyes", "ojo", "ojos", "mirada", "parpadeo" -> "eyes"
            "mouth", "boca", "voca", "labios", "habla", "mandibula" -> "mouth"
            "arms", "brazo", "brazos", "hombros", "codos" -> "arms"
            "hands", "mano", "manos", "dedos" -> "hands"
            "legs", "pierna", "piernas", "pies" -> "legs"
            else -> "all"
        }
        val report = AvatarControl.diagnoseAndAwaitReady(normalized)
            ?: return "No pude completar el diagnóstico en vivo en el renderizador 3D (verifica que el avatar esté visible en pantalla)."
        return report.summaryForBrain()
    }

    private suspend fun avatarLoadReport(url: String, name: String): String = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext "Necesito una URL http(s) que apunte a un archivo .glb."
        }
        val bytes = runCatching { downloadAvatarGlb(cleanUrl) }
            .getOrElse { return@withContext "No pude descargar el GLB: ${it.message}" }
        val added = avatarLibrary.add(name.ifBlank { fileNameFromUrl(cleanUrl) }, bytes)
        added.fold(
            onSuccess = { avatar ->
                val outcome = AvatarControl.selectCustomAndAwaitReady(avatar.id, avatar)
                if (outcome?.failedFallback == true) {
                    return@fold "Descargué ${avatar.name}, pero Filament no pudo renderizarlo y volví automáticamente a avaturn."
                }
                val skeleton = if (avatar.jointCount > 0) {
                    "${avatar.jointCount} huesos, compatibilidad ${(avatar.coverage * 100).toInt()}% con mis poses"
                } else {
                    "NINGÚN esqueleto: se vería pero no se movería con mis poses"
                }
                val realism = if (avatar.realismTier.isNotBlank()) {
                    " · afinidad/realismo: ${avatar.realismTier} (${avatar.realismScore}/100 — ${avatar.realismNote})"
                } else ""
                val orientationStatus = when {
                    outcome?.autoCorrected == true ->
                        " Orientación verificada en 3D y autocorregida a ${outcome.appliedYawDegrees.toInt()}° para mirar al frente (${outcome.discoveredBonesCount} huesos calibrados)."
                    outcome != null ->
                        " Orientación verificada en 3D (${outcome.appliedYawDegrees.toInt()}°, ${outcome.discoveredBonesCount} huesos calibrados)."
                    else ->
                        " Giro inicial analizado: ${avatar.yawDegrees.toInt()}°."
                }
                "Avatar cargado: ${avatar.name} (${avatar.format.uppercase()}) — $skeleton; morphs faciales ${avatar.morphCount}$realism.$orientationStatus " +
                    "Ya estoy usándolo; si el archivo falla al renderizar, vuelvo sola a avaturn."
            },
            onFailure = { err -> "No acepté ese GLB: ${err.message}" },
        )
    }

    private fun downloadAvatarGlb(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MUR-AvatarLoader/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            conn.inputStream.use { stream ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_AVATAR_BYTES) {
                        throw IOException("El archivo supera el límite de ${MAX_AVATAR_BYTES / (1024 * 1024)} MB.")
                    }
                    out.write(buffer, 0, read)
                }
            }
            return out.toByteArray()
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun editPoseReport(
        name: String,
        bonesJson: String,
        morphsJson: String,
        replace: Boolean,
        applyNow: Boolean,
    ): String {
        val poseName = name.trim()
        if (poseName.isBlank()) return "Indica el nombre de la pose a editar."
        val jsonParser = Json { ignoreUnknownKeys = true }
        val bones = if (bonesJson.isNotBlank()) {
            runCatching { jsonParser.decodeFromString<Map<String, BoneRotation>>(bonesJson) }
                .getOrElse { return "bones_json inválido: ${it.message}" }
        } else emptyMap()
        val morphs = if (morphsJson.isNotBlank()) {
            runCatching { jsonParser.decodeFromString<Map<String, Float>>(morphsJson) }
                .getOrElse { return "morphs_json inválido: ${it.message}" }
        } else emptyMap()
        if (bones.isEmpty() && morphs.isEmpty()) {
            return "Indica al menos bones_json o morphs_json para editar la pose \"$poseName\"."
        }
        val updated = store.editLearnedPose(
            name = poseName,
            boneUpdates = bones,
            morphUpdates = morphs,
            replaceBones = replace,
            replaceMorphs = replace,
        ) ?: return "No encontré la pose \"$poseName\" para editar. Usa pose_list para ver nombres."
        val observation = if (applyNow) onApplyPose(updated) else null
        return buildString {
            append("Pose \"${updated.name}\" actualizada con ${updated.bones.size} huesos (acotados a radianes seguros) y ${updated.morphs.size} morphs.")
            if (applyNow) append(" Ya la estoy probando en mi avatar.")
            if (!observation.isNullOrBlank()) append(' ').append(observation)
        }
    }

    private suspend fun learnPoseFromUrlReport(
        url: String,
        poseName: String,
        animationName: String?,
        sampleRatio: Float,
        applyNow: Boolean,
    ): String = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext "Necesito una URL http(s) que apunte a un archivo .glb, .vrm o .zip."
        }
        val bytes = runCatching { downloadAvatarGlb(cleanUrl) }
            .getOrElse { return@withContext "No pude descargar la animación: ${it.message}" }
        val extracted = GlbPoseExtractor.extractPoseFromBytes(
            rawBytes = bytes,
            poseName = poseName,
            animationName = animationName,
            sampleRatio = sampleRatio,
        )
        if (!extracted.ok || extracted.pose == null) {
            val animList = if (extracted.animations.isNotEmpty()) {
                " Animaciones encontradas: ${extracted.animations.joinToString { "${it.name} (${"%.1f".format(it.durationSec)}s)" }}."
            } else ""
            return@withContext "No pude aprender esa pose (descartado sin ensuciar el catálogo): ${extracted.error}$animList"
        }
        val pose = extracted.pose
        store.saveLearnedPose(pose)
        val observation = if (applyNow) onApplyPose(pose) else null
        buildString {
            append("Aprendí la pose \"${pose.name}\" desde la animación \"${extracted.selectedAnimation}\": ")
            append("${extracted.mappedBones.size} huesos mapeados (${extracted.mappedBones.joinToString(", ")}).")
            if (extracted.warnings.isNotEmpty()) append(" Notas: ${extracted.warnings.joinToString("; ")}")
            if (applyNow) append(" Ya la estoy probando; puedes afinarla con pose_edit o descartarla con pose_delete.")
            if (!observation.isNullOrBlank()) append(' ').append(observation)
        }
    }

    private suspend fun learnPoseFromPcReport(
        relativePath: String,
        poseName: String,
        animationName: String?,
        sampleRatio: Float,
        deleteOnFail: Boolean,
    ): String = withContext(Dispatchers.IO) {
        val file = pc.workspace.safeChild(relativePath)
            ?: return@withContext "Ruta fuera de tu PC o inválida."
        if (!file.isFile) {
            return@withContext "No existe \"$relativePath\" en el disco de tu PC."
        }
        if (file.length() > MAX_AVATAR_BYTES) {
            return@withContext "El archivo supera el máximo permitido de ${MAX_AVATAR_BYTES / (1024 * 1024)} MB."
        }
        val bytes = runCatching { file.readBytes() }
            .getOrElse { return@withContext "No pude leer el archivo: ${it.message}" }
        val extracted = GlbPoseExtractor.extractPoseFromBytes(
            rawBytes = bytes,
            poseName = poseName,
            animationName = animationName,
            sampleRatio = sampleRatio,
        )
        if (!extracted.ok || extracted.pose == null) {
            if (deleteOnFail) runCatching { pc.workspace.delete(relativePath) }
            val extra = if (deleteOnFail) " (archivo temporal eliminado de tu PC)" else ""
            return@withContext "No pude extraer pose de \"$relativePath\"$extra: ${extracted.error}"
        }
        val pose = extracted.pose
        store.saveLearnedPose(pose)
        val observation = onApplyPose(pose)
        buildString {
            append("Pose \"${pose.name}\" extraída desde \"$relativePath\" (clip \"${extracted.selectedAnimation}\"): ")
            append("${extracted.mappedBones.size} huesos mapeados. Ya la estoy probando en mi avatar.")
            if (!observation.isNullOrBlank()) append(' ').append(observation)
        }
    }

    private fun fileNameFromUrl(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val name = clean.substringAfterLast('/').trim()
        return name.ifBlank { "avatar" }.take(40)
    }

    // --- Catálogo libre de avatares (shapeweld.com) ---

    private suspend fun avatarSearchReport(query: String): String {
        val q = query.trim()
        val ql = q.lowercase()
        val wantsRealistic = ql.isEmpty() || "valid" in ql || "realist" in ql || "arkit" in ql || "human" in ql

        val validEntries = if (wantsRealistic) {
            ValidVrmCatalog.listValidVrmModels(limit = 6).getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val shapeweldResult = ShapeweldCatalog.search(q)
        return buildString {
            if (validEntries.isNotEmpty()) {
                appendLine("Avatares realistas VRM 1.0 (Google VALID · ARKit 52 · CC BY 4.0):")
                validEntries.forEach { entry ->
                    appendLine(
                        "- ${entry.name} [${entry.realismTier.labelEs}] · ${"%.1f".format(entry.sizeMb)} MB · " +
                            "descarga directa: ${entry.downloadUrl}",
                    )
                }
                appendLine()
            } else if (wantsRealistic) {
                appendLine("Fuentes realistas verificadas recomendadas para MUR:")
                ValidVrmCatalog.CURATED_SOURCES.forEach { src ->
                    appendLine("- ${src.name} (${src.format}, ${src.license}): ${src.highlights} → ${src.searchHint}")
                }
                appendLine()
            }

            shapeweldResult.fold(
                onSuccess = { tiles ->
                    if (tiles.isEmpty() && validEntries.isEmpty()) {
                        append("No encontré avatares para \"$q\". Prueba con valid, rocketbox, realistic, vroid, vtubeme o cc0.")
                    } else if (tiles.isNotEmpty()) {
                        appendLine(
                            if (q.isEmpty()) {
                                "Catálogo VRM libre (shapeweld.com) ordenado por realismo y expresividad:"
                            } else {
                                "Catálogo VRM libre para \"$q\" (ordenado por afinidad con MUR):"
                            },
                        )
                        tiles.forEach { tile ->
                            val evaluation = AvatarQualityScorer.scoreTile(tile, collectionHint = q)
                            val features = buildList {
                                if (tile.lipsync) add("lipsync")
                                if (tile.blink) add("parpadeo")
                                if (tile.emotions) add("emociones")
                            }.joinToString(", ").ifBlank { "sin expresiones faciales" }
                            val tris = tile.triangles?.let { " · $it triángulos" } ?: ""
                            appendLine(
                                "- ${tile.name} (slug: ${tile.slug}) · ${evaluation.tier.labelEs} (${evaluation.score}/100)$tris · $features",
                            )
                        }
                        append("Ficha exacta y descarga: avatar_details(model=\"slug\"). Tope real: 48 MB. Luego avatar_load(url) para cargarlo.")
                    }
                },
                onFailure = { err ->
                    if (validEntries.isEmpty()) {
                        append("No pude consultar Shapeweld: ${err.message}. ¿Hay conexión a internet?")
                    }
                },
            )
        }.trim()
    }

    private suspend fun avatarDetailsReport(model: String): String {
        return ShapeweldCatalog.details(model).fold(
            onSuccess = { info ->
                val evaluation = AvatarQualityScorer.scoreCatalogModel(info)
                buildString {
                    appendLine("Ficha de ${info.name}:")
                    appendLine("- Afinidad con MUR: ${evaluation.tier.labelEs} (${evaluation.score}/100 — ${evaluation.summary})")
                    appendLine("- Colección: ${info.collection ?: "?"} · Formato: ${info.format ?: "VRM 0.x"} · Licencia: ${info.license ?: "?"}")
                    appendLine("- ${info.triangles ?: "?"} triángulos · ${info.bones ?: "?"} huesos · ${info.sizeMb ?: "?"} MB (máx. 48 MB)")
                    evaluation.memoryWarning?.let { appendLine("- Aviso de memoria: $it") }
                    if (!info.expressions.isNullOrBlank()) appendLine("- Expresiones: ${info.expressions}")
                    info.downloadUrl?.let { appendLine("- Descarga directa: $it") }
                    info.viewerUrl?.let { appendLine("- Visor web (sus movimientos en vivo): $it") }
                    append("Cárgalo con avatar_load(url=...); los ZIP (Rocketbox/VTubeMe) ahora se extraen y guardan correctamente como modelo listo para Filament.")
                }.trim()
            },
            onFailure = { err -> "No pude leer la ficha de \"$model\": ${err.message}" },
        )
    }

    private suspend fun avatarAdaptReport(goal: String, maxIterations: Int): String {
        val cleanGoal = goal.trim()
        if (cleanGoal.isBlank()) return "Indica el objetivo de la adaptación (ej: 'saludar con la mano derecha', 'sonreír y mirar al frente')."
        return onAvatarAdapt(cleanGoal, maxIterations.coerceIn(1, 4))
    }

    /** Digest de la ficha para el system prompt (la edad se recalcula cada turno). */
    suspend fun identityDigest(): String = runCatching {
        val identity = IdentityJson.decodeMurIdentity(murConfig.current().murIdentity)
        MurIdentityLogic.digest(identity, java.time.LocalDate.now())
    }.getOrDefault("")

    private suspend fun identityReadReport(): String {
        val identity = IdentityJson.decodeMurIdentity(murConfig.current().murIdentity)
        val today = java.time.LocalDate.now()
        val age = MurIdentityLogic.ageYears(identity.birthDate, today)
        return buildString {
            appendLine("Mi ficha de identidad:")
            appendLine("- Nombre: ${identity.name}")
            appendLine("- Nacimiento: ${MurIdentityLogic.formatBirthDate(identity.birthDate)} (edad hoy: ${age ?: "?"} años)")
            appendLine(
                "- Datos que designé: " +
                    (identity.personalData.ifBlank { "(todavía no; puedo completarlos con identity_update)" }),
            )
            append("Se me recuerda en cada turno y mi edad se recalcula sola cada día.")
        }.trim()
    }

    private suspend fun identityUpdateReport(name: String, birthDate: String, personalData: String): String {
        val current = IdentityJson.decodeMurIdentity(murConfig.current().murIdentity)
        val updated = current.copy(
            name = name.trim().ifBlank { current.name }.take(40),
            birthDate = birthDate.trim().ifBlank { current.birthDate },
            personalData = personalData.trim().ifBlank { current.personalData }.take(4000),
        )
        val age = MurIdentityLogic.ageYears(updated.birthDate, java.time.LocalDate.now())
            ?: return "Fecha de nacimiento no válida (usa aaaa-mm-dd, ej: 2004-12-19)."
        murConfig.update { it.copy(murIdentity = IdentityJson.encodeMurIdentity(updated)) }
        return "Mi ficha quedó así: ${updated.name}, $age años (nacida ${MurIdentityLogic.formatBirthDate(updated.birthDate)}). " +
            "Datos personales: ${updated.personalData.ifBlank { "(sin datos todavía)" }}"
    }

    /**
     * Login de la cuenta de Google de MUR en su navegador real. La contraseña
     * viaja solo del store privado al JavaScript del WebView: nunca pasa por el
     * modelo ni por el chat. Si Google pide verificación extra, entrega el
     * control con hand_over (tarjeta "TU TURNO").
     */
    private suspend fun gmailLoginReport(): String {
        val account = IdentityJson.decodeGoogleAccount(murConfig.current().googleAccount)
        if (account.email.isBlank() || account.password.isBlank()) {
            return "No tengo mi cuenta de Google configurada. Pídele a la persona que agregue mi correo y mi contraseña en el botón MUR del panel de control."
        }
        if (browser.isHandedOver()) {
            return "La persona todavía tiene el control del navegador. Espera su señal y vuelve a intentar."
        }
        return try {
            browser.open("https://accounts.google.com/", showSheet = true, fromMur = true)
            delay(900)
            browser.interact("type", "input[type=email], #identifierId", account.email)
            delay(700)
            browser.interact("submit", "#identifierId")
            delay(2400) // transición del flujo de Google a la contraseña
            browser.interact("type", "input[type=password]", account.password)
            delay(700)
            browser.interact("click", "#passwordNext, button[type=submit]")
            // Google redirige varias veces: esperar confirmación hasta ~8s.
            var url = ""
            for (i in 0 until 7) {
                delay(1200)
                url = browser.state.value.url.lowercase()
                if (url.contains("mail.google.com") || url.contains("myaccount.google.com")) break
            }
            val pageText = browser.readDomSummary() + " " + browser.state.value.title
            when (MurIdentityLogic.classifyGmailLogin(url, pageText)) {
                com.example.capabilities.identity.GmailLoginStatus.SUCCESS -> {
                    browser.open("https://mail.google.com/", showSheet = true, fromMur = true)
                    "Entré a mi cuenta de Google (${account.email}) y dejé mi bandeja abierta en mi pantalla de estudio. " +
                        "Puedo leerla, buscar y usar códigos de verificación. Mi contraseña nunca pasó por el chat."
                }

                com.example.capabilities.identity.GmailLoginStatus.CHALLENGE -> {
                    browser.handOver("Google pide verificación para entrar a mi cuenta de correo")
                    "Google me pidió verificación extra (teléfono o CAPTCHA) al entrar a mi cuenta: te pasé el control con la tarjeta TU TURNO. " +
                        "Resuélvelo y luego lee la página de nuevo para continuar. Nunca me des tu código ni tu contraseña en el chat."
                }

                com.example.capabilities.identity.GmailLoginStatus.CREDENTIALS_REJECTED ->
                    "Google rechazó mi contraseña al entrar. Avisa a la persona: debe actualizar mi correo y contraseña en el botón MUR del panel."

                com.example.capabilities.identity.GmailLoginStatus.UNKNOWN ->
                    "Intenté entrar a mi cuenta de Google pero no pude confirmar el estado (URL: ${browser.state.value.url}). " +
                        "Lee la página (read) y decide: si hay un formulario de verificación, pasa el control con browser_handover."
            }
        } catch (e: Exception) {
            "No pude completar el login de Google: ${e.message ?: "error inesperado"}."
        }
    }

    /** Informe del estado vivo del navegador (WebView real) bajo demanda. */
    private fun browserStatusReport(): String {
        val b = browser.state.value
        val base = BrowserAwareness.describe(
            open = b.visible,
            displayMode = b.displayMode.name,
            workspace = b.studioMode.name,
            url = b.url,
            title = b.title,
            loading = b.isLoading,
            handoverReason = b.handOverReason,
            openedByMur = b.openedByMur,
        )
        if (!b.visible) return base
        val nav = buildList {
            if (b.canGoBack) add("puedo volver atrás")
            if (b.canGoForward) add("puedo avanzar")
        }
        val activity = buildList {
            if (b.isVideoActive) add("video activo")
            if (b.isAdPlaying) add("anuncio reproduciéndose")
            b.emailDraft?.let { if (it.status == "draft") add("borrador de correo abierto") }
        }
        return buildString {
            append(base)
            if (nav.isNotEmpty()) append(" Navegación: ${nav.joinToString(", ")}.")
            if (activity.isNotEmpty()) append(" Actividad: ${activity.joinToString(", ")}.")
            if (b.searchSources.isNotEmpty()) {
                append(" Fuentes de la última búsqueda: ${b.searchSources.take(3).joinToString { it.uri }}.")
            }
        }
    }

    /**
     * Proyecta la acción en el holograma del estudio. Envuelto en runCatching:
     * el holograma es puro adorno — si algo falla, la tool sigue funcionando.
     */
    private fun emitHologram(call: HologramFormatter.ToolCall, result: String) {
        runCatching {
            val spec = HologramFormatter.commandLine(call) ?: return
            HologramBus.post(
                text = spec.text,
                kind = spec.kind,
                machine = spec.machine,
                result = HologramFormatter.resultLine(result),
            )
        }
    }

    private fun launchSubAgentReport(goal: String, roleRaw: String): String {
        val mgr = orchestrator
            ?: return "El orquestador de sub-agentes en segundo plano solo está disponible cuando la app está activa."
        val cleanGoal = goal.trim()
        if (cleanGoal.isBlank()) return "Indica qué objetivo debe ejecutar el sub-agente en tu PC."
        val role = SubAgentRole.fromId(roleRaw)
        val session = mgr.launch(goal = cleanGoal, role = role)
        emitHologram(
            HologramFormatter.ToolCall(tool = "agent_launch", goal = cleanGoal, role = role.labelEs),
            "Sub-agente ${session.id} en marcha",
        )
        return "Sub-agente lanzado en segundo plano en tu PC: id=${session.id}, rol=${role.labelEs}, tarea=\"${session.goal}\". " +
            "Sigue trabajando de forma autónoma mientras tú conversas con la persona. Puedes revisar avances con agent_status o agent_list."
    }

    private fun launchClusterReport(goal: String, maxAgents: Int): String {
        val mgr = orchestrator
            ?: return "El orquestador del clúster solo está disponible cuando la app está activa."
        val cleanGoal = goal.trim()
        if (cleanGoal.isBlank()) return "Indica el objetivo completo que quieres dividir en el clúster."
        val launch = mgr.launchCluster(goal = cleanGoal, maxAgents = maxAgents)
        emitHologram(
            HologramFormatter.ToolCall(tool = "agent_cluster", goal = cleanGoal),
            launch.message,
        )
        return "${launch.message} Sigue conversando normalmente con la persona; el clúster consolidará el resultado en tu PC."
    }

    private suspend fun runModelHealthReport(forceSync: Boolean): String {
        val mgr = orchestrator
            ?: return "El gestor de salud de modelos solo está disponible cuando la app está activa."
        val report = mgr.refreshAndProbeCluster(forceCatalog = forceSync)
        emitHologram(HologramFormatter.ToolCall(tool = "model_health"), report.toDigest())
        return report.toDigest()
    }

    /**
     * Estado real de las capacidades de MUR para el system prompt (sin
     * credenciales): proveedor/modelo activo, disco de la PC, máquinas Linux,
     * registro de modelos, sub-agentes activos y tools MCP. Se refresca en cada turno.
     */
    suspend fun capabilityDigest(): String = runCatching {
        val parts = mutableListOf<String>()

        val prefs = store.userPrefsFlow.first()
        val openAi = prefs.openAiConfig
        val gemini = prefs.geminiConfig
        parts += when (prefs.brainMode) {
            BrainMode.GEMINI -> if (gemini.apiKey.isNotBlank()) {
                "- Cerebro Gemini activo (API propia del usuario) con modelo ${gemini.selectedModel}."
            } else {
                "- Cerebro Gemini seleccionado sin API Key configurada todavía."
            }

            BrainMode.OPENAI_COMPATIBLE -> if (openAi.selectedModel.isNotBlank()) {
                "- Proveedor OpenAI-compatible activo: ${openAi.baseUrl} con el modelo ${openAi.selectedModel}."
            } else {
                "- Proveedor OpenAI-compatible sin modelo elegido."
            }

            BrainMode.LOCAL -> "- Modo local sin conexión activo."
        }

        val files = withContext(Dispatchers.IO) { pc.workspace.listFiles() }
        parts += "- Tu PC: ${files.count { !it.isDirectory }} archivos en el disco; .js y .sh corren aquí; .py y Linux real van por máquina SSH."

        val storageDigest = runCatching {
            val engine = storageEngine ?: com.example.capabilities.memory.StorageCompactionEngine(
                filesDir = context.filesDir,
                cacheDir = context.cacheDir,
                store = store,
                context = context,
            )
            withContext(Dispatchers.IO) {
                engine.inspect(
                    mailbox = orchestrator?.mailbox,
                    sessions = orchestrator?.sessions?.value.orEmpty(),
                ).formatForPrompt()
            }
        }.getOrNull().orEmpty()
        if (storageDigest.isNotBlank()) {
            parts += storageDigest
        }

        val subAgentsSummary = orchestrator?.activeSummaryForPrompt().orEmpty()
        if (subAgentsSummary.isNotBlank()) {
            parts += subAgentsSummary
        }

        val targets = pcMachines.list()
        val termux = pcMachines.isTermuxInstalled()
        val sshd = if (termux) pcMachines.termuxSshdReachable() else false
        parts += "- Máquinas Linux: " + when {
            targets.isEmpty() && termux && !sshd ->
                "Termux instalado pero su sshd está apagado (necesita: sshd en Termux)."

            targets.isEmpty() && termux ->
                "Termux instalado, sin máquina configurada (ventana PC)."

            targets.isEmpty() ->
                "ninguna (Termux desde F-Droid, o un servidor SSH en la ventana PC)."

            else ->
                targets.joinToString { "${it.name}${if (it.kind == "termux" && sshd) " (sshd activo)" else ""}" } + "."
        }

        val models = modelAgent.registry.list()
        if (models.isNotEmpty()) {
            parts += "- Modelos en tu registro: ${models.size} (${models.count { it.classified }} clasificados por capacidades)."
        }

        val remoteTools = mcp?.tools?.value?.size ?: 0
        if (remoteTools > 0) {
            parts += "- Tools MCP remotas activas: $remoteTools."
        }

        val studioSnap = com.example.capabilities.sensors.MurSensorHub.get(context).snapshot.value
        val studioCompact = com.example.capabilities.sensors.StudioAwarenessFormatter.describeCompactStatus(studioSnap)
        val bgState = if (studioSnap.backgroundPresenceEnabled) "habilitada (bajo consumo)" else "solo primer plano"
        parts += "- Estudio y sentidos: $studioCompact · ${studioSnap.sensorCount} sensores detectados · presencia en 2º plano $bgState."

        cameraAwarenessManager?.state?.value?.let { vis ->
            parts += "- Conciencia visual (cámara): ${vis.compactStatusEs()}."
        }

        parts.joinToString("\n")
    }.getOrDefault("")

    private fun formatTime(epochMs: Long): String = runCatching {
        java.time.Instant.ofEpochMilli(epochMs)
            .atZone(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm"))
    }.getOrDefault("—")

    private fun executeDeviceAction(action: String, target: String, value: String): String {
        val act = action.trim().lowercase()
        return when (act) {
            "volume", "volumen" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    ?: return "Servicio de audio no disponible."
                val t = target.trim().lowercase()
                when {
                    t == "mute" || t == "silenciar" || t == "0" -> {
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
                        "Volumen multimedia silenciado."
                    }
                    t == "max" || t == "maximo" || t == "100" -> {
                        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, max, 0)
                        "Volumen multimedia al máximo."
                    }
                    else -> {
                        val pct = target.toIntOrNull() ?: value.toIntOrNull() ?: 50
                        val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                        val vol = (max * (pct.coerceIn(0, 100) / 100f)).toInt()
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, vol, 0)
                        "Volumen ajustado al $pct%."
                    }
                }
            }
            "brightness", "brillo" -> {
                val pct = target.toIntOrNull() ?: value.toIntOrNull() ?: 80
                val resolver = context.contentResolver
                runCatching {
                    android.provider.Settings.System.putInt(
                        resolver,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                    )
                    val rawVal = (255 * (pct.coerceIn(5, 100) / 100f)).toInt()
                    android.provider.Settings.System.putInt(
                        resolver,
                        android.provider.Settings.System.SCREEN_BRIGHTNESS,
                        rawVal
                    )
                }
                "Brillo de pantalla ajustado al $pct%."
            }
            "torch", "linterna" -> {
                val turnOn = target.trim().lowercase() in setOf("on", "encender", "true", "1")
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager
                val cameraId = cm?.cameraIdList?.firstOrNull()
                if (cameraId != null) {
                    runCatching { cm.setTorchMode(cameraId, turnOn) }
                    if (turnOn) "Linterna encendida." else "Linterna apagada."
                } else {
                    "Este dispositivo no tiene linterna disponible."
                }
            }
            "launch_app", "abrir_app" -> {
                val query = target.trim().lowercase()
                val pm = context.packageManager
                val resolvedPkg = when {
                    query.contains("whats") -> "com.whatsapp"
                    query.contains("gmail") || query.contains("correo") -> "com.google.android.gm"
                    query.contains("youtube") || query.contains("video") -> "com.google.android.youtube"
                    query.contains("maps") || query.contains("mapa") -> "com.google.android.apps.maps"
                    query.contains("settings") || query.contains("ajustes") -> android.provider.Settings.ACTION_SETTINGS
                    else -> query
                }
                val intent = if (resolvedPkg.startsWith("android.settings.")) {
                    Intent(resolvedPkg)
                } else {
                    pm.getLaunchIntentForPackage(resolvedPkg) ?: run {
                        val allApps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                        val match = allApps.firstOrNull {
                            it.activityInfo.packageName.lowercase().contains(query) ||
                                it.loadLabel(pm).toString().lowercase().contains(query)
                        }
                        match?.let { pm.getLaunchIntentForPackage(it.activityInfo.packageName) }
                    }
                }
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "Aplicación abierta en el dispositivo."
                } else {
                    val actionIntent = Intent(Intent.ACTION_VIEW).apply {
                        data = Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(actionIntent)
                    "No encontré una app exacta para \"$query\", así que abrí la búsqueda web."
                }
            }
            "device_note", "nota" -> {
                val noteText = target.ifBlank { value }
                if (noteText.isBlank()) return "Falta el contenido de la nota para el dispositivo."
                store.appendMemory("Nota de dispositivo: $noteText", "Dispositivo")
                "Nota guardada en la memoria del dispositivo: $noteText"
            }
            else -> "Acción de dispositivo no reconocida ($action)."
        }
    }

    private fun listNotificationsForBrain(filter: String, limit: Int): String {
        val enabled = NotificationBridgeRepository.isNotificationAccessEnabled(context)
        val rules = store.readNotificationRules()
        val all = NotificationBridgeRepository.notifications.value.filter { item ->
            !item.declinedByUser &&
                rules.none { rule ->
                    rule.policy == NotificationRulePolicy.IGNORE &&
                        UserLearningEngine.matchesRuleTarget(
                            ruleTarget = rule.target,
                            sender = item.sender,
                            conversationTitle = item.conversationTitle,
                            appName = item.appName,
                            packageName = item.packageName,
                        )
                }
        }
        val filtered = when (filter.lowercase()) {
            "whatsapp" -> all.filter { it.isWhatsApp }
            "messaging" -> all.filter { it.isMessaging }
            "replyable" -> all.filter { it.canReply }
            "unread" -> all.filter { !it.isReadByMur }
            else -> all
        }.take(limit.coerceIn(1, 20))

        if (!enabled && all.isEmpty()) {
            return "El puente de notificaciones aún no tiene permiso del sistema. Dile al usuario que toque 'Puente' en el panel para activar el acceso a notificaciones."
        }
        if (filtered.isEmpty()) {
            return "No hay notificaciones activas permitidas en el filtro \"$filter\"."
        }
        return filtered.joinToString("\n\n") { item ->
            buildString {
                appendLine("[${item.id}] ${item.appName} · De: ${item.displayOrigin} (${if (item.isReadByMur) "leída" else "nueva"})")
                if (item.isSensitiveOtp) {
                    appendLine("Contenido: [Contiene código/OTP privado: ${item.content}]")
                } else {
                    appendLine("Mensaje: ${item.content}")
                }
                if (item.threadLines.size > 1) {
                    appendLine("Hilo reciente: ${item.threadLines.takeLast(4).joinToString(" | ")}")
                }
                if (item.extractedUrls.isNotEmpty()) {
                    appendLine("Enlaces: ${item.extractedUrls.joinToString(", ")}")
                }
                appendLine("Puede responder directo: ${if (item.canReply) "sí" else "no"}")
                if (item.quickActions.isNotEmpty()) {
                    appendLine("Botones rápidos: ${item.quickActions.joinToString(", ") { it.title }}")
                }
                if (item.suggestedActions.isNotEmpty()) {
                    append("Sugerencias contextuales: ${item.suggestedActions.joinToString(", ") { it.label }}")
                }
            }.trim()
        }
    }

    private fun executeNotificationRule(
        target: String,
        policyRaw: String,
        reason: String,
    ): String {
        val cleanTarget = target.trim()
        if (cleanTarget.isBlank()) return "Falta indicar el contacto o aplicación para aplicar la regla."
        return when (policyRaw.trim().lowercase()) {
            "unignore" -> {
                val removed = store.unignoreNotificationTarget(cleanTarget)
                if (removed) "Regla eliminada: volveré a avisarte sobre mensajes de $cleanTarget."
                else "No había ninguna regla de bloqueo activa para $cleanTarget."
            }
            "ignore" -> {
                val rule = store.ignoreNotificationTarget(cleanTarget, reason)
                NotificationBridgeRepository.notifications.value
                    .filter { item ->
                        UserLearningEngine.matchesRuleTarget(
                            ruleTarget = rule.target,
                            sender = item.sender,
                            conversationTitle = item.conversationTitle,
                            appName = item.appName,
                            packageName = item.packageName,
                        )
                    }
                    .forEach { NotificationBridgeRepository.markDeclinedByUser(it.id) }
                "Regla aprendida: no volveré a avisarte, leer ni abrir mensajes de ${rule.target}."
            }
            "always_read" -> {
                val rule = store.upsertNotificationRule(cleanTarget, NotificationRulePolicy.ALWAYS_READ)
                "Regla aprendida: leeré automáticamente los avisos de ${rule.target}."
            }
            else -> {
                val rule = store.upsertNotificationRule(cleanTarget, NotificationRulePolicy.ASK_FIRST)
                "Regla aprendida: te preguntaré antes de leer avisos de ${rule.target}."
            }
        }
    }

    private suspend fun executeNotificationAction(
        target: String,
        action: String,
        actionName: String,
    ): String {
        val item = NotificationBridgeRepository.findNotification(target)
            ?: return "No encontré una notificación activa que coincida con \"$target\"."
        val actLower = action.trim().lowercase()
        if (item.declinedByUser && actLower in setOf("read_content", "open_background", "open_app")) {
            return "El usuario decidió no leer ni abrir esta notificación de ${item.displayOrigin}; respetando su decisión no debe leerse ni abrirse."
        }
        return when (actLower) {
            "read_content" -> {
                NotificationBridgeRepository.markReadByMur(item.id)
                store.recordNotificationHabit(item.displayOrigin, item.appName, "read")
                store.recordNotificationDecision(item.displayOrigin, item.appName, accepted = true)
                buildString {
                    appendLine("${item.appName} · ${item.displayOrigin}:")
                    if (item.threadLines.isNotEmpty()) {
                        appendLine(item.threadLines.joinToString("\n"))
                    } else {
                        appendLine(item.content)
                    }
                    if (item.suggestedActions.isNotEmpty()) {
                        append("Acciones sugeridas: ${item.suggestedActions.joinToString(", ") { it.label }}")
                    }
                }.trim()
            }
            "open_background" -> {
                NotificationBridgeRepository.markReadByMur(item.id)
                store.recordNotificationHabit(item.displayOrigin, item.appName, "open_background")
                store.recordNotificationDecision(item.displayOrigin, item.appName, accepted = true)
                val firstUrl = item.extractedUrls.firstOrNull()
                if (firstUrl != null) {
                    val webSummary = browser.open(firstUrl, showSheet = true, fromMur = true)
                    "Abrí en segundo plano (pantalla de estudio detrás de MUR) el enlace de ${item.displayOrigin}: $firstUrl\n\n$webSummary"
                } else {
                    val quickMark = item.quickActions.firstOrNull {
                        val l = it.title.lowercase()
                        "leído" in l || "leido" in l || "read" in l
                    }
                    val quickNote = if (quickMark != null) {
                        NotificationBridgeRepository.triggerQuickAction(context, item.id, quickMark.actionIndex).getOrNull()
                    } else null
                    buildString {
                        appendLine("Contenido completo en segundo plano (${item.appName} · ${item.displayOrigin}):")
                        appendLine(if (item.threadLines.isNotEmpty()) item.threadLines.joinToString("\n") else item.content)
                        if (!quickNote.isNullOrBlank()) appendLine(quickNote)
                    }.trim()
                }
            }
            "quick_action" -> {
                NotificationBridgeRepository.triggerQuickAction(
                    context = context,
                    notificationId = item.id,
                    actionTitleQuery = actionName,
                ).fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "No se pudo ejecutar esa acción rápida." },
                )
            }
            "open_app" -> {
                NotificationBridgeRepository.openContentIntent(context, item.id).fold(
                    onSuccess = { it },
                    onFailure = { it.message ?: "No se pudo abrir la app de la notificación." },
                )
            }
            "dismiss" -> {
                store.recordNotificationHabit(item.displayOrigin, item.appName, "dismiss")
                if (NotificationBridgeRepository.dismissNotification(item.id)) {
                    "Notificación de ${item.displayOrigin} descartada."
                } else {
                    "No se pudo descartar la notificación."
                }
            }
            else -> "Acción no reconocida ($action). Usa read_content, open_background, quick_action, open_app o dismiss."
        }
    }

    private suspend fun runWebSearch(query: String): String {
        val clean = query.trim()
        if (clean.isEmpty()) return "Necesito una consulta o tema para buscar."

        val geminiCfg = runCatching { store.userPrefsFlow.first().geminiConfig }.getOrNull()
        val userKey = geminiCfg?.apiKey.orEmpty().trim()
        if (userKey.isBlank()) {
            return browser.open(clean, showSheet = true)
        }
        val primaryModel = geminiCfg?.selectedModel?.takeIf { it.isNotBlank() }
            ?: com.example.domain.GeminiApiConfig.DEFAULT_GEMINI_MODEL
        val hasUrl = clean.contains("http://", ignoreCase = true) || clean.contains("https://", ignoreCase = true)
        val client = com.example.data.GeminiRestClient()

        val outcome = runCatching {
            try {
                withTimeout(SEARCH_PRIMARY_TIMEOUT_MS) {
                    client.groundedSearch(
                        apiKey = userKey,
                        query = clean,
                        modelId = primaryModel,
                        includeUrlContext = hasUrl,
                    )
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                withTimeout(SEARCH_FALLBACK_TIMEOUT_MS) {
                    client.groundedSearch(
                        apiKey = userKey,
                        query = clean,
                        modelId = com.example.domain.GeminiApiConfig.FALLBACK_GEMINI_MODEL,
                        includeUrlContext = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!com.example.data.GeminiRestClient.isTransientError(e)) throw e
                withTimeout(SEARCH_FALLBACK_TIMEOUT_MS) {
                    client.groundedSearch(
                        apiKey = userKey,
                        query = clean,
                        modelId = com.example.domain.GeminiApiConfig.FALLBACK_GEMINI_MODEL,
                        includeUrlContext = false,
                    )
                }
            }
        }.getOrElse { e ->
            Log.w(TAG, "web_search failed; executing browser fallback exploration for \"$clean\"", e)
            return browser.open(clean, showSheet = true)
        }

        val answer = outcome.answer.trim()
        if (answer.isBlank()) {
            Log.w(TAG, "web_search returned blank answer; executing browser fallback exploration")
            return browser.open(clean, showSheet = true)
        }
        val queries = outcome.queries
        val html = outcome.searchEntryPointHtml
        val sources = outcome.sources.map { src ->
            SearchSource(title = src.title, uri = src.uri, domain = src.domain)
        }

        if (sources.isNotEmpty() || !html.isNullOrBlank()) {
            browser.recordSearchResult(
                queries = queries.ifEmpty { listOf(clean) },
                searchEntryPointHtml = html,
                sources = sources,
            )
        }

        return buildString {
            appendLine(answer.ifBlank { "No obtuve un resumen claro para \"$clean\"." })
            if (sources.isNotEmpty()) {
                appendLine()
                appendLine("Fuentes encontradas:")
                sources.take(6).forEach { src ->
                    appendLine("- ${src.title}: ${src.uri}")
                }
            }
        }.trim()
    }

    private suspend fun fetchWebPage(rawUrl: String): String = withContext(Dispatchers.IO) {
        val cleanUrl = rawUrl.trim().let { u ->
            if (u.startsWith("http://", true) || u.startsWith("https://", true)) u else "https://$u"
        }
        runCatching {
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 9_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                val html = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(90_000) }.orEmpty()
                val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(html)?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                val text = html
                    .replace(Regex("<script[^>]*>.*?</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
                    .replace(Regex("<style[^>]*>.*?</style>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace("&nbsp;", " ")
                    .replace("&amp;", "&")
                    .replace("&quot;", "\"")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                buildString {
                    appendLine("HTTP $code - $cleanUrl")
                    if (title.isNotBlank()) appendLine("Título: $title")
                    append(text.take(2600).ifBlank { "Sin texto legible en la respuesta HTML." })
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { e ->
            "No pude leer $cleanUrl: ${e.message ?: "error de red"}"
        }
    }

    private fun executeAndroidAction(
        action: String,
        target: String,
        title: String,
        body: String,
    ): String {
        val act = action.trim().lowercase()
        val intent: Intent = when (act) {
            "open_url" -> {
                val url = if (target.startsWith("http://", true) || target.startsWith("https://", true)) target else "https://$target"
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            "maps" -> {
                val q = Uri.encode(target.ifBlank { title })
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q"))
            }
            "email" -> {
                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(target)}")).apply {
                    if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                    if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
                }
            }
            "share" -> {
                val shareText = listOf(title, body, target).filter { it.isNotBlank() }.joinToString("\n")
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    },
                    title.ifBlank { "Compartir" },
                )
            }
            "calendar" -> {
                Intent(Intent.ACTION_INSERT).apply {
                    data = CalendarContract.Events.CONTENT_URI
                    putExtra(CalendarContract.Events.TITLE, title.ifBlank { target.ifBlank { "Recordatorio" } })
                    if (body.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, body)
                    if (target.isNotBlank() && title.isNotBlank()) {
                        putExtra(CalendarContract.Events.EVENT_LOCATION, target)
                    }
                }
            }
            "dial" -> {
                val cleanNum = target.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$cleanNum"))
            }
            "timer" -> {
                val seconds = target.filter { it.isDigit() }.toIntOrNull()?.coerceIn(5, 86_400) ?: 60
                Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_MESSAGE, title.ifBlank { "Temporizador" })
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
            }
            else -> return "Acción Android no reconocida: $action"
        }

        return runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            "Acción \"$act\" lanzada correctamente en el dispositivo."
        }.getOrElse { e ->
            "No hay una app disponible para \"$act\" (${e.message ?: "error"})."
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || Regex("\\b(?:400|401|403)\\b").containsMatchIn(msg)) return false
            return Regex("\\b(?:429|503|504)\\b").containsMatchIn(msg) ||
                listOf("unavailable", "overloaded", "high demand", "quota", "rate limit", "deadline exceeded").any { it in msg }
        }
        return false
    }

    private fun readSystemInfo(include: String): String {
        val lines = mutableListOf<String>()
        if (include == "todo" || include == "sistema") {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val totalGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
            val availGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
            val uptimeMin = (SystemClock.elapsedRealtime() / 60_000L)
            val hours = uptimeMin / 60
            val mins = uptimeMin % 60
            val abis = Build.SUPPORTED_ABIS.joinToString(", ")
            lines += "Sistema: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})."
            lines += "Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} ($abis)."
            lines += "Procesador: ${Runtime.getRuntime().availableProcessors()} núcleos."
            if (totalGb > 0) {
                lines += "Memoria: ${"%.1f".format(totalGb)} GB en total, ${"%.1f".format(availGb)} GB libres."
            }
            lines += "Encendido desde hace: ${if (hours > 0) "$hours h $mins min" else "$mins min"}."
        }
        if (include == "todo" || include == "red") {
            val ips = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { nif ->
                    nif.inetAddresses.toList()
                        .filterIsInstance<Inet4Address>()
                        .filter { !it.isLoopbackAddress }
                        .map { "${nif.name}: ${it.hostAddress}" }
                }
            }.getOrDefault(emptyList())
            if (ips.isNotEmpty()) {
                lines += "Direcciones IP locales:"
                ips.forEach { lines += "- $it" }
            } else {
                lines += "No encontré interfaces de red con dirección IP."
            }
        }
        return lines.joinToString("\n")
    }

    suspend fun presentationMode(
        active: Boolean,
        contentTitle: String?,
        content: String? = null,
        url: String? = null,
        filePath: String? = null,
        contentType: PresentationSourceKind = PresentationSourceKind.AUTO,
    ): String {
        val request = PresentationRequest(
            active = active,
            title = contentTitle,
            content = content,
            url = url,
            filePath = filePath,
            contentType = contentType,
        )
        onPresentationRequested(request)
        return if (active) {
            val detail = when {
                !url.isNullOrBlank() -> "web en vivo ($url)"
                !filePath.isNullOrBlank() -> "archivo de tu PC ($filePath)"
                !content.isNullOrBlank() -> contentTitle ?: "contenido proyectado"
                else -> contentTitle ?: "contenido actual"
            }
            "Modo presentación activado con proyección en pantalla principal: $detail."
        } else {
            "Modo presentación desactivado. Has vuelto al tamaño completo en el estudio."
        }
    }

    private fun handleTasksPlanTool(
        taskId: String,
        action: String,
        subtaskId: String,
        statusRaw: String,
        evidence: String,
        summary: String,
        blockerReason: String,
        reason: String,
        addTitle: String,
        addStageRaw: String,
        addTool: String,
        skipSubtaskId: String,
    ): String {
        val existing = store.readTasks().firstOrNull {
            it.id.equals(taskId, ignoreCase = true) ||
                it.title.equals(taskId, ignoreCase = true) ||
                (taskId.length >= 3 && (it.id.contains(taskId, ignoreCase = true) || it.title.contains(taskId, ignoreCase = true)))
        } ?: return "No existe la tarea \"$taskId\"."

        var plan = AutonomousTaskPlanner.decode(existing.planJson)
            ?: AutonomousTaskPlanner.generatePlan(
                goal = existing.title,
                description = existing.description,
                explicitAcceptance = existing.acceptance,
            )

        return when (action.lowercase()) {
            "view" -> buildString {
                appendLine(AutonomousTaskPlanner.formatCompact(plan))
                val runnable = AutonomousTaskPlanner.nextRunnableSubtasks(plan)
                if (runnable.isNotEmpty()) {
                    appendLine("Siguientes ejecutables: ${runnable.joinToString { "${it.id} (${it.title})" }}")
                }
            }.trim()

            "update_subtask" -> {
                if (subtaskId.isBlank()) return "Falta subtask_id para actualizar la subtarea."
                val stStatus = when (statusRaw.lowercase()) {
                    "in_progress", "doing" -> SubtaskStatus.IN_PROGRESS
                    "done", "completed" -> SubtaskStatus.DONE
                    "blocked" -> SubtaskStatus.BLOCKED
                    "skipped" -> SubtaskStatus.SKIPPED
                    else -> SubtaskStatus.PENDING
                }
                if (stStatus == SubtaskStatus.DONE && evidence.isBlank()) {
                    return "No puedo marcar '$subtaskId' como completada sin evidencia verificable en el parámetro 'evidence'."
                }
                plan = AutonomousTaskPlanner.updateSubtask(
                    plan = plan,
                    subtaskId = subtaskId,
                    status = stStatus,
                    evidence = evidence,
                    summary = summary,
                    blockerReason = blockerReason,
                )
                val report = AutonomousTaskPlanner.verifyCompletion(plan)
                val nextTaskStatus = when {
                    report.verified -> "done"
                    plan.isBlocked() -> "blocked"
                    else -> "doing"
                }
                store.updateTask(
                    id = existing.id,
                    status = nextTaskStatus,
                    note = "$subtaskId → ${stStatus.labelEs}" + if (evidence.isNotBlank()) " ($evidence)" else "",
                    planJson = AutonomousTaskPlanner.encode(plan.copy(verified = report.verified)),
                    blockerReason = plan.blockerSummary,
                    verified = report.verified,
                )
                buildString {
                    appendLine("Subtarea $subtaskId actualizada → ${stStatus.labelEs}.")
                    appendLine(report.summary)
                }.trim()
            }

            "revise" -> {
                val added = if (addTitle.isNotBlank()) {
                    val stage = when (addStageRaw.lowercase()) {
                        "analysis" -> PlanStage.ANALYSIS
                        "preparation" -> PlanStage.PREPARATION
                        "verification" -> PlanStage.VERIFICATION
                        "delivery" -> PlanStage.DELIVERY
                        else -> PlanStage.EXECUTION
                    }
                    listOf(
                        PlanSubtask(
                            id = "s_v${plan.version + 1}_${System.currentTimeMillis() % 1000}",
                            title = addTitle.trim(),
                            stage = stage,
                            essential = true,
                            requiredTool = addTool.trim(),
                            acceptanceCriteria = "Evidencia verificable registrada para: ${addTitle.trim()}",
                        ),
                    )
                } else emptyList()
                val skips = if (skipSubtaskId.isNotBlank()) setOf(skipSubtaskId.trim()) else emptySet()
                val revisedRes = AutonomousTaskPlanner.revisePlan(
                    plan = plan,
                    reason = reason.ifBlank { "Adaptación dinámica durante la ejecución" },
                    addSubtasks = added,
                    markSkippedIds = skips,
                )
                val revised = revisedRes.getOrElse { err ->
                    return "Revisión rechazada: ${err.message}"
                }
                store.updateTask(
                    id = existing.id,
                    note = "Plan revisado a v${revised.version}: ${reason.ifBlank { "ajuste dinámico" }}",
                    planJson = AutonomousTaskPlanner.encode(revised),
                    verified = false,
                )
                "Plan actualizado a v${revised.version} (objetivo original preservado):\n${AutonomousTaskPlanner.formatCompact(revised)}"
            }

            "verify" -> {
                val report = AutonomousTaskPlanner.verifyCompletion(plan)
                store.updateTask(
                    id = existing.id,
                    status = if (report.verified) "done" else if (plan.isBlocked()) "blocked" else "doing",
                    planJson = AutonomousTaskPlanner.encode(plan.copy(verified = report.verified)),
                    blockerReason = report.blockers.joinToString("; "),
                    verified = report.verified,
                )
                buildString {
                    appendLine(report.summary)
                    if (report.pendingSubtasks.isNotEmpty()) appendLine("Pendientes: ${report.pendingSubtasks.joinToString("; ")}")
                    if (report.missingEvidence.isNotEmpty()) appendLine("Sin evidencia: ${report.missingEvidence.joinToString("; ")}")
                    if (report.blockers.isNotEmpty()) appendLine("Bloqueos: ${report.blockers.joinToString("; ")}")
                }.trim()
            }

            else -> "Acción desconocida '$action'. Usa view, update_subtask, revise o verify."
        }
    }

    companion object {
        fun fastToolSubsetNames(userText: String): Set<String> {
            val lower = userText.lowercase()
            return buildSet {
                addAll(
                    listOf(
                        "web_search", "tasks_create", "tasks_list", "tasks_plan", "memory_write", "memory_read",
                        "location_now", "android_action", "device_action", "sleep_consolidate",
                        "vision_look", "agent_launch", "agent_cluster", "agent_status", "agent_list",
                    ),
                )
                if ("avatar" in lower) addAll(listOf("avatar_list", "avatar_set", "avatar_search", "avatar_diagnose", "avatar_adapt"))
                if ("pose" in lower) addAll(listOf("pose_list", "pose_set"))
                if ("correo" in lower || "gmail" in lower) addAll(listOf("email_action", "gmail_login"))
                if ("video" in lower || "youtube" in lower || "músic" in lower || "music" in lower ||
                    "canción" in lower || "cancion" in lower || "reproduc" in lower || "ponme" in lower ||
                    "pon " in lower || "ponga" in lower || "lofi" in lower || "lofy" in lower ||
                    "remix" in lower || "slowed" in lower || "tema" in lower || "audio" in lower || "escuch" in lower
                ) {
                    addAll(listOf("video_play", "video_control"))
                }
                val mentionsActiveSender = NotificationBridgeRepository.notifications.value.any { n ->
                    val s = n.sender.trim().lowercase()
                    val conv = n.conversationTitle.trim().lowercase()
                    (s.length >= 3 && s in lower) || (conv.length >= 3 && conv in lower)
                }
                val hasMessagingHint =
                    mentionsActiveSender ||
                        listOf(
                            "notific", "whatsapp", "whats", "wsp", "wpp", "wasap", "wasapp",
                            "guasap", "guasa", "whatsap", "whatssap", "telegram", "signal",
                            "discord", "instagram", "messenger", "facebook", "tiktok", "twitter",
                            "youtube", "comentario", "linkedin", "threads", "bluesky", "reddit",
                            "slack", "teams", "sms", "outlook", "mensaje", "inbox", "responde",
                            "responder", "contesta", "contestar", "dile", "diles", "mandale",
                            "mándale", "manda ", "enviale", "envíale", "envia ", "escribele",
                            "escríbele", "ponle", "avisale", "avísale", "chat", "bandeja",
                            "me escribio", "me escribió", "me dijo", "quien me", "quién me",
                            "ultimo mensaje", "último mensaje", "tengo mensaje", "hay mensaje",
                        ).any { it in lower } ||
                        Regex("\\b(en x|a x|de x|por x|dm|dms|wa|tg|tt|yt|ig|fb)\\b").containsMatchIn(lower)
                if (hasMessagingHint) {
                    addAll(listOf("notifications_list", "notifications_reply", "notifications_action"))
                }
                if ("enjambre" in lower || "swarm" in lower || "bloque" in lower || "mur cercano" in lower ||
                    "otro mur" in lower || "par cercano" in lower || "presentar" in lower ||
                    "introduc" in lower || "relacion" in lower || "confianza" in lower
                ) {
                    addAll(listOf("swarm_peers", "swarm_peer_action", "swarm_block", "circle_board"))
                }
                if ("oportunidad" in lower || "trabajo" in lower || "empleo" in lower || "laboral" in lower ||
                    "tablón" in lower || "tablon" in lower || "anuncio" in lower || "círculo" in lower ||
                    "circulo" in lower || "networking" in lower || "perfil" in lower || "servicio" in lower ||
                    "contacto" in lower || "directorio" in lower || "descubr" in lower
                ) {
                    add("circle_board")
                }
                if ("pantalla" in lower || "screen" in lower || "captura" in lower || "manos" in lower ||
                    "que ves" in lower || "qué ves" in lower || "que hay" in lower || "qué hay" in lower || "toca " in lower
                ) {
                    addAll(listOf("screen_look", "hands_screen", "hands_act", "hands_task"))
                }
                if ("actualiz" in lower || "versión" in lower || "version" in lower ||
                    "github" in lower || "update" in lower
                ) {
                    add("github_update_check")
                }
                if ("espacio" in lower || "almacenamiento" in lower || "disco" in lower ||
                    "memoria llena" in lower || "compact" in lower || "limpi" in lower ||
                    "resum" in lower || "optimiz" in lower || "peso" in lower || "storage" in lower
                ) {
                    addAll(listOf("storage_status", "storage_compact"))
                }
                if (listOf(
                        "ajust", "configur", "bater", "recurs", "ahorr", "consumo", "calient",
                        "lento", "lenta", "traba", "ram", "rendimiento", "subt", "letra",
                        "pequeñ", "grande", "despacio", "rápid", "rapid", "fácil", "facil",
                        "sencill", "ayuda", "autogest", "accesib", "silencio", "no molest",
                        "mayor", "abuel", "optimiz", "voz",
                    ).any { it in lower }
                ) {
                    add("mur_settings")
                }
                if (listOf(
                        "herramienta", "automatiz", "repetit", "atajo", "macro", "workflow", "tool",
                        "custom_", "crea herramienta", "elimina herramienta", "listar herramientas",
                    ).any { it in lower }
                ) {
                    addAll(listOf("custom_tool_create", "custom_tool_list", "custom_tool_delete"))
                }
                if (listOf(
                        "presentación", "presentacion", "diapositiv", "slides", "deck", "ppt", "powerpoint",
                    ).any { it in lower }
                ) {
                    addAll(listOf("presentation_generate", "presentation_mode"))
                }
                if (listOf(
                        "plan", "subtarea", "avance", "verificar", "pendiente", "bloqueo", "completar",
                    ).any { it in lower }
                ) {
                    addAll(listOf("tasks_plan", "tasks_update"))
                }
            }
        }
    }
}
