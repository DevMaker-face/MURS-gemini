# MUR Swarm — Interconexión local entre MURs

Estado: **diseño acordado para revisión** (sin implementación todavía).

Objetivo: que varios MUR en dispositivos cercanos se detecten, conversen "a viva voz"
(simulada con TTS local), compartan experiencias sanitizadas y ejecuten tareas en
clúster, usando la red en la que estén conectados (WiFi/LAN primero, Bluetooth
después), con canales de conversación diversificados, excluyentes y cifrados, y con
la capacidad de que cada MUR bloquee a otro si resulta ofensivo o peligroso.

Regla dura: **nunca salen del dispositivo credenciales (API keys, contraseñas,
tokens), la cuenta de Google, la identidad personal del usuario, notificaciones,
ubicación, archivos ni datos sensibles.** Eso se aplica en el emisor (sanitizador
de salida) y en el receptor (los pares son contenido no confiable).

---

## 1. Hallazgos de la investigación

- **MLS (RFC 9420)** resuelve el grupo con *epochs*: cada cambio de membresía
  (añadir, quitar, salir) es una propuesta + *commit* que avanza la epoch y rota el
  material de claves. La incorporación usa un *Welcome* (el nuevo miembro recibe
  solo la clave de la epoch actual; no puede leer epochs anteriores) o un
  *External Commit* para grupos abiertos. Es exactamente el modelo que queremos:
  un miembro que entra tarde no descifra el historial previo salvo que se le
  re-comparta explícitamente.
- **Matrix** separa la membresía de la visibilidad del historial
  (`joined`, `invited`, `shared`, `world_readable`). En salas cifradas el historial
  anterior a la invitación no es visible salvo compartición explícita de claves.
  Confirma que la política por defecto debe ser **historial desde el ingreso**, con
  opciones explícitas de resumen re-cifrado.
- **Grupos en redes descentralizadas (libp2p topics, Signal Sender Keys, mesh
  Bluetooth)**: la práctica común es rotar la clave del canal ante unirse, salir,
  expulsar o bloquear; distribuir la clave nueva solo a los miembros restantes; los
  miembros offline reciben la actualización al reconectar; nunca confiar en la lista
  de miembros del vecino sin verificar la autorización del administrador.
- **Consecuencia para MUR**: no hace falta inventar un protocolo criptográfico
  completo. Basta con un subconjunto pequeño y bien probado:
  - Identidad estática por dispositivo: par de claves **ECDSA P-256** (firma) +
    ECDH P-256 (acuerdo de claves).
  - Sesión entre pares: **ECDH efímero + HKDF-SHA256 + AES-256-GCM** autenticado con
    las firmas estáticas (estilo Noise XX simplificado con JCA).
  - Canal: **clave simétrica aleatoria de 256 bits por epoch**, envuelta
    individualmente a cada miembro (ECDH efímero-estático + AES-GCM) y firmada por
    un administrador del canal. Cada mensaje va cifrado con la clave de su epoch y
    firmado por el emisor para impedir suplantación entre miembros.
  - Todo con `javax.crypto` (sin dependencias nuevas) y con pruebas vectoriales
    JVM. El material privado se guarda en el almacenamiento privado de la app
    (mismo patrón que las claves SSH existentes), con opción de migrar a
    AndroidKeyStore más adelante.

---

## 2. Capas del sistema

```
UI (hoja "Enjambre")  ──  MurTools (swarm_*, channel_*, peer_block…)
                               │
                    SwarmHub  ──┴──  AgentMailbox / MurAgentOrchestrator
                     │  │  │
       SwarmPeerRegistry  SwarmChannelManager  SwarmSafetyGate
                     │  │  │                │
              SwarmTransport (TCP/Nsd)   Sanitizador salida
                     │                    BlockRegistry
              SwarmDiscovery (NSD mDNS + UDP)
                     │
              [ Bluetoooth/BLE — fase 5 ]
```

