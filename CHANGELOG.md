# Changelog

El versionado sigue la regla `V X.Y.Z`:
- **`+1.0.0` (Mayor):** implementación mayor o cambio de funcionamiento base.
- **`+0.1.0` (Menor):** nueva implementación o mejora en funciones avanzadas.
- **`+0.0.1` (Parche):** ajustes menores, interfaz o correcciones puntuales.

## [1.3.0] — Build 4

### Mejorado y corregido
- **Puente de notificaciones y respuesta universal (`RemoteInput`):**
  - Corrección del enrutamiento de herramientas (`fastToolSubsetNames`): ahora incluye `notifications_reply` (antes faltaba) y reconoce solicitudes para WhatsApp, Telegram, X (Twitter), TikTok, YouTube, Instagram, Threads, Messenger, Discord, Signal, Snapchat, LinkedIn, Slack, Teams, Reddit, Bluesky, SMS, Gmail, Outlook y mensajes/comentarios en general.
  - Soporte para acciones de respuesta tanto en la notificación principal como en `WearableExtender`, priorizando `RemoteInput` de texto libre (`allowFreeFormInput = true`), descartando intents nulos y marcando `SOURCE_FREE_FORM_INPUT` en Android 9+.
  - Reconocimiento de 20+ apps de mensajería y redes sociales con alias cortos seguros (`wa`, `tg`, `x`, `tt`, `yt`, `ig`, `fb`, `sms`) evitando falsos positivos en búsquedas de 1–2 letras como `"x"`.
  - Generalización de supresión de resúmenes de grupo sin `RemoteInput` para no ocultar banners individuales respondibles en apps conocidas.
  - Nuevos filtros `messaging` y `replyable` en `notifications_list`, sugerencia contextual `"Responder en <App>"` y respaldo honesto hacia `notifications_action(action="open_app")` cuando una notificación concreta no expone respuesta directa.
  - Pruebas unitarias de compatibilidad del puente de notificaciones (`NotificationBridgeCompatibilityTest`).

## [1.2.0] — Build 3

### Mejorado
- **Separación estricta de identidades (Usuario vs. Enjambre):**
  - Distinción explícita entre el dueño local del dispositivo, otros MUR (`PAR_MUR`), personas externas (`PERSONA_EXTERNA`) y sub-agentes internos (`SUB_AGENTE`).
  - Los turnos entrantes de otros MUR o sub-agentes se etiquetan como `[EVENTO_NO_USUARIO]` y tienen bloqueado el acceso a `user_learn`, evitando contaminar tu perfil (`USER.md`) o alterar el estado de ánimo hacia ti.
- **Transferencia segura de archivos colaborativos MUR↔MUR (`workspace/`):**
  - Permite enviar documentos y código (`.txt`, `.md`, `.html`, `.js`, `.py`, `.kt`, `.json`, `.csv`, `.docx`, `.pdf`, etc., máx. 1 MB) únicamente desde el PC de MUR (`workspace/`) hacia pares aprobados y no bloqueados.
  - Todo archivo viaja cifrado con AES-256-GCM en bloques de 16 KB, con verificación de integridad SHA-256, escaneo de secretos en archivos de texto, bloqueo de ejecutables/claves/archivos ocultos y aprobación previa de Sentinel.
  - Los archivos recibidos se guardan de forma atómica en `workspace/swarm_inbox/<par>/` con nombres únicos y **nunca se ejecutan automáticamente**.
- **Interfaz del Enjambre:**
  - Nuevo filtro **Archivos** en la bandeja del Enjambre.
  - Nuevo botón **Archivo** en cada tarjeta de par aprobado para elegir y enviar archivos compartibles de `workspace/` con nota opcional.
- **Documentación y versionado:**
  - Actualización de versión a `V 1.2.0` (`versionCode = 3`) y registro de la regla de versionado `V X.Y.Z` en `README.md`.

## [1.1.0] — Build 2

### Añadido y corregido
- Conciencia de almacenamiento y motor de compactación en 3 niveles (*Poda segura*, *Compactar y resumir*, *Limpieza profunda*) integrado en la pestaña Memoria y en la rutina de sueño.
- Comprobador de actualizaciones desde GitHub Releases en `Apps` → `MUR`.
- Filtros por categoría en el buzón del Enjambre (*Todos*, *Mensajes*, *Tablón*, *Networking*) y solicitud de contacto directo desde coincidencias del Tablón.
- Corrección del bloqueo al compartir documentos y configuración `singleTask` para evitar instancias duplicadas.
- Renovación de `README.md` con 8 capturas reales de Jetpack Compose.
