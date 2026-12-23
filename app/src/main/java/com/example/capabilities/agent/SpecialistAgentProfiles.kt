package com.example.capabilities.agent

import com.example.capabilities.memory.LocalHybridRetriever
import kotlinx.serialization.Serializable

/**
 * Dominios de agentes especializados pre-creados de MUR.
 * Cada dominio declara un prompt mínimo, un subconjunto estricto de herramientas
 * y qué bloques dinámicos del contexto realmente necesita para responder rápido.
 */
@Serializable
enum class AgentDomain(val id: String, val labelEs: String) {
    FAST_CHAT("fast_chat", "Conversación rápida"),
    MESSAGING("messaging", "Notificaciones y mensajería"),
    MEMORY_TASKS("memory_tasks", "Memoria, agenda y tareas"),
    RESEARCH("research", "Investigación web"),
    BROWSER_MEDIA("browser_media", "Navegador y multimedia"),
    CODE_PC("code_pc", "Código, PC y SSH"),
    DOCUMENTS("documents", "Redacción y documentos"),
    PRESENTATIONS("presentations", "Presentaciones"),
    SWARM_NETWORK("swarm_network", "Enjambre y red"),
    DEVICE_SELFCARE("device_selfcare", "Dispositivo, cuerpo y autogestión");
}

/**
 * Ficha declarativa pre-construida de un especialista.
 */
data class SpecialistAgentProfile(
    val domain: AgentDomain,
    val subAgentRole: SubAgentRole,
    val routingKeywords: String,
    val promptGuide: String,
    val allowedToolNames: Set<String>,
    val preferredTier: TaskComplexityTier,
    val needsMemory: Boolean = false,
    val needsNotifications: Boolean = false,
    val needsSkills: Boolean = false,
    val needsPoses: Boolean = false,
    val needsPcState: Boolean = false,
    val needsSwarm: Boolean = false,
    val needsVisual: Boolean = false,
    val includeCustomTools: Boolean = false,
    val includeMcpTools: Boolean = false,
    val dynamicCharBudget: Int = 3_200,
)

/**
 * Plan de enrutamiento calculado UNA SOLA VEZ por turno antes de llamar a ningún modelo.
 */
data class TurnRoutingPlan(
    val primaryDomain: AgentDomain,
    val secondaryDomains: List<AgentDomain> = emptyList(),
    val assessment: ComplexityAssessment,
    val requireTools: Boolean,
    val isCasualFastChat: Boolean,
    val reason: String,
    val scopedToolNames: Set<String>,
    val promptGuides: List<String>,
    val needsMemory: Boolean,
    val needsNotifications: Boolean,
    val needsSkills: Boolean,
    val needsPoses: Boolean,
    val needsPcState: Boolean,
    val needsSwarm: Boolean,
    val needsVisual: Boolean,
    val includeCustomTools: Boolean,
    val includeMcpTools: Boolean,
    val dynamicCharBudget: Int,
) {
    val activeDomains: List<AgentDomain>
        get() = listOf(primaryDomain) + secondaryDomains
}

/**
 * Catálogo estático de especialistas pre-creados + enrutador determinista de una sola pasada (< 1 ms).
 */
object SpecialistRouter {

    private val GREETING_ONLY_REGEX = Regex(
        "^(?:hola|holi|buenas(?:\\s+(?:dias|tardes|noches))?|hey|que\\s+tal|como\\s+estas|como\\s+vas|todo\\s+bien|gracias|muchas\\s+gracias|ok|vale|listo|perfecto|genial|adios|chao|hasta\\s+luego|te\\s+quiero|buen\\s+dia)(?:\\s+(?:hola|holi|buenas(?:\\s+(?:dias|tardes|noches))?|hey|que\\s+tal|como\\s+estas|como\\s+vas|todo\\s+bien|gracias|muchas\\s+gracias|mur|amiga|amigo|todo|bien)){0,2}$",
    )