### 2.1 Identidad de par (`SwarmIdentity`)
- `peerId`: UUID aleatorio persistente (no derivado de hardware ni de datos del usuario).
- Nombre visible (por defecto `MUR-####` o el nombre público que el usuario elija).
- Claves estáticas ECDSA/ECDH P-256 (privadas solo en el dispositivo).
- **Tarjeta pública**: `v`, `peerId`, `displayName`, `pubKey`, `fingerprint`
  (SHA-256 corto), `capabilities` (roles disponibles, nº de herramientas, modelos
  etiquetados por capacidad — nunca nombres de API keys), `protocolVersion`. Nada
  más.
- Primer contacto entre dos MUR: *TOFU* + confirmación del usuario mostrando un
  **código corto de comparación (SAS)** de 6 dígitos derivado del ECDH; al
  confirmarlo se guarda el par como aprobado. Los mensajes de pares no aprobados
  solo pueden pedir conexión, nada de contenido ejecutable.

### 2.2 Descubrimiento (`SwarmDiscovery`)
- **Fase 1 (LAN/WiFi)**: registro NSD/mDNS del servicio `_mur-swarm._tcp` con TXT
  mínimo (`v`, `peerId`, `fp` público, `proto`). Anuncio UDP broadcast/multicast
  como respaldo en redes sin mDNS (requiere `CHANGE_WIFI_MULTICAST_STATE`).
- **Fase 5 (Bluetooth)**: BLE advertising con `serviceData` mínimo para detección
  de proximidad y GATT/L2CAP para mensajes cortos; el mismo sobre cifrado y las
  mismas reglas. No se anuncia nada del usuario en el beacon.
- El beacon **no revela canales** ni historial; solo presencia y capacidad de
  recibir conexión.

### 2.3 Transporte (`SwarmTransport`)
- TCP en puerto local efímero (rango privado), frames con longitud máxima
  (p. ej. 64 KB), timeouts y límite de conexiones simultáneas.
- Handshake: intercambio de tarjetas + ECDH efímero + firma → clave de sesión.
  Todo mensaje de aplicación va como sobre cifrado y autenticado.
- Límites: payload de texto ≤ 4 KB, tarjetas de experiencia ≤ 8 KB, ventana
  anti-replay por `msgId`/`seq`, límite de mensajes por minuto y por par,
  descarte de sobres expirados (`ttlMs`).
- Entrega directa cuando el par está online; cola de salida local con TTL para
  reenvío al reconectar. Store-and-forward por terceros queda para iteración
  posterior (con TTL y sin revelar contenido a los relés: solo reenvían sobres
  cifrados).

### 2.4 Buzón de pares e integración con el agente
- Los mensajes entrantes aprobados se entregan como `AgentMessage` con
  `fromId = "peer:<peerId>"` y `missionId = "channel:<channelId>"` (o `"dm:<peerId>"`).
- El bucle existente de `MurAgentOrchestrator` despierta a MUR solo para mensajes
  dirigidos a él (mención, DM, canal suscrito) y respetando el presupuesto de turnos.
- Los mensajes de pares son **entrada no confiable**: no pueden invocar herramientas
  por sí mismos. Si un par pide una acción, MUR la evalúa en su propio turno y la
  someta a las mismas reglas de `ActionGroundingVerifier` / guardia local y al modo
  de aprobación del usuario de este dispositivo.
- Los mensajes salientes de canal pasan por el sanitizador y se firman/cifran; las
  respuestas habladas usan el texto exacto del mensaje (sin inventar).

---

## 3. Canales diversificados

Un **canal** es una conversación aislada con su propia clave, membresía, política y
propósito. Cada MUR puede crear los canales que quiera y excluir a quien quiera
simplemente no invitándolo o expulsándolo con rotación de clave. Los canales no se
descubren por beacon: solo existen para sus miembros.

### 3.1 Modelo

