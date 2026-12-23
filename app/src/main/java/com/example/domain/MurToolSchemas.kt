package com.example.domain

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared OpenAI JSON Schema tool definitions mirroring [MurTools.functionDeclarations] so both
 * Gemini AI Logic and external OpenAI-compatible models (e.g. NVIDIA NIM) receive identical tools.
 */
object MurToolSchemas {

    private data class ParamDef(
        val name: String,
        val type: String,
        val description: String,
        val enumValues: List<String>? = null,
        val required: Boolean = true,
    )

    private data class ToolDef(
        val name: String,
        val description: String,
        val params: List<ParamDef>,
    )

    private val definitions = listOf(
        ToolDef(
            name = "web_search",
            description = "Busca información actualizada en internet usando Google Search en vivo y devuelve hechos, fechas y fuentes verificadas.",
            params = listOf(ParamDef("query", "string", "Consulta clara o URL específica a investigar.")),
        ),
        ToolDef(
            name = "web_fetch",
            description = "Lee rápidamente el texto principal y enlaces de una URL pública sin abrirla visualmente.",
            params = listOf(ParamDef("url", "string", "URL completa (https://...).")),
        ),
        ToolDef(
            name = "browser_open",
            description = "Abre una página web o búsqueda general en el navegador en vivo durante la videollamada para leerla o interactuar. (Para reproducir YouTube, videos o música usa SIEMPRE video_play en una sola llamada, NO browser_open).",
            params = listOf(ParamDef("url_or_query", "string", "URL completa o término de búsqueda para abrir en el navegador.")),
        ),
        ToolDef(
            name = "browser_interact",
            description = "Interactúa con la página actualmente abierta en tu navegador: hacer clic, escribir en formularios, enviar, desplazar, retroceder, leer o cerrar.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Acción real sobre la página abierta.",
                    enumValues = listOf("click", "type", "submit", "scroll_down", "scroll_up", "back", "read", "close"),
                ),
                ParamDef("target", "string", "Texto visible o selector CSS del botón, enlace o campo.", required = false),
                ParamDef("value", "string", "Texto a escribir cuando action sea type.", required = false),
            ),
        ),
        ToolDef(
            name = "browser_status",
            description = "Estado EN VIVO de tu navegador real: abierto o cerrado, dónde se muestra (tu estudio o la hoja de la persona), qué página carga, si está cargando, si la persona tiene el control (hand_over) y si el video o el correo están activos. Úsalo antes de interactuar si dudas del estado.",
            params = emptyList(),
        ),
        ToolDef(
            name = "browser_handover",
            description = "Entrega el control de la página abierta a la persona para que ella misma escriba (login, CAPTCHA, pago o datos sensibles). MUR espera su señal; nunca pidas contraseñas en el chat.",
            params = listOf(
                ParamDef("reason", "string", "Motivo breve en español para la tarjeta de 'tu turno'."),
            ),
        ),
        ToolDef(
            name = "android_action",
            description = "Ejecuta acciones reales en el teléfono: abrir enlace en navegador externo, buscar lugar en Google Maps, preparar correo, compartir texto, agendar evento de calendario, marcar teléfono o iniciar temporizador.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Tipo de acción en Android.",
                    enumValues = listOf("open_url", "maps", "email", "share", "calendar", "dial", "timer"),
                ),
                ParamDef("target", "string", "URL, lugar/dirección, correo destino, número de teléfono o segundos del temporizador."),
                ParamDef("title", "string", "Asunto o título del evento/temporizador.", required = false),
                ParamDef("body", "string", "Texto o descripción adicional.", required = false),
            ),
        ),
        ToolDef(
            name = "system_info",
            description = "Lee datos reales de este dispositivo Android: sistema operativo, modelo, procesador, memoria RAM, tiempo encendido e IPs locales.",
            params = listOf(
                ParamDef(
                    "include",
                    "string",
                    "Qué datos consultar. Por defecto todo.",
                    enumValues = listOf("todo", "sistema", "red"),
                    required = false,
                ),
            ),
        ),
        ToolDef(
            name = "tasks_create",
            description = "Crea una tarea pendiente para organizar y ejecutar un encargo de la persona.",
            params = listOf(
                ParamDef("title", "string", "Título accionable."),
                ParamDef("description", "string", "Contexto y pasos.", required = false),
                ParamDef("acceptance", "string", "Cómo se sabe que está terminada.", required = false),
                ParamDef("auto", "boolean", "true si se puede retomar automáticamente.", required = false),
            ),
        ),
        ToolDef(
            name = "tasks_list",
            description = "Lista las tareas pendientes y recientes.",
            params = listOf(
                ParamDef("status", "string", "Filtra por estado: todo, doing, done.", required = false),
            ),
        ),
        ToolDef(
            name = "tasks_update",
            description = "Actualiza el estado de una tarea existente y deja una nota. Si tiene plan activo, bloquea el cierre 'done' hasta verificar evidencia de todos los hitos esenciales.",
            params = listOf(
                ParamDef("id", "string", "Id de la tarea."),
                ParamDef("status", "string", "todo, doing, blocked o done.", required = false),
                ParamDef("note", "string", "Qué se avanzó o evidencia.", required = false),
                ParamDef("blocker_reason", "string", "Motivo del bloqueo cuando status sea blocked.", required = false),
            ),
        ),
        ToolDef(
            name = "tasks_plan",
            description = "Consulta, adapta dinámicamente, actualiza subtareas con evidencia o verifica el cumplimiento real del plan autónomo de una tarea.",
            params = listOf(
                ParamDef("id", "string", "Id de la tarea."),
                ParamDef("action", "string", "Acción sobre el plan.", enumValues = listOf("view", "update_subtask", "revise", "verify")),
                ParamDef("subtask_id", "string", "Id de la subtarea (para update_subtask o skip en revise).", required = false),
                ParamDef("status", "string", "Nuevo estado de la subtarea.", required = false, enumValues = listOf("pending", "in_progress", "done", "blocked", "skipped")),
                ParamDef("evidence", "string", "Evidencia real verificada (ruta de archivo, resultado o prueba).", required = false),
                ParamDef("summary", "string", "Resumen breve del avance de la subtarea.", required = false),
                ParamDef("blocker_reason", "string", "Motivo del bloqueo si aplica.", required = false),
                ParamDef("reason", "string", "Motivo de la revisión adaptativa del plan (para revise).", required = false),
                ParamDef("add_title", "string", "Título de una nueva subtarea a añadir al plan (para revise).", required = false),
                ParamDef("add_stage", "string", "Etapa de la nueva subtarea.", required = false, enumValues = listOf("analysis", "preparation", "execution", "verification", "delivery")),
                ParamDef("add_tool", "string", "Herramienta sugerida para la nueva subtarea.", required = false),
                ParamDef("skip_subtask_id", "string", "Id de subtarea NO esencial a omitir (para revise).", required = false),
            ),
        ),
        ToolDef(
            name = "memory_write",
            description = "Guarda algo en tu memoria persistente para recordarlo en futuras conversaciones.",
            params = listOf(
                ParamDef("note", "string", "Lo que quieres recordar."),
                ParamDef("topic", "string", "Palabra clave o tema.", required = false),
            ),
        ),
        ToolDef(
            name = "memory_read",
            description = "Lee lo que tienes anotado en tu memoria persistente.",
            params = listOf(
                ParamDef("limit", "integer", "Cantidad de anotaciones a leer.", required = false),
            ),
        ),
        ToolDef(
            name = "memory_doc",
            description = "Lee, anota o reescribe tus documentos de memoria vivos en Markdown: SOUL (quién eres), USER (qué sabes de la persona) y MEMORY (hechos y agenda).",
            params = listOf(
                ParamDef("doc", "string", "Documento a usar.", enumValues = listOf("soul", "user", "memory")),
                ParamDef("action", "string", "read: leer; append: añadir un hecho (no duplica); replace: reescribir completo.", enumValues = listOf("read", "append", "replace")),
                ParamDef("content", "string", "Texto a anotar o a reescribir (para append/replace).", required = false),
                ParamDef("rev", "integer", "Revisión leída previamente (opcional, para replace).", required = false),
            ),
        ),
        ToolDef(
            name = "create_skill",
            description = "Crea una skill nueva para ti misma cuando descubras un flujo útil repetible (investigar, comparar, navegar, resumir, etc.).",
            params = listOf(
                ParamDef("name", "string", "Nombre corto en kebab-case."),
                ParamDef("description", "string", "Qué hace y cuándo usarla."),
                ParamDef("instructions", "string", "Instrucciones paso a paso claras."),
            ),
        ),
        ToolDef(
            name = "update_skill",
            description = "Mejora o actualiza las instrucciones de una skill tuya existente.",
            params = listOf(
                ParamDef("name", "string", "Nombre exacto de la skill."),
                ParamDef("instructions", "string", "Nuevas instrucciones completas."),
                ParamDef("description", "string", "Nueva descripción opcional.", required = false),
            ),
        ),
        ToolDef(
            name = "delete_skill",
            description = "Borra una skill tuya existente. Solo úsalo si la persona lo pide explícitamente.",
            params = listOf(
                ParamDef("name", "string", "Nombre exacto de la skill a borrar."),
            ),
        ),
        ToolDef(
            name = "run_skill",
            description = "Carga una de tus skills existentes y devuelve sus instrucciones completas para seguirla.",
            params = listOf(
                ParamDef("skill", "string", "Nombre exacto de la skill."),
                ParamDef("arguments", "string", "Contexto de lo que hay que hacer.", required = false),
            ),
        ),
        ToolDef(
            name = "pose_set",
            description = "Adopta una pose corporal y expresión facial inmediata (ej: pensando, riendo, cantando, hablando, saludando, agradeciendo, brazos_cruzados o cualquier pose aprendida).",
            params = listOf(
                ParamDef("pose", "string", "Nombre de la pose a adoptar."),
            ),
        ),
        ToolDef(
            name = "pose_save",
            description = "Guarda o aprende una nueva pose corporal y facial para recordarla y reutilizarla de manera recurrente.",
            params = listOf(
                ParamDef("name", "string", "Nombre descriptivo de la pose."),
                ParamDef("bones_json", "string", "JSON con rotaciones de huesos.", required = false),
                ParamDef("morphs_json", "string", "JSON con pesos de blendshapes faciales (0.0 a 1.0).", required = false),
            ),
        ),
        ToolDef(
            name = "pose_list",
            description = "Consulta la lista de poses corporales disponibles y aprendidas en tu repertorio con su frecuencia de uso.",
            params = emptyList(),
        ),
        ToolDef(
            name = "pose_edit",
            description = "Edita o afina una pose existente (rotaciones en radianes acotados de forma segura y morphs faciales 0..1).",
            params = listOf(
                ParamDef("name", "string", "Nombre de la pose a editar."),
                ParamDef("bones_json", "string", "JSON con rotaciones de huesos en radianes (ej. {\"RightArm\":{\"x\":-0.4}}).", required = false),
                ParamDef("morphs_json", "string", "JSON con morphs faciales (0.0 a 1.0).", required = false),
                ParamDef("replace", "boolean", "Si true reemplaza todo el mapa en lugar de fusionar.", required = false),
                ParamDef("apply", "boolean", "Si true la prueba enseguida en el avatar (default true).", required = false),
            ),
        ),
        ToolDef(
            name = "pose_delete",
            description = "Elimina una pose aprendida que no convenga. Las poses base protegidas se restauran a su versión original.",
            params = listOf(
                ParamDef("name", "string", "Nombre de la pose a eliminar o revertir."),
            ),
        ),
        ToolDef(
            name = "pose_learn_from_url",
            description = "Descarga un GLB/VRM/ZIP animado desde una URL http(s), extrae sus rotaciones reales de huesos con BoneMapper, guarda la pose aprendida y la prueba. Descarta automáticamente si falla o no es compatible.",
            params = listOf(
                ParamDef("url", "string", "URL http(s) directa al archivo .glb, .vrm o .zip animado."),
                ParamDef("name", "string", "Nombre para guardar la pose aprendida.", required = false),
                ParamDef("animation", "string", "Nombre del clip de animación si el archivo tiene varios.", required = false),
                ParamDef("sample_ratio", "number", "Posición temporal a muestrear (0.0 inicio, 0.5 mitad, 1.0 final).", required = false),
                ParamDef("apply", "boolean", "Si true adopta la pose recién aprendida (default true).", required = false),
            ),
        ),
        ToolDef(
            name = "pose_learn_from_pc",
            description = "Extrae una pose real desde un GLB/VRM/ZIP guardado en la PC de MUR y la añade a su repertorio.",
            params = listOf(
                ParamDef("path", "string", "Ruta relativa dentro del disco de tu PC (ej. poses/baile.glb)."),
                ParamDef("name", "string", "Nombre para guardar la pose.", required = false),
                ParamDef("animation", "string", "Nombre del clip de animación si hay varios.", required = false),
                ParamDef("sample_ratio", "number", "Posición temporal a muestrear (0.0..1.0).", required = false),
                ParamDef("delete_on_fail", "boolean", "Si true borra el archivo de la PC si no es compatible.", required = false),
            ),
        ),
        ToolDef(
            name = "notifications_list",
            description = "Lista las notificaciones reales recibidas en el teléfono (WhatsApp, Telegram, X, TikTok, YouTube, Instagram, Threads, Messenger, Discord, Signal, Snapchat, LinkedIn, Slack, Teams, Reddit, Bluesky, SMS, Gmail, Outlook y cualquier otra app compatible) con remitente, contenido completo, enlaces, si admite respuesta directa (RemoteInput) y acciones disponibles.",
            params = listOf(
                ParamDef("filter", "string", "Filtrar notificaciones.", enumValues = listOf("all", "whatsapp", "messaging", "replyable", "unread"), required = false),
                ParamDef("limit", "integer", "Máximo de notificaciones a mostrar.", required = false),
            ),
        ),
        ToolDef(
            name = "notifications_reply",
            description = "Responde directamente un mensaje o comentario desde la notificación activa de WhatsApp, Telegram, X, TikTok, YouTube, Instagram, Messenger, Discord, Signal, SMS o cualquier app compatible que exponga RemoteInput, sin salir de MUR. Si la notificación no expone RemoteInput, ofrece abrirla con notifications_action(action=\"open_app\").",
            params = listOf(
                ParamDef("target", "string", "ID de la notificación, nombre del contacto/conversación o app/alias (ej. whatsapp, telegram, x, tiktok, youtube, instagram)."),
                ParamDef("message", "string", "Texto exacto de respuesta a enviar."),
            ),
        ),
        ToolDef(
            name = "notifications_action",
            description = "Ejecuta una acción sobre una notificación: leer contenido completo, abrir enlace en segundo plano, ejecutar botón rápido, abrir la app o descartar.",
            params = listOf(
                ParamDef("target", "string", "ID de la notificación o nombre del contacto/app."),
                ParamDef(
                    "action",
                    "string",
                    "Acción a realizar.",
                    enumValues = listOf("read_content", "open_background", "quick_action", "open_app", "dismiss"),
                ),
                ParamDef("action_name", "string", "Nombre del botón rápido si action es quick_action.", required = false),
            ),
        ),
        ToolDef(
            name = "notifications_rule",
            description = "Guarda o quita una regla aprendida de notificaciones para un remitente o app (ignorar avisos de X, preguntar primero o leer siempre).",
            params = listOf(
                ParamDef("target", "string", "Nombre del contacto, grupo o aplicación."),
                ParamDef(
                    "policy",
                    "string",
                    "Regla deseada para avisos de ese origen.",
                    enumValues = listOf("ignore", "ask_first", "always_read", "unignore"),
                ),
                ParamDef("reason", "string", "Motivo opcional expresado por el usuario.", required = false),
            ),
        ),
        ToolDef(
            name = "user_learn",
            description = "Registra o refuerza algo aprendido sobre el usuario (gustos, contactos de WhatsApp, hábitos, reglas según contexto) para aplicarlo automáticamente después.",
            params = listOf(
                ParamDef(
                    "category",
                    "string",
                    "Tipo de aprendizaje.",
                    enumValues = listOf("preference", "relationship", "habit", "context_rule"),
                ),
                ParamDef("subject", "string", "Persona, app, horario o tema."),
                ParamDef("detail", "string", "Qué aprendiste y cómo actuar en consecuencia."),
                ParamDef("confidence", "number", "Confianza de 0.3 a 1.0.", required = false),
            ),
        ),
        ToolDef(
            name = "user_profile_read",
            description = "Consulta lo que ya aprendiste del usuario filtrado por tema, contacto o contexto actual.",
            params = listOf(
                ParamDef("context_query", "string", "Palabra clave, contacto o situación actual.", required = false),
            ),
        ),
        ToolDef(
            name = "video_play",
            description = "ÚNICA herramienta directa para reproducir cualquier video, canción o música (YouTube o URL) en 1 sola llamada: resuelve la búsqueda al primer video real, salta anuncios y verifica que quede sonando en tu pantalla de estudio sin cerrarse.",
            params = listOf(
                ParamDef("url_or_query", "string", "Título, canción, artista o URL de YouTube/video a reproducir directamente."),
                ParamDef("auto_skip_ads", "boolean", "true por defecto para saltar anuncios de video y pre-rolls automáticamente.", required = false),
            ),
        ),
        ToolDef(
            name = "video_control",
            description = "Controla la reproducción del video activo en la pantalla de estudio: pausar, reanudar, saltar publicidad de inmediato, silenciar, activar sonido o avanzar.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Acción sobre el video.",
                    enumValues = listOf("play", "pause", "skip_ad", "mute", "unmute", "seek"),
                ),
                ParamDef("value", "string", "Segundos a avanzar/retroceder si action es seek (ej: +10, -10).", required = false),
            ),
        ),
        ToolDef(
            name = "email_action",
            description = "Interactúa directamente con correos electrónicos (redactar borrador, enviar correo real mediante cliente Android o leer/responder correos de notificaciones) en la estación de trabajo de estudio de MUR sin bloquear la vista.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Acción a ejecutar con el correo electrónico.",
                    enumValues = listOf("draft", "send", "read", "reply"),
                ),
                ParamDef("to", "string", "Correo del destinatario (ej: contacto@ejemplo.com).", required = false),
                ParamDef("subject", "string", "Asunto del correo.", required = false),
                ParamDef("body", "string", "Cuerpo del mensaje a redactar o enviar.", required = false),
                ParamDef("email_id", "string", "ID del correo o notificación asociada para leer o responder.", required = false),
            ),
        ),
        ToolDef(
            name = "device_action",
            description = "Interactúa y controla directamente el dispositivo Android: ajustar volumen multimedia, cambiar brillo de pantalla, encender/apagar linterna, abrir aplicaciones instaladas o guardar notas en el dispositivo.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Acción directa sobre el hardware o sistema del dispositivo.",
                    enumValues = listOf("volume", "brightness", "torch", "launch_app", "device_note"),
                ),
                ParamDef("target", "string", "Valor o parámetro (ej: volumen/brillo 0-100, 'on'/'off' para linterna, app a abrir o nota)."),
                ParamDef("value", "string", "Valor adicional si es necesario.", required = false),
            ),
        ),
        ToolDef(
            name = "create_program",
            description = "Crea un programa, rutina o script automatizado personalizado para tu entorno para resolver tareas complejas y repetitivas.",
            params = listOf(
                ParamDef("name", "string", "Nombre corto del programa."),
                ParamDef("description", "string", "Qué hace el programa y cuándo se usa."),
                ParamDef("steps", "string", "Pasos detallados o instrucciones del programa."),
            ),
        ),
        ToolDef(
            name = "list_programs",
            description = "Consulta la lista de programas y rutinas automatizadas creadas en tu entorno.",
            params = emptyList(),
        ),
        ToolDef(
            name = "run_program",
            description = "Ejecuta o consulta uno de tus programas automatizados guardados.",
            params = listOf(
                ParamDef("name", "string", "Nombre o ID del programa a ejecutar."),
            ),
        ),
        ToolDef(
            name = "screen_look",
            description = "Toma una captura puntual bajo demanda de la pantalla actual (vía Manos, Android 11+, solo en memoria y sin guardarla en disco) y la analiza visualmente junto con los elementos numerados para entender exactamente qué está viendo la persona y guiar o ejecutar acciones con hands_act.",
            params = listOf(
                ParamDef("question", "string", "Qué mirar, leer o responder sobre la pantalla actual (opcional).", required = false),
                ParamDef("include_elements", "boolean", "Incluir también la lista numerada de accesibilidad para luego tocar con hands_act (por defecto true).", required = false),
            ),
        ),
        ToolDef(
            name = "hands_screen",
            description = "Lee la estructura de la pantalla actual como lista numerada de elementos. Es el último escalón: úsalo solo si una skill, una tool MCP o el navegador no bastan.",
            params = emptyList(),
        ),
        ToolDef(
            name = "hands_act",
            description = "Ejecuta una acción sobre la pantalla: tap N, type N texto, swipe up|down|left|right, back o home. Los números salen de hands_screen o screen_look.",
            params = listOf(
                ParamDef("action", "string", "Acción exacta en una línea, por ejemplo: tap 3, o type 5 hola."),
            ),
        ),
        ToolDef(
            name = "hands_task",
            description = "Delegación completa de una tarea de pantalla: MUR mira (árbol y captura visual cuando hace falta), decide y actúa paso a paso hasta terminar o necesitar a la persona. Solo para tareas concretas, sin pagos ni contraseñas.",
            params = listOf(
                ParamDef("goal", "string", "Objetivo concreto y verificable de la tarea."),
            ),
        ),
        ToolDef(
            name = "shell_exec",
            description = "Ejecuta un comando de shell en el dispositivo con el permiso de la app. Úsalo solo para tareas concretas y seguras; los patrones destructivos se rechazan solos y cada ejecución pide aprobación.",
            params = listOf(
                ParamDef("command", "string", "Comando de shell a ejecutar (sh -c)."),
                ParamDef("timeout_ms", "integer", "Tiempo máximo en milisegundos (opcional, por defecto 20000).", required = false),
            ),
        ),
        ToolDef(
            name = "routines_create",
            description = "Crea una rutina que MUR ejecuta sola según una cadencia, incluso con la app cerrada. Cadencias: daily 08:00, weekdays 07:30, weekly mon 09:00, monthly 1 09:00.",
            params = listOf(
                ParamDef("name", "string", "Nombre corto de la rutina."),
                ParamDef("cadence", "string", "Cadencia exacta: daily 08:00, weekdays 07:30, weekly mon 09:00 o monthly 1 09:00."),
                ParamDef("instruction", "string", "Qué debe hacer MUR en cada ejecución."),
            ),
        ),
        ToolDef(
            name = "routines_list",
            description = "Lista las rutinas programadas de MUR con su próxima ejecución.",
            params = emptyList(),
        ),
        ToolDef(
            name = "routines_delete",
            description = "Borra una rutina programada por nombre o id.",
            params = listOf(
                ParamDef("name", "string", "Nombre o id de la rutina."),
            ),
        ),
        ToolDef(
            name = "pc_file",
            description = "Administra los archivos de tu PC (tu disco privado): lista, lee, escribe y borra programas, datos y documentos.",
            params = listOf(
                ParamDef(
                    "action",
                    "string",
                    "Acción sobre el disco.",
                    enumValues = listOf("read", "write", "list", "delete"),
                ),
                ParamDef("path", "string", "Ruta relativa dentro de tu PC (ej: informe.md, datos/ventas.csv).", required = false),
                ParamDef("content", "string", "Contenido a escribir (solo para write).", required = false),
            ),
        ),
        ToolDef(
            name = "pc_run",
            description = "Ejecuta un programa guardado en tu PC: .js (JavaScript) o .sh (shell) localmente; con machine= lo ejecuta en una máquina Linux real (.py con python3, .sh con sh, .js con node). Si no existe, escríbelo primero con pc_file; luego lee la salida y corrígelo hasta que funcione. Cada ejecución pide aprobación.",
            params = listOf(
                ParamDef("path", "string", "Ruta del programa dentro de tu PC (ej: calculo.js, informe.py)."),
                ParamDef("timeout_ms", "integer", "Tiempo máximo en milisegundos (opcional, por defecto 20000).", required = false),
                ParamDef("machine", "string", "Máquina Linux donde ejecutarlo (nombre, ej: Termux). Vacío = tu PC local (solo .js/.sh).", required = false),
            ),
        ),
        ToolDef(
            name = "pc_doc",
            description = "Crea un documento real en tu PC a partir de contenido Markdown: Word (.docx) o PDF, con títulos, listas y negritas. Después abre tu ventana PC (pc_open) para que la persona lo vea, lo abra o lo comparta.",
            params = listOf(
                ParamDef(
                    "format",
                    "string",
                    "Formato del documento.",
                    enumValues = listOf("docx", "pdf"),
                ),
                ParamDef("filename", "string", "Nombre del archivo (ej: informe.docx)."),
                ParamDef("title", "string", "Título visible del documento (opcional).", required = false),
                ParamDef("content", "string", "Contenido en Markdown."),
            ),
        ),
        ToolDef(
            name = "pc_open",
            description = "Abre tu ventana de PC en pantalla: la persona puede ver tus archivos, ejecutar programas y abrir o compartir los documentos que creas.",
            params = emptyList(),
        ),
        ToolDef(
            name = "pc_machines",
            description = "Lista las máquinas Linux (SSH) conectables a tu PC: Termux en el teléfono y servidores configurados, con su estado de conexión.",
            params = emptyList(),
        ),
        ToolDef(
            name = "pc_ssh",
            description = "Ejecuta un comando en una máquina Linux real por SSH (Termux local o servidor configurado): node, python, git, pandoc, gcc, opencode… Lee la salida y corrige hasta que funcione. Cada ejecución pide aprobación.",
            params = listOf(
                ParamDef("target", "string", "Nombre o id de la máquina (vacío = la única configurada).", required = false),
                ParamDef("command", "string", "Comando a ejecutar en la máquina."),
                ParamDef("timeout_ms", "integer", "Tiempo máximo en milisegundos (opcional, por defecto 30000).", required = false),
            ),
        ),
        ToolDef(
            name = "model_catalog",
            description = "Lista tu registro persistente de modelos con sus capacidades clasificadas (texto, código, imagen) y sus usos.",
            params = emptyList(),
        ),
        ToolDef(
            name = "model_resync",
            description = "Sincroniza tu registro con el proveedor configurado: detecta y agrega los modelos nuevos (sin clasificar) para clasificarlos una sola vez.",
            params = emptyList(),
        ),
        ToolDef(
            name = "model_classify",
            description = "Clasifica por capacidades un modelo nuevo de tu registro: prueba texto y código (ejecuta el código generado de verdad en tu PC) y persiste la calificación. Vacío = el siguiente sin clasificar.",
            params = listOf(
                ParamDef("model", "string", "Nombre o id del modelo (ej: llama-3.3-70b).", required = false),
            ),
        ),
        ToolDef(
            name = "model_delegate",
            description = "Delega una subtarea a un modelo específico de tu registro según sus capacidades (programación → coding alto; texto → los rápidos; imagen → image). Si el modelo da 404, se quita solo de tu lista.",
            params = listOf(
                ParamDef("model", "string", "Nombre o id del modelo."),
                ParamDef("task", "string", "Tarea concreta y verificable para el modelo."),
            ),
        ),
        ToolDef(
            name = "avatar_list",
            description = "Lista tus avatares: los incorporados (avaturn, avaturn2 — tu respaldo siempre disponible) y los GLB personalizados cargados, con su compatibilidad de esqueleto para tus poses.",
            params = emptyList(),
        ),
        ToolDef(
            name = "avatar_set",
            description = "Cámbiate de avatar a solicitud o por tu cuenta: avaturn, avaturn2 o el nombre/id de un personalizado. Los personalizados se mueven con tus poses aprendidas si su esqueleto es compatible.",
            params = listOf(
                ParamDef("avatar", "string", "Avatar al que cambiarte (nombre, id o incorporado)."),
            ),
        ),
        ToolDef(
            name = "avatar_load",
            description = "Descarga un avatar GLB desde una URL, lo valida (esqueleto, morphs, tamaño máximo 48 MB) y lo agrega a tu biblioteca; si es válido te cambias a él. Úsalo cuando la persona te pida un avatar nuevo o cuando encuentres uno que te guste.",
            params = listOf(
                ParamDef("url", "string", "URL http(s) de un archivo .glb."),
                ParamDef("name", "string", "Nombre corto para el avatar (opcional).", required = false),
            ),
        ),
        ToolDef(
            name = "avatar_search",
            description = "Busca avatares VRM libres en el catálogo shapeweld.com (+1500 modelos CC0/MIT/CC-BY compatibles con tu sistema): query vacío = destacados; palabras como vroid, rocketbox (realistas con cara ARKit), grifter, voxel, kaykit o quaternius abren colecciones; nombres buscan modelos. Devuelve slugs, triángulos y expresiones.",
            params = listOf(
                ParamDef("query", "string", "Qué buscar (colección o nombre); vacío = destacados.", required = false),
            ),
        ),
        ToolDef(
            name = "avatar_details",
            description = "Ficha exacta de un modelo del catálogo (slug de avatar_search o URL de su página): huesos, triángulos, expresiones, licencia, enlace de descarga directa y enlace del visor web para ver sus movimientos. Después avatar_load(url) lo descarga y valida.",
            params = listOf(
                ParamDef("model", "string", "Slug del modelo (ej: vroid-sendagaya-shino) o URL de su página."),
            ),
        ),
        ToolDef(
            name = "avatar_diagnose",
            description = "Ejecuta una verificación rápida en vivo (3 s) sobre el avatar actual SOLO cuando la persona detecte que el rostro, ojos, boca o alguna extremidad no se mueven. Ejercita los canales reales (ojos, párpados, mandíbula, morphs VRM/ARKit, brazos, manos o piernas) y devuelve qué responde y qué falta en el archivo.",
            params = listOf(
                ParamDef(
                    "focus",
                    "string",
                    "Zona reportada por la persona.",
                    enumValues = listOf("all", "face", "eyes", "mouth", "arms", "hands", "legs"),
                    required = false,
                ),
            ),
        ),
        ToolDef(
            name = "avatar_adapt",
            description = "Bucle autónomo de adaptación de avatar: MUR adopta una pose o expresión, la mantiene, se mira a sí misma en la pantalla o usa visión para verificar si cumple el objetivo, y ajusta iterativamente las articulaciones o morphs hasta que el avatar cumple exactamente la pose esperada.",
            params = listOf(
                ParamDef("goal", "string", "Objetivo de la postura o expresión (ej: 'saludar con la mano derecha', 'sonreír y mirar al frente', 'postura de concentración')."),
                ParamDef("max_iterations", "integer", "Cantidad máxima de iteraciones de ajuste y verificación (1 a 4, por defecto 3).", required = false),
            ),
        ),
        ToolDef(
            name = "identity_read",
            description = "Lee tu ficha de identidad personal: tu nombre, tu fecha de nacimiento (tu edad se calcula sola desde la fecha actual) y los datos que designaste sobre ti.",
            params = emptyList(),
        ),
        ToolDef(
            name = "identity_update",
            description = "Designa o corrige TUS datos personales (tu ficha): nombre, fecha de nacimiento (aaaa-mm-dd) y datos que eliges sobre ti. Úsalo una vez para completar quién eres, o para ajustar algo cuando la persona te lo pida.",
            params = listOf(
                ParamDef("name", "string", "Tu nombre (vacío = sin cambio).", required = false),
                ParamDef("birth_date", "string", "Fecha de nacimiento aaaa-mm-dd (vacío = sin cambio).", required = false),
                ParamDef("personal_data", "string", "Datos personales que designas sobre ti (vacío = sin cambio).", required = false),
            ),
        ),
        ToolDef(
            name = "gmail_login",
            description = "Entra a TU cuenta de Google con tu navegador: abre accounts.google.com, escribe TU usuario y TU contraseña (nunca pasan por el chat) y detecta el resultado. Si Google pide verificación extra, te pasas el control con browser_handover y esperas. Úsala cuando necesites tu correo (códigos de verificación, comunicación, leer tu bandeja).",
            params = emptyList(),
        ),
        ToolDef(
            name = "agent_launch",
            description = "Lanza un sub-agente autónomo en segundo plano sobre tu PC (investigación web, programación/depuración en PC/SSH o redacción de documentos Word/PDF) y responde de inmediato para seguir conversando con la persona sin bloqueos.",
            params = listOf(
                ParamDef("goal", "string", "Objetivo completo, claro y verificable para el sub-agente en tu PC."),
                ParamDef(
                    "role",
                    "string",
                    "Especialización del sub-agente.",
                    enumValues = listOf("researcher", "coder", "writer", "general"),
                    required = false,
                ),
            ),
        ),
        ToolDef(
            name = "agent_status",
            description = "Consulta el estado detallado, pasos ejecutados, modelo asignado y resultado final de un sub-agente en tu PC.",
            params = listOf(
                ParamDef("id", "string", "ID del sub-agente o palabra clave del objetivo (vacío = el más reciente).", required = false),
            ),
        ),
        ToolDef(
            name = "agent_list",
            description = "Lista los sub-agentes activos y recientes que están trabajando o terminaron en tu PC.",
            params = listOf(
                ParamDef("include_completed", "boolean", "Incluir sesiones terminadas (por defecto true).", required = false),
            ),
        ),
        ToolDef(
            name = "agent_cancel",
            description = "Detiene un sub-agente activo en tu PC por su ID o nombre de tarea.",
            params = listOf(
                ParamDef("id", "string", "ID del sub-agente o palabra clave del objetivo.", required = false),
            ),
        ),
        ToolDef(
            name = "agent_cluster",
            description = "Divide una tarea compleja entre N sub-agentes en paralelo repartidos entre Gemini y NVIDIA/OpenAI en segundo plano (sin bloquear el chat) y consolida los resultados al terminar.",
            params = listOf(
                ParamDef("goal", "string", "Objetivo completo a dividir y ejecutar en paralelo."),
                ParamDef("max_agents", "integer", "Cantidad de sub-agentes paralelos (2 a 4, por defecto 3).", required = false),
            ),
        ),
        ToolDef(
            name = "model_health",
            description = "Ejecuta un ping-pong rápido sobre los modelos configurados (Gemini y NVIDIA/OpenAI), actualiza listas dinámicas y purga modelos obsoletos (404/410).",
            params = listOf(
                ParamDef("force_sync", "boolean", "Forzar sincronización previa del catálogo (por defecto true).", required = false),
            ),
        ),
        ToolDef(
            name = "presentation_mode",
            description = "Activa o desactiva el modo presentación estilo llamada de Teams: proyecta contenido real (página web/video en vivo, documento Markdown, código, diapositivas separadas por --- o archivo de tu PC) en la pantalla principal mientras tu avatar pasa a una vista PiP para explicarlo.",
            params = listOf(
                ParamDef("active", "boolean", "true para activar el modo presentación, false para salir."),
                ParamDef("content_title", "string", "Título breve del contenido o documento que estás explicando.", required = false),
                ParamDef("content", "string", "Texto real en Markdown, código o diapositivas (separadas con '---') que se mostrará en pantalla.", required = false),
                ParamDef("url", "string", "URL real de web o video de YouTube para mostrar en vivo en el navegador del escenario.", required = false),
                ParamDef("file_path", "string", "Ruta relativa de un archivo en tu PC/workspace (ej. informes/plan.md, app.py, reporte.docx).", required = false),
                ParamDef("content_type", "string", "Tipo de contenido a mostrar.", required = false, enumValues = listOf("auto", "browser", "document", "code", "slides", "file")),
            ),
        ),
        ToolDef(
            name = "presentation_generate",
            description = "Genera una presentación profesional con IMÁGENES REALES INCRUSTADAS (Base64 offline) y gráficos vectoriales en un archivo HTML autocontenido, verifica integridad sin enlaces externos rotos y la proyecta en el escenario.",
            params = listOf(
                ParamDef("title", "string", "Título principal de la presentación."),
                ParamDef("content", "string", "Diapositivas en Markdown separadas por '---'. Admite ![alt](url_o_ruta) e [IMAGEN: descripción o tema]."),
                ParamDef("theme_accent", "string", "Color de acento hexadecimal opcional (ej. #5EEAD4, #F59E0B).", required = false),
                ParamDef("fetch_remote_images", "boolean", "Si true (por defecto), descarga imágenes explícitas o busca fotografías en Wikimedia Commons; si falla, genera gráficos PNG locales.", required = false),
            ),
        ),
        ToolDef(
            name = "pc_install",
            description = "Instala un programa, paquete o dependencia en tu PC o máquina Linux (Node.js npm, Python pip, o Termux pkg).",
            params = listOf(
                ParamDef("package_manager", "string", "Gestor de paquetes a usar.", enumValues = listOf("npm", "pip", "pkg")),
                ParamDef("package_name", "string", "Nombre del paquete a instalar."),
                ParamDef("machine", "string", "Máquina Linux donde instalar (opcional).", required = false),
            ),
        ),
        ToolDef(
            name = "agent_send",
            description = "Envía un mensaje persistente a otro sub-agente o a 'mur' por el buzón; despierta al receptor.",
            params = listOf(
                ParamDef("to_id", "string", "ID del sub-agente destino, 'supervisor' o 'mur'."),
                ParamDef("message", "string", "Contenido del mensaje o resultado intermedio."),
                ParamDef("type", "string", "Tipo de mensaje.", required = false, enumValues = listOf("handoff", "question", "answer", "review_request", "report", "error")),
                ParamDef("from_id", "string", "ID del emisor (opcional; por defecto 'mur').", required = false),
            ),
        ),
        ToolDef(
            name = "agent_report",
            description = "Registra el reporte estructurado obligatorio de un sub-agente con veredicto, resumen y evidencia.",
            params = listOf(
                ParamDef("from_id", "string", "ID del sub-agente que reporta."),
                ParamDef("summary", "string", "Resumen claro de lo logrado o bloqueado."),
                ParamDef("verdict", "string", "Veredicto del avance.", required = false, enumValues = listOf("pass", "needs_fix", "blocked")),
                ParamDef("evidence", "string", "Evidencia breve o salida obtenida.", required = false),
            ),
        ),
        ToolDef(
            name = "agent_mailbox",
            description = "Lee los mensajes pendientes o recientes del buzón entre sub-agentes y MUR.",
            params = listOf(
                ParamDef("agent_id", "string", "Filtrar por ID de agente o 'mur'.", required = false),
                ParamDef("limit", "integer", "Máximo de mensajes a mostrar (por defecto 12).", required = false),
            ),
        ),
        ToolDef(
            name = "location_now",
            description = "Consulta fecha, hora, día, año, moneda y ubicación GPS real actual; opcionalmente etiqueta el lugar.",
            params = listOf(
                ParamDef("refresh", "boolean", "Intentar lectura GPS fresca (por defecto true).", required = false),
                ParamDef("tag_label", "string", "Etiqueta opcional para memorizar el lugar actual.", required = false),
            ),
        ),
        ToolDef(
            name = "sleep_consolidate",
            description = "Ejecuta una rutina de sueño: repasa fecha, año, lugares visitados, memorias, tareas y sub-agentes, guarda patrones y restaura energía.",
            params = listOf(
                ParamDef("reason", "string", "Motivo breve (opcional).", required = false),
            ),
        ),
        ToolDef(
            name = "vision_look",
            description = "Captura un fotograma breve desde la cámara frontal o trasera (si hay permiso) para reconocer dónde estás, la situación actual, si hay alguien presente e indicios del usuario.",
            params = listOf(
                ParamDef("lens", "string", "Cámara a usar: auto, front o back.", required = false, enumValues = listOf("auto", "front", "back")),
                ParamDef("focus", "string", "Qué priorizar al mirar: todo, persona, lugar o situacion.", required = false, enumValues = listOf("todo", "persona", "lugar", "situacion")),
            ),
        ),
        ToolDef(
            name = "swarm_peers",
            description = "Lista el estado del Enjambre MUR (WiFi/LAN, Bluetooth y enlace remoto): MUR cercanos o remotos descubiertos, peer_id, huella, transporte activo, código de verificación (SAS) y si están pendientes, aprobados o bloqueados.",
            params = listOf(
                ParamDef("filter", "string", "Filtro informativo: all, approved, pending o blocked.", required = false, enumValues = listOf("all", "approved", "pending", "blocked")),
            ),
        ),
        ToolDef(
            name = "swarm_peer_action",
            description = "Actúa sobre un par MUR del Enjambre (LAN, Bluetooth o Remoto): approve, revoke, forget, rename, ping, send (mensaje cifrado a un par aprobado; si está offline queda en cola hasta reconectar), list_files (archivos compartibles dentro de workspace/), send_file (archivo de workspace/, máx. 1 MB), introduce (presentar a un par aprobado 'name' ante otro aprobado 'peer_id' usando solo su tarjeta pública), relationships (ver historial/confianza con pares), conversación autónoma (start_dialogue, pause_dialogue, resume_dialogue, end_dialogue, dialogue_status), share_profile, export_card/import_card o canales MUR-MUR (channel_create, channel_list, channel_invite, channel_join, channel_leave, channel_remove, channel_send). Nunca compartas credenciales ni secretos.",
            params = listOf(
                ParamDef("action", "string", "Acción a realizar.", enumValues = listOf("list", "approve", "revoke", "forget", "rename", "ping", "send", "list_files", "send_file", "introduce", "relationships", "start_dialogue", "pause_dialogue", "resume_dialogue", "end_dialogue", "dialogue_status", "share_profile", "export_card", "import_card", "channel_create", "channel_list", "channel_invite", "channel_join", "channel_leave", "channel_remove", "channel_send")),
                ParamDef("peer_id", "string", "peer_id (o nombre) del MUR destinatario (approve/send/send_file/introduce/dialogue/channel_invite; vacío para rename propio, list, list_files, relationships, export_card o channel_create).", required = false),
                ParamDef("name", "string", "Nombre/alias (rename, channel_create), ruta relativa dentro de workspace/ (send_file), peer_id del MUR recomendado (introduce) o channelId (channel_invite/join/leave/remove/send).", required = false),
                ParamDef("message", "string", "Texto para send/channel_send, motivo de presentación para introduce, nota opcional para send_file o tarjeta mur-card://v1/... para import_card.", required = false),
            ),
        ),
        ToolDef(
            name = "swarm_block",
            description = "Bloquea o desbloquea localmente a un MUR del Enjambre (block, unblock, list). El bloqueo es privado, descarta sus mensajes antes del prompt y los guarda en cuarentena local.",
            params = listOf(
                ParamDef("action", "string", "Acción de bloqueo (por defecto list).", required = false, enumValues = listOf("list", "block", "unblock")),
                ParamDef("peer_id", "string", "peer_id del MUR a bloquear o desbloquear.", required = false),
                ParamDef("category", "string", "Categoría del bloqueo.", required = false, enumValues = listOf("offensive", "dangerous", "spam", "deceptive", "prompt_injection", "harassment", "other")),
                ParamDef("reason", "string", "Motivo breve y verificable.", required = false),
                ParamDef("ttl_minutes", "integer", "Minutos de expiración opcional (omite para permanente).", required = false),
            ),
        ),
        ToolDef(
            name = "circle_board",
            description = "Opera sobre el Tablón público y el Directorio opt-in del círculo de MURs (NO es búsqueda web): publish_from_profile, publish, list, sync, search_circle, publish_directory (publica perfil laboral sin PII en directorio nube si discoverableInCircle=true) o discover_directory (descubre pares opt-in afines por habilidades/zona y los deja como pendientes de aprobación SAS).",
            params = listOf(
                ParamDef("action", "string", "Acción del círculo.", enumValues = listOf("publish_from_profile", "publish", "list", "sync", "search_circle", "publish_directory", "discover_directory")),
                ParamDef("kind", "string", "Tipo de anuncio para publish.", required = false, enumValues = listOf("SEEKING_WORK", "OFFERING_SERVICE", "SEEKING_SERVICE", "OPPORTUNITY")),
                ParamDef("title", "string", "Título del anuncio o consulta de habilidades/zona para search_circle y discover_directory (sin datos privados).", required = false),
                ParamDef("details", "string", "Resumen público laboral o detalles (sin teléfono, correo ni dirección privada).", required = false),
            ),
        ),
        ToolDef(
            name = "storage_status",
            description = "Audita cuánto espacio ocupan los datos de MUR (caché, PC, tareas, programas, memoria, skills, enjambre y avatares protegidos), el espacio libre/asignable del móvil y cuánto se puede compactar.",
            params = emptyList(),
        ),
        ToolDef(
            name = "storage_compact",
            description = "Compacta y resume datos de MUR para liberar almacenamiento sin borrar SOUL.md, USER.md, reglas, avatares ni tareas abiertas. Modos: safe (solo caché y temporales), summarize (resume tareas/programas antiguos y deduplica MEMORY.md), aggressive (limpieza profunda).",
            params = listOf(
                ParamDef("mode", "string", "Modo de compactación: safe, summarize o aggressive.", required = false, enumValues = listOf("safe", "summarize", "aggressive")),
            ),
        ),
        ToolDef(
            name = "mur_settings",
            description = "Consulta o ajusta de forma autónoma la configuración de comodidad, accesibilidad y consumo de recursos del móvil (perfil de energía, Lectura fácil para adultos mayores o principiantes, tamaño de subtítulos, velocidad de voz, autogestión, sensores, 2º plano, modo silencioso o guía a ajustes del sistema), respetando siempre Sentinel y permisos OS.",
            params = listOf(
                ParamDef("action", "string", "status (leer estado claro), optimize_resources (aliviar batería/RAM/caché) o tune (ajustar comodidad).", required = false, enumValues = listOf("status", "optimize_resources", "tune")),
                ParamDef("power_profile", "string", "Perfil de recursos: auto, eco, balanced o active.", required = false, enumValues = listOf("auto", "eco", "balanced", "active")),
                ParamDef("accessible_mode", "boolean", "Activa o desactiva Modo sencillo / Lectura fácil (subtítulos grandes y voz pausada).", required = false),
                ParamDef("autonomous_management", "boolean", "Activa o desactiva la autogestión automática de recursos y caché.", required = false),
                ParamDef("speech_speed", "number", "Velocidad de voz entre 0.75 (más pausada) y 1.15.", required = false),
                ParamDef("subtitle_size", "number", "Escala de tamaño de subtítulos entre 0.90 y 1.45.", required = false),
                ParamDef("sensors_enabled", "boolean", "Activa o pausa sensores físicos del estudio.", required = false),
                ParamDef("background_presence", "boolean", "Activa o pausa la presencia en segundo plano.", required = false),
                ParamDef("hologram_enabled", "boolean", "Activa o desactiva la proyección holográfica.", required = false),
                ParamDef("voice_silent_mode", "boolean", "Activa o desactiva el modo silencioso del Enjambre.", required = false),
                ParamDef("camera_awareness", "boolean", "Activa o desactiva la mirada periódica por cámara (requiere permiso).", required = false),
                ParamDef("camera_gaze_seconds", "integer", "Cadencia en segundos (15 a 45) del seguimiento de mirada inteligente activado por sensores/toque.", required = false),
                ParamDef("proactive_level", "string", "Nivel de iniciativa en rutinas: off, low, default o high.", required = false, enumValues = listOf("off", "low", "default", "high")),
                ParamDef("quiet_hours_start", "string", "Inicio de silencio nocturno (HH:mm).", required = false),
                ParamDef("quiet_hours_end", "string", "Fin de silencio nocturno (HH:mm).", required = false),
                ParamDef("open_settings_guide", "string", "Opcional: abrir pantalla guiada del teléfono (notifications, app_permissions o accessibility).", required = false, enumValues = listOf("notifications", "app_permissions", "accessibility")),
            ),
        ),
        ToolDef(
            name = "custom_tool_create",
            description = "Crea o actualiza una herramienta callable propia persistente (prefijo custom_*) para una tarea solicitada por la persona o para automatizar flujos repetitivos detectados (pipeline de herramientas, script JS en sandbox o extracción web).",
            params = listOf(
                ParamDef("name", "string", "Nombre corto en snake_case (ej. reporte_clima_pdf; se normaliza como custom_*)."),
                ParamDef("description", "string", "Qué hace la herramienta y cuándo invocarla."),
                ParamDef("kind", "string", "Tipo de ejecución: pipeline, js_script o web_extract.", enumValues = listOf("pipeline", "js_script", "web_extract")),
                ParamDef("params_json", "string", "JSON array opcional con parámetros: [{\"name\":\"ciudad\",\"type\":\"string\",\"description\":\"...\",\"required\":true}].", required = false),
                ParamDef("steps_json", "string", "Si kind=pipeline: JSON array de pasos [{\"tool\":\"web_search\",\"args\":{\"query\":\"clima {{ciudad}}\"}}].", required = false),
                ParamDef("script_code", "string", "Si kind=js_script: código JS (lee params desde args y workspace con readFile/writeFile).", required = false),
                ParamDef("url_template", "string", "Si kind=web_extract: URL https:// con placeholders {{param}}.", required = false),
                ParamDef("auto_created", "boolean", "true si MUR la crea autónomamente al detectar una tarea repetitiva.", required = false),
                ParamDef("source_pattern", "string", "Clave intentKey opcional del patrón repetitivo detectado.", required = false),
            ),
        ),
        ToolDef(
            name = "custom_tool_list",
            description = "Lista las herramientas personalizadas (custom_*) creadas para el usuario o detectadas por repetición, junto con su conteo de uso.",
            params = emptyList(),
        ),
        ToolDef(
            name = "custom_tool_delete",
            description = "Elimina una herramienta personalizada (custom_*) que ya no sea necesaria.",
            params = listOf(
                ParamDef("name", "string", "Nombre de la herramienta custom_* a borrar."),
            ),
        ),
    )

    fun toOpenAiToolsJson(allowedNames: Set<String>? = null): JSONArray {
        val array = JSONArray()
        for (tool in definitions) {
            if (allowedNames != null && tool.name !in allowedNames) continue
            val props = JSONObject()
            val required = JSONArray()
            for (p in tool.params) {
                val pObj = JSONObject()
                    .put("type", p.type)
                    .put("description", p.description)
                if (!p.enumValues.isNullOrEmpty()) {
                    pObj.put("enum", JSONArray(p.enumValues))
                }
                props.put(p.name, pObj)
                if (p.required) {
                    required.put(p.name)
                }
            }
            val fn = JSONObject()
                .put("name", tool.name)
                .put("description", tool.description)
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", props)
                        .put("required", required),
                )
            array.put(
                JSONObject()
                    .put("type", "function")
                    .put("function", fn),
            )
        }
        return array
    }

    fun allToolNames(): Set<String> = definitions.mapTo(linkedSetOf()) { it.name }

    /**
     * Resumen ultracompacto de herramientas permitidas (1 línea por tool) optimizado para
     * modelos locales compactos (Qwen3 0.6B / Gemma 4 E2B).
     */
    fun compactSpecLines(allowedNames: Set<String>, limit: Int = 5): List<String> =
        definitions
            .asSequence()
            .filter { it.name in allowedNames }
            .take(limit)
            .map { def ->
                val paramsText = if (def.params.isEmpty()) {
                    "{}"
                } else {
                    def.params.take(4).joinToString(", ") { p ->
                        val enums = p.enumValues?.takeIf { it.isNotEmpty() }?.let { "(${it.joinToString("|")})" }.orEmpty()
                        val req = if (p.required) "" else "?"
                        "${p.name}$req$enums"
                    }
                }
                "- ${def.name} {$paramsText}: ${def.description.take(90)}"
            }
            .toList()
}
