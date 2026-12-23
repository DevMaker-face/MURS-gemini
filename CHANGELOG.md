# Changelog

El versionado sigue la regla `V X.Y.Z`:
- **`+1.0.0` (Mayor):** implementación mayor o cambio de funcionamiento base.
- **`+0.1.0` (Menor):** nueva implementación o mejora en funciones avanzadas.
- **`+0.0.1` (Parche):** ajustes menores, interfaz o correcciones puntuales.

## [1.5.0] — Build 6

### Optimización de recursos móviles y autogestión
- **Gobernador adaptativo de recursos (`MurResourceGovernor` / `ResourcePolicyEngine`):**
  - Mide batería, carga, modo ahorro del sistema, temperatura térmica, RAM disponible y actividad de Enjambre (`DeviceResourceProbe`).
  - **Escena 3D y holograma bajo demanda:** `PresenceAvatarCanvas` limita FPS adaptativos (`24 FPS` en reposo, `12 FPS` en ahorro, `60 FPS` solo al hablar/animar) y **pausa el renderizado** automáticamente cuando un panel o sheet cubre el escenario; `HologramStage` unifica bucles en una sola corrutina pausada fuera de foco o en modo ahorro.
  - **Sensores y red de bajo consumo:** `MurSensorHub` usa `SENSOR_DELAY_NORMAL` con batching hardware, emite lecturas de acelerómetro con throttling configurable manteniendo detección instantánea de sacudidas y apaga sensores ambientales en modo Eco; `SwarmHub` y `SwarmBluetoothTransport` espacian sondeos UDP/NSD/BLE; `MurPresenceService` solo sostiene `WakeLock`/`WifiLock` cuando hay pares activos o perfil Máximo y reduce el timeout a `10 min`.
  - **WebView y bucles en reposo:** `MurBrowserController` pausa timers de `WebView` al ocultarse o salir de la app; `startCameraAwarenessLoop` evita despertar si la cámara está desactivada; `startIdleTicker` ya no escribe entradas sintéticas a `MEMORY.md` cada 45 s.
- **Autogestión inteligente y Modo sencillo / Lectura fácil (`MurSelfCareEngine`):**
  - Pensado para usuarios sin conocimientos técnicos y adultos mayores: interruptor **Autogestión automática**, interruptor **Modo sencillo (Lectura fácil)** (subtítulos grandes con mayor contraste, voz pausada hasta 88% y explicaciones en lenguaje cotidiano), selector de **Rendimiento y batería** (*Auto / Ahorro / Equilibrado / Máximo*), ajustes rápidos de velocidad/tamaño y botón **Optimizar ahora**.
  - Nueva herramienta `mur_settings` (`RiskGate` dinámico `SAFE`/`MODERATE`/`SENSITIVE`, bloqueada para `PAR_MUR`/`SUB_AGENTE`) con respeto estricto al guardián **Sentinel** (`guardMode` inmutable), permisos del sistema y privacidad.

## [1.4.0] — Build 5

### Mejorado y corregido
- **Panel de reglas aprendidas acotado y colapsable (`Puente`):**
  - El cuadro de *Reglas aprendidas* ahora inicia colapsado en una sola barra compacta con contador (y badge de ignorados) para mostrar de inmediato las notificaciones detectadas por MUR.
  - Al expandirse, queda acotado en altura (`max 152 dp`) con desplazamiento vertical propio, mientras el cuerpo del panel comparte un único `LazyColumn` para que las notificaciones nunca queden ocultas fuera de pantalla.
- **Comprensión natural de pedidos para responder WhatsApp y mensajería:**
  - `ActionGroundingVerifier` y `MurTools.fastToolSubsetNames` ahora reconocen giros naturales como *"dile a… que…"*, *"mándale un wsp…"*, *"envíale…"*, *"escríbele…"*, *"avísale…"*, alias coloquiales (`wsp`, `wpp`, `wasap`, `guasap`) y menciones directas a remitentes activos.
  - `UserLearningEngine.classifyNotificationDecision` evita interceptar respuestas que contienen órdenes explícitas de responder/enviar mientras hay un aviso pendiente.
  - `NotificationBridgeRepository.findNotification` soporta consultas compuestas (*"WhatsApp de Ana"*, *"Ana en Telegram"*, *"el último mensaje"*) y prioriza notificaciones respondibles (`preferReplyable = true`).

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