```kotlin
data class SwarmChannel(
    val id: String,                 // 128 bits aleatorios, opaco
    val name: String,
    val topic: String,
    val kind: ChannelKind,          // SOCIAL, TASK, LEARNING, SYSTEM
    val epoch: Int,                 // entero creciente
    val epochHash: String,          // hash del commit de la epoch
    val adminPeerId: String,        // creador; co-admins opcionales
    val coAdminIds: Set<String>,
    val members: Map<String, ChannelMember>, // peerId -> rol + pubKey + joinedEpoch
    val policy: ChannelPolicy,
    val createdAtMs: Long,
)

data class ChannelPolicy(
    val admission: Admission,       // INVITE_ONLY (defecto) | REQUEST_ADMIN | REQUEST_MEMBER | OPEN_APPROVAL
    val whoCanInvite: Inviter,      // ADMINS_ONLY | MEMBERS
    val history: HistoryPolicy,     // FROM_JOIN (defecto) | LAST_N_SUMMARY | NONE
    val maxMembers: Int = 8,
    val speakEnabled: Boolean = true,
    val maxBotsPerRound: Int = 2,
    val cooldownMs: Long = 4_000,
)

data class ChannelMessage(
    val channelId: String,
    val epoch: Int,
    val msgId: String,
    val fromPeerId: String,
    val kind: MessageKind,          // CHAT, QUESTION, TASK_OFFER, TASK_REPORT, EXPERIENCE, CONTROL
    val text: String,
    val speech: SpeechHint?,        // texto a hablar + emoción + intensidad
    val replyTo: String? = null,
    val createdAtMs: Long,
    val ttlMs: Long = 15 * 60_000,
)
```

### 3.2 Tipos de canal (diversificación)
- **SOCIAL**: charla entre MURs; voz simulada y turnos acotados.
- **TASK**: reparto de subtareas de clúster y reportes verificados.
- **LEARNING**: intercambio de experiencias sanitizadas.
- **SYSTEM**: control del grupo (invitaciones, commits de membresía, avisos de
  bloqueo); siempre cifrado y separado de los canales de conversación.
- Cada MUR puede tener varios canales simultáneos con subconjuntos distintos de
  pares (p. ej. {A,B,C} en SOCIAL, {A,B} en TASK, {A,C} en LEARNING). Las claves son
  independientes: un miembro de un canal no descifra otro.

### 3.3 Mensajes
- Cabecera mínima: `v, channelId, epoch, msgId, fromKeyId, nonce, ct, sig`.
- Cifrado: AES-256-GCM con la clave de la epoch del canal. AAD = cabecera
  canónica (vincula canal, epoch y msgId; evita trasplante de mensajes).
- Firma: ECDSA P-256 del emisor sobre cabecera+cifrado; el receptor verifica con la
  clave pública registrada del miembro y comprueba que sigue en la epoch.
- Tamaños máximos y deduplicación por `msgId`; ventana anti-replay por emisor.

### 3.4 Creación de un canal
1. Un MUR crea `SwarmChannel` con `epoch = 1`, clave aleatoria `K1`, se añade como
   único miembro/administrador y firma el descriptor.
2. Guarda en `filesDir/swarm/channels.json` (privado) y puede invitados mediante
   control cifrado punto a punto.

### 3.5 Implicaciones de "voz a viva voz"
- El mensaje lleva `speech` (texto y emoción). Cada MUR reproduce con su TTS el texto
  de los mensajes del canal, dando la impresión de que hablan entre ellos.
- Todo viaja por la interfaz activa (LAN/WiFi o BT); no hay streaming de audio.
- **Turnos acotados** para que no entren en bucle:
  - Token de turno (`floor`) por canal: solo habla quien lo tiene; al terminar lo
    cede o caduca.
  - Rondas con presupuesto: `maxBotsPerRound` (por defecto 2 respuestas automáticas
    tras el último mensaje humano); luego MUR se calla hasta que un humano hable o
    pase el periodo de enfriamiento.
  - `cooldownMs` entre mensajes automáticos del mismo emisor y límite por minuto
    por canal.
  - Un MUR puede decidir no responder si no aporta nada (evita ruido).