    val PROFILES: Map<AgentDomain, SpecialistAgentProfile> = listOf(
        SpecialistAgentProfile(
            domain = AgentDomain.FAST_CHAT,
            subAgentRole = SubAgentRole.GENERAL,
            routingKeywords = "hola buenas saludo charla opinion como estas gracias chao adios",
            promptGuide = "Conversación directa y natural en 1 a 3 frases; sin herramientas ni rodeos.",
            allowedToolNames = emptySet(),
            preferredTier = TaskComplexityTier.FAST,
            dynamicCharBudget = 1_500,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.MESSAGING,
            subAgentRole = SubAgentRole.MESSAGING,
            routingKeywords = "notificacion notificaciones whatsapp wsp wasap wpp telegram signal discord instagram messenger facebook tiktok twitter threads bluesky reddit slack teams sms outlook gmail correo email mensaje mensajes chat bandeja inbox responde responder contesta contestar dile mandale enviale escribele avisale ultimo mensaje quien me escribio me dijo comentario",
            promptGuide = "Mensajería: consulta `notifications_list` si falta el aviso, usa `notifications_reply` directo si dictaron respuesta (Sentinel pide permiso), y `email_action`/`gmail_login` para correo. Nunca envíes a terceros sin texto indicado.",
            allowedToolNames = setOf(
                "notifications_list", "notifications_reply", "notifications_action", "notifications_rule",
                "email_action", "gmail_login", "user_learn", "android_action",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsMemory = true,
            needsNotifications = true,
            dynamicCharBudget = 3_600,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.MEMORY_TASKS,
            subAgentRole = SubAgentRole.GENERAL,
            routingKeywords = "tarea tareas pendiente pendientes plan subtarea recuerda recordar memoria apunta anota guarda preferencia gusto alma soul user identidad quien soy cumpleanos rutina programa automatiza skill habilidad crear skill",
            promptGuide = "Memoria y tareas: usa `tasks_create`/`tasks_list`/`tasks_update`/`tasks_plan` (prohibido marcar hecha sin verificar criterios), `memory_write`/`memory_read`/`memory_doc`, `user_learn`, `identity_*` o `*_skill` según corresponda.",
            allowedToolNames = setOf(
                "tasks_create", "tasks_list", "tasks_update", "tasks_plan",
                "memory_write", "memory_read", "memory_doc", "user_learn", "user_profile_read",
                "identity_read", "identity_update", "create_skill", "update_skill", "delete_skill", "run_skill",
                "sleep_consolidate", "custom_tool_list", "custom_tool_create", "custom_tool_delete",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsMemory = true,
            needsSkills = true,
            includeCustomTools = true,
            dynamicCharBudget = 3_600,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.RESEARCH,
            subAgentRole = SubAgentRole.RESEARCHER,
            routingKeywords = "busca buscar investiga investigar averigua consulta google web internet url pagina noticia noticias precio precios clima dolar moneda compara opciones fuentes ultimo ayer actual",
            promptGuide = "Investigación: usa `web_search` para hechos actuales y `web_fetch` para leer una URL completa. No uses `web_search` si piden reproducir música/video.",
            allowedToolNames = setOf(
                "web_search", "web_fetch", "location_now", "memory_write", "agent_launch", "agent_status",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsMemory = true,
            includeMcpTools = true,
            dynamicCharBudget = 3_000,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.BROWSER_MEDIA,
            subAgentRole = SubAgentRole.MEDIA,
            routingKeywords = "video youtube cancion musica lofi lofy tema rola remix slowed acoustic playlist reproducir reproduce pon ponme ponga escuchar pausa pausar salta anuncio silencia mute unmute navegador browser abre web click scroll handover",
            promptGuide = "Multimedia/Navegador: para reproducir video o música llama UNA SOLA VEZ a `video_play(url_or_query=...)` (prohibido usar `web_search`/`browser_open` antes). Controla con `video_control`. Para webs generales usa `browser_open`/`browser_interact`/`browser_handover`.",
            allowedToolNames = setOf(
                "video_play", "video_control", "browser_open", "browser_interact", "browser_handover", "browser_status",
                "web_fetch",
            ),
            preferredTier = TaskComplexityTier.FAST,
            dynamicCharBudget = 2_200,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.CODE_PC,
            subAgentRole = SubAgentRole.CODER,
            routingKeywords = "codigo script programa programar bug error debug depura javascript js python py node bash shell ssh linux termux pc archivo archivos carpeta workspace compila ejecuta corre instala opencode git api json html css kotlin subagente sub-agente agente cluster en paralelo modelo modelos catalogo herramienta custom automatizar",
            promptGuide = "PC y código: escribe en disco con `pc_file`, ejecuta y verifica con `pc_run`/`pc_ssh`/`pc_machines`, abre con `pc_open`. Para tareas largas lanza `agent_launch`/`agent_cluster` sin bloquear la charla. Usa `custom_tool_create` para automatizaciones repetitivas.",
            allowedToolNames = setOf(
                "pc_file", "pc_run", "pc_open", "pc_machines", "pc_ssh", "pc_install",
                "create_program", "list_programs", "run_program",
                "custom_tool_create", "custom_tool_list", "custom_tool_delete",
                "agent_launch", "agent_cluster", "agent_list", "agent_status", "agent_cancel",
                "agent_send", "agent_report", "agent_mailbox",
                "model_catalog", "model_resync", "model_classify", "model_delegate", "model_health",
                "web_search", "web_fetch", "tasks_create", "tasks_update",
            ),
            preferredTier = TaskComplexityTier.COMPLEX,
            needsPcState = true,
            needsSkills = true,
            includeCustomTools = true,
            includeMcpTools = true,
            dynamicCharBudget = 4_000,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.DOCUMENTS,
            subAgentRole = SubAgentRole.WRITER,
            routingKeywords = "documento documentos pdf docx word informe reporte carta contrato propuesta ensayo resumen ejecutivo redacta redactar adjunto plantilla markdown",
            promptGuide = "Documentos: genera `.docx` o `.pdf` reales con `pc_doc` (Markdown con títulos, listas y negritas), respeta reglas de documentos memorizadas y abre la ventana PC con `pc_open`.",
            allowedToolNames = setOf(
                "pc_doc", "pc_file", "pc_open", "web_search", "web_fetch", "memory_read", "tasks_create", "agent_launch",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsMemory = true,
            needsPcState = true,
            dynamicCharBudget = 3_400,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.PRESENTATIONS,
            subAgentRole = SubAgentRole.PRESENTER,
            routingKeywords = "presentacion presentaciones diapositiva diapositivas slides ppt pptx proyecta proyectar lamina laminas deck exponer",
            promptGuide = "Presentaciones: llama a `presentation_generate(title, content, theme_accent, fetch_remote_images)` con diapositivas separadas por `---` (admite `![alt](url)` e `[IMAGEN: descripción]`) para incrustar imágenes reales en Base64 offline. Usa `presentation_mode` para proyectar contenido existente.",
            allowedToolNames = setOf(
                "presentation_generate", "presentation_mode", "web_search", "pc_file", "pc_open",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsPcState = true,
            dynamicCharBudget = 3_000,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.SWARM_NETWORK,
            subAgentRole = SubAgentRole.SWARM,
            routingKeywords = "enjambre swarm mur cercano otro mur par pares peer aprobar revocar bloquear canal tablon circulo networking oportunidad empleo laboral compartir archivo tarjeta export_card import_card sas wifi bluetooth presentar introducir relaciones confianza directorio descubrir cola",
            promptGuide = "Enjambre: usa `swarm_peers`/`swarm_peer_action` (incluye `introduce`, `relationships`, envío con cola offline automática)/`swarm_block` y `circle_board` (incluye `publish_directory`/`discover_directory`). Separa siempre `PAR_MUR`/externos de tu usuario y nunca compartas credenciales ni datos privados sin aprobación.",
            allowedToolNames = setOf(
                "swarm_peers", "swarm_peer_action", "swarm_block", "circle_board", "system_info", "pc_file",
            ),
            preferredTier = TaskComplexityTier.STANDARD,
            needsSwarm = true,
            dynamicCharBudget = 3_800,
        ),
        SpecialistAgentProfile(
            domain = AgentDomain.DEVICE_SELFCARE,
            subAgentRole = SubAgentRole.SYSTEM,
            routingKeywords = "volumen brillo linterna app abrir aplicacion mapa maps calendario alarma temporizador llamar telefono bateria espacio almacenamiento lento calienta ahorro lectura facil subtitulos ajustar ajustes settings github actualizar version pantalla captura manos toca camara que ves mirame avatar cuerpo vrm glb pose poses gesto diagnostico",
            promptGuide = "Dispositivo/Cuerpo: usa `device_action`, `android_action`, `mur_settings` (sin jerga técnica ni desactivar Sentinel), `screen_look`/`hands_*` para ver/operar pantalla, `vision_look` para cámara, `avatar_*` y `pose_*` para tu cuerpo.",
            allowedToolNames = setOf(
                "device_action", "android_action", "system_info", "location_now", "mur_settings",
                "screen_look", "hands_screen", "hands_act", "hands_task",
                "vision_look", "avatar_list", "avatar_set", "avatar_load", "avatar_search", "avatar_details", "avatar_diagnose", "avatar_adapt",
                "pose_set", "pose_save", "pose_list", "pose_edit", "pose_delete", "pose_learn_from_url", "pose_learn_from_pc",
                "github_update_check", "sleep_consolidate",
            ),
            preferredTier = TaskComplexityTier.FAST,
            needsPoses = true,
            needsVisual = true,
            dynamicCharBudget = 3_000,
        ),
    ).associateBy { it.domain }

    /**
     * Enruta un turno de MUR UNA SOLA VEZ (< 1 ms, 0 tokens, 0 llamadas de red).
     */
    fun routeOnce(
        userText: String,
        origin: TurnOrigin = TurnOrigin.USER,
        activeSenders: List<String> = emptyList(),
        hasPendingNotificationOffer: Boolean = false,
        forceAllTools: Boolean = false,
    ): TurnRoutingPlan {
        val clean = userText.trim()
        val norm = LocalHybridRetriever.normalize(clean)
        val wordCount = norm.split(' ').count { it.isNotBlank() }

        // 1. Eventos del enjambre / pares / sub-agentes tienen dominio inmediato.
        val isSwarmEvent = clean.startsWith("[MENSAJE ENTRANTE DE OTRO MUR", ignoreCase = true) ||
            clean.startsWith("[CONVERSACIÓN AUTÓNOMA", ignoreCase = true) ||
            clean.startsWith("[INICIO DE CONVERSACIÓN", ignoreCase = true)
        val isAgentEval = origin == TurnOrigin.AGENT ||
            clean.startsWith("[MENSAJE DE AGENTE", ignoreCase = true)

        if (isSwarmEvent) {
            val profile = PROFILES.getValue(AgentDomain.SWARM_NETWORK)
            val assessment = ComplexityClassifier.classify(clean, explicitRole = SubAgentRole.SWARM)
            return buildPlan(profile, emptyList(), assessment, requireTools = true, isCasual = false, reason = "Evento de enjambre → ${profile.domain.labelEs}")
        }
        if (isAgentEval) {
            val profile = PROFILES.getValue(AgentDomain.CODE_PC)
            val baseAssessment = ComplexityClassifier.classify(clean, explicitRole = SubAgentRole.CODER)
            val assessment = if (baseAssessment.tier == TaskComplexityTier.FAST) {
                baseAssessment.copy(tier = TaskComplexityTier.STANDARD)
            } else baseAssessment
            return buildPlan(profile, listOf(PROFILES.getValue(AgentDomain.MEMORY_TASKS)), assessment, requireTools = true, isCasual = false, reason = "Evaluación de sub-agente → ${profile.domain.labelEs}")
        }

        // 2. Saludo o frase social corta (sin petición de acción).
        val hasActionCue = ActionGroundingVerifier.looksLikeActionRequest(clean)
        if (!forceAllTools && !hasPendingNotificationOffer && GREETING_ONLY_REGEX.matches(norm)) {
            val fastProfile = PROFILES.getValue(AgentDomain.FAST_CHAT)
            val assessment = ComplexityAssessment(
                tier = TaskComplexityTier.FAST,
                reason = "Saludo o interacción social breve",
                suggestedRole = SubAgentRole.GENERAL,
                needsSwarm = false,
            )
            return buildPlan(fastProfile, emptyList(), assessment, requireTools = false, isCasual = true, reason = "Fast-path saludo (0 tools, contexto mínimo)")
        }

        // 3. Puntuación determinista + BM25/trigramas sobre los 9 especialistas con dominio.
        val domainProfiles = PROFILES.values.filterNot { it.domain == AgentDomain.FAST_CHAT }
        val ranked = LocalHybridRetriever.rank(
            query = clean,
            items = domainProfiles,
            textOf = { it.routingKeywords },
            limit = 3,
            minScore = 0.65,
        ).toMutableList()

        // Señales fuertes explícitas (no dependen de IDF de palabras raras).
        val boosts = LinkedHashMap<AgentDomain, Double>()
        fun addBoost(domain: AgentDomain, amount: Double) {
            boosts[domain] = (boosts[domain] ?: 0.0) + amount
        }

        if (ActionGroundingVerifier.wantsVideoPlayback(clean) ||
            listOf("youtube", "lofi", "lofy", "pausa", "skip", "anuncio", "browser", "navegador").any { it in norm }
        ) {
            addBoost(AgentDomain.BROWSER_MEDIA, 6.0)
        }
        val mentionsActiveSender = activeSenders.any { s ->
            val sn = LocalHybridRetriever.normalize(s)
            sn.length >= 3 && sn in norm
        }
        if (hasPendingNotificationOffer || mentionsActiveSender ||
            listOf("whatsapp", "wsp", "wasap", "wpp", "telegram", "notific", "gmail", "correo", "ultimo mensaje", "responde a ", "contesta ", "dile a ").any { it in norm }
        ) {
            addBoost(AgentDomain.MESSAGING, 5.5)
        }
        if (listOf("presentacion", "diapositiva", "slides", "ppt", "proyecta").any { it in norm }) {
            addBoost(AgentDomain.PRESENTATIONS, 6.0)
        }
        if (listOf("pdf", "docx", "word", "informe", "contrato", "redacta").any { it in norm }) {
            addBoost(AgentDomain.DOCUMENTS, 4.5)
        }
        if (listOf("enjambre", "swarm", "tablon", "circulo", "otro mur", "mur cercano", "networking").any { it in norm }) {
            addBoost(AgentDomain.SWARM_NETWORK, 5.5)
        }
        if (listOf("codigo", "script", "programa", "python", "javascript", "termux", "ssh", "linux", "subagente", "cluster", "pc ").any { it in norm }) {
            addBoost(AgentDomain.CODE_PC, 4.5)
        }
        if (listOf("tarea", "pendiente", "recuerda", "memoria", "apunta", "anota", "skill", "soul", "user.md").any { it in norm }) {
            addBoost(AgentDomain.MEMORY_TASKS, 4.0)
        }
        if (listOf("busca", "investiga", "averigua", "noticias", "clima", "dolar", "precio", "moneda").any { it in norm } &&
            !ActionGroundingVerifier.wantsVideoPlayback(clean)
        ) {
            addBoost(AgentDomain.RESEARCH, 4.0)
        }
        if (listOf("volumen", "brillo", "linterna", "temporizador", "alarma", "mapa", "calendario", "avatar", "pose", "pantalla", "captura", "camara", "que ves", "bateria", "lectura facil").any { it in norm }) {
            addBoost(AgentDomain.DEVICE_SELFCARE, 4.5)
        }

        val combinedScores = LinkedHashMap<AgentDomain, Double>()
        ranked.forEach { r -> combinedScores[r.item.domain] = r.score }
        boosts.forEach { (dom, b) -> combinedScores[dom] = (combinedScores[dom] ?: 0.0) + b }

        val orderedDomains = combinedScores.entries
            .sortedByDescending { it.value }
            .map { PROFILES.getValue(it.key) }

        if (orderedDomains.isEmpty() && !hasActionCue && !forceAllTools) {
            val fastProfile = PROFILES.getValue(AgentDomain.FAST_CHAT)
            val tier = if (wordCount >= 18) TaskComplexityTier.STANDARD else TaskComplexityTier.FAST
            val assessment = ComplexityAssessment(
                tier = tier,
                reason = "Conversación libre sin herramientas",
                suggestedRole = SubAgentRole.GENERAL,
                needsSwarm = false,
            )
            return buildPlan(fastProfile, emptyList(), assessment, requireTools = false, isCasual = true, reason = "Fast-path charla (0 tools)")
        }

        val primary = orderedDomains.firstOrNull() ?: PROFILES.getValue(AgentDomain.MEMORY_TASKS)
        val primaryScore = combinedScores[primary.domain] ?: 0.0
        val secondaries = orderedDomains
            .drop(1)
            .filter { (combinedScores[it.domain] ?: 0.0) >= maxOf(2.4, primaryScore * 0.55) }
            .take(2)

        val baseAssessment = ComplexityClassifier.classify(clean, explicitRole = primary.subAgentRole)
        val effectiveTier = when {
            primary.domain == AgentDomain.BROWSER_MEDIA && ActionGroundingVerifier.wantsVideoPlayback(clean) && wordCount <= 12 ->
                TaskComplexityTier.FAST
            baseAssessment.tier == TaskComplexityTier.FAST && !forceAllTools &&
                primary.preferredTier == TaskComplexityTier.COMPLEX && wordCount >= 10 ->
                TaskComplexityTier.STANDARD
            else -> baseAssessment.tier
        }
        val assessment = baseAssessment.copy(tier = effectiveTier, suggestedRole = primary.subAgentRole)
        val requireTools = forceAllTools || hasActionCue || primary.allowedToolNames.isNotEmpty()
        val domainListLabel = (listOf(primary) + secondaries).joinToString("+") { it.domain.labelEs }

        return buildPlan(
            primary = primary,
            secondaries = secondaries,
            assessment = assessment,
            requireTools = requireTools,
            isCasual = false,
            reason = "Especialista $domainListLabel · ${effectiveTier.labelEs}",
        )
    }

    private fun buildPlan(
        primary: SpecialistAgentProfile,
        secondaries: List<SpecialistAgentProfile>,
        assessment: ComplexityAssessment,
        requireTools: Boolean,
        isCasual: Boolean,
        reason: String,
    ): TurnRoutingPlan {
        val all = listOf(primary) + secondaries
        val tools = LinkedHashSet<String>()
        all.forEach { tools.addAll(it.allowedToolNames) }
        return TurnRoutingPlan(
            primaryDomain = primary.domain,
            secondaryDomains = secondaries.map { it.domain },
            assessment = assessment,
            requireTools = requireTools,
            isCasualFastChat = isCasual,
            reason = reason,
            scopedToolNames = tools,
            promptGuides = all.map { it.promptGuide }.distinct(),
            needsMemory = all.any { it.needsMemory },
            needsNotifications = all.any { it.needsNotifications },
            needsSkills = all.any { it.needsSkills },
            needsPoses = all.any { it.needsPoses },
            needsPcState = all.any { it.needsPcState },
            needsSwarm = all.any { it.needsSwarm },
            needsVisual = all.any { it.needsVisual },
            includeCustomTools = all.any { it.includeCustomTools },
            includeMcpTools = all.any { it.includeMcpTools },
            dynamicCharBudget = all.maxOf { it.dynamicCharBudget },
        )
    }

    fun profileForRole(role: SubAgentRole): SpecialistAgentProfile =
        PROFILES.values.firstOrNull { it.subAgentRole == role } ?: PROFILES.getValue(AgentDomain.CODE_PC)
}