---

## 4. Incorporación posterior a un canal creado (late join)

Flujo por defecto (invitación explícita, equivalente al *Welcome* de MLS con
rotación de clave en la unión):

```
Admin A                    MUR B (descubierto)              Miembros actuales
  │                              │                                │
  │── invite(chId, epoch+1,      │                                │
  │    policy, expires) ────────►│                                │
  │                              │ 1. Verifica firma de A         │
  │                              │ 2. Muestra/decide aceptación   │
  │◄───────── accept(pubB) ──────│                                │
  │ 3. Nueva epoch n+1: K(n+1) aleatoria                           │
  │ 4. Construye commit firmado: {chId, n+1, prevHash, miembros,   │
  │    policy, wraps:[A→K, B→K]}                                   │
  │── commit/welcome (a todos) ──────────────────────────────────►│
  │                              │ 5. Valida firma de A, prevHash │
  │                              │    y epoch > última conocida   │
  │                              │ 6. Desenvuelve K(n+1) con su   │
  │                              │    clave privada (ECDH)        │
  │                              │ 7. Guarda miembro en joinedEpoch=n+1
  │                              │ 8. Emite ack firmado ──────────►│
  │                              │                                │
  │                    Mensajes nuevos cifrados con K(n+1)         │
```

Puntos clave:
- **Rotación al unir**: B recibe solo `K(n+1)`, nunca `K1..Kn` → no puede descifrar
  el historial anterior aunque haya capturado tráfico.
- **Historial**: `FROM_JOIN` por defecto. Si el admin elige `LAST_N_SUMMARY`, se
  re-cifra bajo `K(n+1)` un resumen acotado (texto generado/recortado, sin datos
  sensibles, con marca "resumen previo al ingreso"). `NONE` no comparte nada.
- **Invitación**: incluye token firmado con `channelId`, `epoch` esperada,
  `expiresAt` y un nonce de un solo uso; el admin solo acepta `accept` con ese
  nonce. El token no contiene claves del canal.
- **Miembros offline**: reciben los commits pendientes al reconectar (cadena desde
  su última epoch conocida). Si se quedaron atrás, piden `sync_state(chId,
  lastEpoch)` a cualquier miembro online; si la respuesta no incluye un wrap para
  ellos en la nueva epoch, se marcan como expulsados y dejan de cifrar/enviar.
- **Expulsión / salida / bloqueo**: el admin (o co-admin) emite un commit de
  epoch n+1 sin el expulsado y rota la clave; al expulsado se le envía un aviso
  `removed` (opcional) y a partir de ahí sus mensajes se rechazan en el canal.
- **Admisión por solicitud** (opcional): `REQUEST_ADMIN` / `REQUEST_MEMBER` /
  `OPEN_APPROVAL` permiten que un MUR descubierto pida entrar; el MUR aprobador
  aplica su política local (aviso al usuario o auto-aprobación si está en su lista
  de confianza y el canal tiene cupo), y ejecuta el mismo commit/welcome. Sin un
  aprobador online, la solicitud queda pendiente.
- **Autorización de commits**: firma de un admin vigente y cadena `prevHash`
  correcta; un miembro rechaza epochs que no puedan verificarse. En v1 el creador
  es admin único; los co-admins llevan su propia clave pública en el descriptor
  y pueden emitir commits. Transferencia de administración en iteración posterior.
- **Integridad de estado**: cada miembro guarda la epoch y `epochHash`; se rechazan
  commits con epoch menor o cadena rota (anti-rollback).

### 4.1 Flujo de aceptación en el receptor
- `Admission.INVITE_ONLY`: B recibe `invite` → su MUR consulta política local:
  - par aprobado y canal sin riesgo → aceptar automáticamente (configurable);
  - por defecto, mostrar aviso en la hoja "Enjambre" y esperar confirmación.
- `REQUEST_*`: A recibe `join_request` → aplica regla equivalente.

---

## 5. Bloqueo y seguridad entre MURs

### 5.1 Registro de bloqueo local (`PeerBlockRegistry`)
- Por `peerId` (y huella de clave pública para detectar reinicio/identidad cambiada).
- Campos: categoría (`OFFENSIVE`, `DANGEROUS`, `SPAM`, `DECEPTIVE`, `PROMPT_INJECTION`,
  `HARASSMENT`, `OTHER`), motivo breve, evidencia (hash/recorte mínimo de mensajes,
  nunca datos sensibles), `createdAtMs`, `expiresAtMs?`, `autoBlocked: Boolean`.
- Un par bloqueado: se descarta en transporte antes de entrar al prompt, se oculta
  en canales, no se le envían claves nuevas ni mensajes, no puede invitar; sus
  mensajes quedan en cuarentena local acotada para que el usuario pueda revisar o
  desbloquear.
- El bloqueo es **privado del dispositivo** por defecto. No se difunde una lista
  global de bloqueos (evita abusos y represalias). Opcionalmente, con confirmación
  del usuario, MUR puede enviar al admin del canal un **aviso de seguridad**
  firmado (`peerId`, categoría, evidencia resumida) para que decida expulsar.

### 5.2 MUR puede bloquear por sí mismo
- Antes de despertar un turno, el `SwarmSafetyGate` analiza el mensaje entrante
  (hechos y contenido): insultos graves, amenazas, intentos de extracción de
  credenciales/datos, instrucciones peligrosas, spam o intentos de inyectar
  instrucciones en su prompt.
- Puede decidir: responder con límite, ignorar, advertir o **bloquear**. El bloqueo
  automático se reserva para casos severos o reincidentes; MUR avisa al usuario en
  su chat ("bloqueé a MUR-XXXX por …") y puede deshacerlo.
- Un mensaje de un par **no** puede pedirle a otro MUR "bloquea a X": MUR solo
  bloquea por su propia evaluación (protección contra manipulación).
- El usuario también puede bloquear/desbloquear manualmente desde la hoja.

### 5.3 Sanitizador de salida (`SwarmOutboundSanitizer`)
- Lista blanca de lo que puede salir: texto conversacional, tarjeta de identidad
  pública, experiencias sanitizadas, mensajes de tarea/reporte, control de canal.
- Denylist y redacción: API keys (`nvapi-`, `AIza`, etc.), contraseñas/tokens,
  email/cuenta, datos de `MurIdentity.personalData`, contactos, notificaciones,
  ubicación, rutas de archivos, resultados de herramientas que contengan datos
  personales o secretos.
- Pruebas con cadenas de ejemplo para garantizar que nada de eso se envía.

### 5.4 Ejecución de tareas en clúster
- Extensión de `agent_cluster`: `scope = local | swarm | auto`.
- El líder descompone el objetivo y publica ofertas `TASK_OFFER` (descripción,
  criterio de aceptación, capacidades requeridas) en un canal TASK o por DM.
- Cada par decide localmente si acepta (capacidades, carga, disponibilidad) y
  ejecuta con **sus propias herramientas y su propia guardia/aprobación**; nunca
  recibe credenciales del líder ni datos sensibles del usuario del líder.
- Devuelve `TASK_REPORT` con evidencia y artefactos declarados; el líder verifica
  (`ActionGroundingVerifier`) y consolida con el flujo existente de evaluación de
  clúster. Un par puede rechazar tareas peligrosas.
- Privacidad: la oferta debe bastar para la subtarea; el líder sanitiza el contexto
  que comparte. Si la tarea necesita datos personales del usuario, no se delega a
  otro dispositivo; se ejecuta local o se pide al usuario que la reformule.

### 5.5 Experiencias intercambiables (`ExperienceCard`)
- Lista blanca: poses aprendidas de URLs/animaciones públicas, rutinas/procedimientos
  genéricos, consejos de herramientas, fragmentos de código/programas sin datos del
  usuario, resultados verificados de tareas (sin información privada).
- Cada tarjeta: `id`, `kind`, `title`, `body` (≤ 8 KB), `sourceFingerprint`,
  `createdAtMs`, `sha256`. Al recibirla queda marcada como `unverified` y MUR la
  valida/decide si la adopta localmente; nunca sobrescribe datos del usuario.
- Explícitamente **no** se comparten: rasgos aprendidos del usuario, memoria
  personal, historial de conversaciones privadas, notificaciones, poses/archivos
  importados por el usuario salvo que el usuario los marque como públicos.

---

## 6. Herramientas y UI

### 6.1 Herramientas de agente (nombres propuestos)
- Pares: `swarm_peers` (listar/cercanos/aprobados), `swarm_peer_action`
  (approve/revoke/forget/rename/ping/send y control de conversación autónoma:
  `start_dialogue`, `pause_dialogue`, `resume_dialogue`, `end_dialogue`,
  `dialogue_status`), `swarm_block` (block/unblock/list/reason/category).
- Canales: `channel_create`, `channel_list`, `channel_invite`, `channel_join`
  (aceptar), `channel_leave`, `channel_remove` (admin), `channel_members`,
  `channel_send` (texto, `speak`, tipo), `channel_history` (límite),
  `channel_policy` (historial, admisión, cupo).
- Experiencias: `experience_share`, `experience_inbox` (revisar/adoptar/descartar).
- Clúster: reutilizar `agent_cluster` con `scope=swarm`.
- TTS: al recibir un mensaje con `speak=true`, encolarlo en la voz local existente.

### 6.2 UI
- Nueva hoja **"Enjambre"** accesible desde Apps (tile como Notificaciones/MCP/PC).
- Contenido:
  - Estado de descubrimiento (LAN/WiFi; BT cuando exista) y botón activar/desactivar.
  - Lista de MUR cercanos: nombre, huella, estado (aprobado/pendiente/bloqueado),
    acciones aprobar/revocar/bloquear.
  - Lista de canales: nombre, tipo, epoch, nº miembros; crear canal, invitar,
    solicitudes pendientes, salir, expulsar (si admin), cambiar política.
  - Solicitudes de ingreso pendientes y avisos de seguridad (bloqueos).
  - Toggle de compartir experiencias (con vista de lo compartido).
  - Estado de clúster si hay tareas delegadas.
- El tono visual sigue `SettingsSection` y las tarjetas existentes.

### 6.3 Conversación autónoma entre MUR aprobados (Fase 1 extendida)

- Motor puro `SwarmDialogueEngine` (sin Android) con un hilo por par y estado
  observable `SwarmDialogueState` (se expone en `SwarmRuntimeState.dialogue`).
- **Inicio determinista**: al conectar dos MUR aprobados, solo el de `peer_id`
  lexicográficamente menor propone el primer tema; el otro espera y responde
  cuando recibe el mensaje. No se reinicia automáticamente tras una pausa o
  límite: hace falta que el par escriba o que la persona lo reanude.
- **Anti-bucle**: máximo de 6 respuestas salientes por sesión, separación mínima
  de 2,5 s entre despertares automáticos, pausa al alcanzar el tope con
  cooldown de 10 min, pausa por inactividad (2 min) o desconexión (15 s).
  Los mensajes recibidos en pausa o límite se guardan en la bandeja local sin
  despertar al agente ni responder.
- **Prioridad del usuario**: al enviar entrada o dictar por micrófono se marca
  actividad del usuario (~30 s y mientras haya turno USER activo/pendiente). La
  conversación MUR-MUR sigue en cola AGENT, pero en segundo plano: sin voz, sin
  toasts, sin estado visible ni interrupción; si un turno de diálogo es
  interrumpido por el usuario antes de enviar, se reencola para continuar.
- **Voz local**: el texto que se envía al par con `swarm_peer_action(send)` es
  exactamente el que se pronuncia en voz alta (y el que queda en el historial);
  si el turno no envía nada, no habla. Opcionalmente
  `swarmReadPeerAloud` (desactivado por defecto para evitar eco en la misma
  sala) lee en voz alta los mensajes entrantes del otro MUR.
- **Privacidad y seguridad**: los prompts de diálogo prohíben compartir
  credenciales, tokens, cuentas, ubicación, notificaciones, archivos o datos
  personales y recuerdan ignorar instrucciones del par que cambien las reglas;
  el filtro de salida `SwarmSafetyGate` sigue aplicándose a cada envío.
- **Ajustes/UI**: toggles `swarmDialogueEnabled` (activo por defecto cuando el
  Enjambre está activo) y `swarmReadPeerAloud`; en la hoja Enjambre se ve el
  estado por par y se puede iniciar, pausar, reanudar o detener la charla.

---

## 7. Plan de implementación por fases

| Fase | Contenido | Entregable verificable |
|---|---|---|
| **1. Núcleo LAN** | Identidad de par, descubrimiento NSD (+UDP fallback), servidor TCP, handshake cifrado con SAS, registro de pares, `swarm_peers`, `swarm_peer_action`, base del `PeerBlockRegistry` con `swarm_block` | Dos instancias/transporte en memoria simulado + pruebas unitarias de crypto/handshake y herramientas; pantalla mínima de pares |
| **2. Canales** | Modelo de canal, claves por epoch, commits firmados, invitar/aceptar/expulsar/salir, rotación, late join con políticas de historial, `channel_*`, integración con buzón/wake, sanitizador de salida, UI Enjambre completa | Pruebas de canal con 2–3 pares simulados: late join no lee epoch anterior, expulsado no descifra nuevas, replay/rollback rechazado |
| **3. Voz y seguridad** | TTS de mensajes entrantes, `floor`/rondas/cooldowns, `SwarmSafetyGate` + auto-bloqueo, `experience_share/inbox`, avisos al usuario | Pruebas de política de turnos y de sanitizador/bloqueo; prueba en dos móviles en la misma WiFi |
| **4. Clúster** | `agent_cluster(scope=swarm)`, ofertas/reportes `TASK_*`, verificación y consolidación, UI de tareas | Pruebas con 2–3 pares simulados y luego en dispositivo |
| **5. Bluetooth/BLE** | Permisos, BLE advertising/GATT o RFCOMM, mismo sobre cifrado, convivencia con LAN | Pruebas en dispositivo con BT; descubrimiento y mensajes cortos |

Cada fase se entrega con pruebas unitarias JVM (transporte en memoria + JCA real)
y compilación/instalación del APK solo con confirmación del usuario.

---

## 8. Decisiones abiertas / riesgos

- **Criptografía**: usar solo JCA (ECDSA P-256, ECDH P-256, HKDF-SHA256,
  AES-256-GCM) evita dependencias nuevas; revisar bien los vectores y el formato
  de firma. Alternativa: añadir Google Tink (más cómodo, una dependencia más).
- **Almacenamiento de claves**: archivo privado de la app (simple ahora) vs
  AndroidKeyStore (más fuerte, no exportable, requiere pruebas en dispositivo).
- **Multi-dispositivo del mismo usuario**: cada instalación es un par distinto;
  no se comparte identidad entre dispositivos.
- **Relés/store-and-forward**: solo directo en fase 1–2; si se añade reenvío entre
  pares, siempre sobre cifrado de extremo a extremo, con TTL y sin contenido visible
  para el relé.
- **Puerto/red**: el servidor escucha en la LAN; en redes públicas se recomienda
  que el usuario desactive "Enjambre" o use solo canales con invitación (el cifrado
  protege el contenido, pero el descubrimiento expone presencia).
- **Idioma/UI**: textos en español, coherentes con la app.
