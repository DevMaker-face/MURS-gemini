# MUR · presencia digital (Android)

Aplicación nativa para Android escrita en **Kotlin** y **Jetpack Compose**. Es **una sola aplicación**: la presencia digital de MUR (avatar expresivo, voz y ánimo propios) con las capacidades de un agente personal integrado dentro.

> Repo de trabajo: `MUR-IA`. Fusiona la base gráfica de `mur` con las capacidades de agentes personales estudiadas en [nanoMuse](https://github.com/nano-muse/nanoMuse) (ver [Atribución](#atribución)).

## Características principales

### Presencia (la cara de MUR)

- **Escenario digital expresivo (`PresenceAvatarCanvas`)**: avatar articulado en tiempo real con iluminación radial de estudio, respiración continua, parpadeo natural, seguimiento de mirada táctil, encuadres de cámara (`Rostro`, `Medio`, `Completo`), dos estilos visuales (`avaturn` y `avaturn2`) y sincronización labial por visemas (`LipsyncEs`).
- **Motor emocional PAD (`MoodEngine`)**: estado afectivo persistente (`valencia`, `energía`, `tensión`, `vínculo`), calibración de 9 emociones, prosodia adaptativa y registro histórico.
- **Voz en español (`SpeechController` + `GeminiVoiceSynthesizer`)**: dictado por micrófono y síntesis local regional (`es-CL`, `es-AR`, `es-ES`, `es-MX`) más voz natural de Gemini con estilo emocional.
- **Director JSON (`DirectorParser`)**: cada respuesta lleva emoción, gestos, cuerpo y pose; las poses se aprenden y reutilizan.
- **Canal de cuerpo dual + calibración del avatar**: la coreografía ya no depende solo del JSON de conversación — un **modelo dedicado** (segunda comunicación, `capabilities/body/BodyDirector`) ve exactamente lo que MUR dijo y comanda su cuerpo con los huesos **verificados por calibración en cada carga de avatar** (huesos reales, huesos inexistentes, morphs faciales, visemas y reposo de brazos, `avatar3d/AvatarCalibration`). El prompt avisa cuando una orden de pose pidió huesos que no existen (circuito cerrado), y el chip **Cuerpo: dual/principal** del panel conmuta el canal. Parse público solo-cuerpo `DirectorParser.parseBodyDirective`; tope de 30 huesos por pose.

### Cerebro y modelos

- **`MurBrainRepository`**: Firebase AI Logic (Gemini) con respaldo automático, o **tu propio proveedor** compatible con OpenAI. System prompt en **prefijo estático + sufijo dinámico** (prefix caching).
- **Catálogo de proveedores (`assets/providers.json`)**: 18 proveedores con URL base, página de clave y capacidades; **4 slots de modelo** (chat / manos / imagen / vídeo) con resolución *Automatic*.
- **`AgentRuntime`**: fachada estable del cerebro; la UI no conoce el motor subyacente.

### Capacidades del agente

- **Sentinel (`capabilities/guard`)**: cada tool declara riesgo (`safe`/`moderate`/`sensitive`) que puede subir según sus argumentos; tarjeta de aprobación **Denegar / Permitir una vez / Permitir siempre**, permisos persistentes por `tool:acción` y tres modos: **Cauteloso**, **Equilibrado** y **Allow all** (desactiva todas las seguridades).
- **Skills en formato Agent Skills (`SKILL.md`)**: catálogo con escalera (`api`/`cli`/`web`/`browser`/`gui`/`mixed`), cuerpo bajo demanda y creación/edición/borrado siempre con aprobación.
- **Memoria viva en Markdown (`capabilities/memory`)**: `SOUL.md` (quién es MUR), `USER.md` (quién eres) y `MEMORY.md` (hechos), con unión determinista de bullets, revisión optimista, tope de tamaño y rechazo de credenciales.
- **PC de MUR (`capabilities/pc`)**: su propia computadora —un disco privado donde programar de verdad: escribe y ejecuta programas (**JavaScript** con motor Rhino en sandbox sin acceso a clases Java, y **shell** `.sh` con entorno saneado), ciclo escribir → ejecutar → corregir, y fábrica de documentos reales: **Word (`.docx`)** con OOXML propio y **PDF** nativo desde Markdown. La ventana **PC** muestra el disco, edita y ejecuta programas con salida en vivo, y abre o comparte documentos (FileProvider acotado al workspace). Tools `pc_file` / `pc_run` / `pc_doc` / `pc_open` bajo Sentinel: ejecutar programas y borrar archivos piden aprobación.
- **Linux real por SSH (`capabilities/pc`)**: la PC de MUR se conecta a Linux de verdad —**Termux** en el propio teléfono (localhost:8022, detectado al instalarlo) o **servidores SSH** que la persona configure (host, puerto, usuario, contraseña o clave PEM). Tools `pc_machines` / `pc_ssh` para ver el inventario y ejecutar comandos profesionales (node, python, git, pandoc, gcc, **opencode**…); cada ejecución pide aprobación. La ventana PC incluye ejecutor rápido de comandos, alta de máquinas y prueba de conexión. **Python (`.py`)**: `pc_run` con `machine=` transfiere el script en base64 y lo ejecuta con `python3` (o `sh` / `node`) en la máquina Linux — programar y ejecutar como una persona.
- **Agencia multi-modelo (`capabilities/models`)**: registro **persistente** de los modelos del proveedor configurado. `model_resync` detecta modelos nuevos; `model_classify` los prueba **una sola vez** por capacidades —texto, y código que se **ejecuta de verdad en la PC de MUR** (calificación 0-10)—; `model_delegate` asigna subtareas al modelo adecuado según su clasificación; los modelos que dan **404 se eliminan solos** de la lista. MUR puede combinar varios modelos en una misma tarea.
- **Conciencia de herramientas**: cada turno el system prompt incluye un digest del estado real (PC, máquinas Linux y su sshd, modelos registrados, MCP), y doctrina de **investigar y construir**: si no puede hacer algo, lo investiga en internet y lo construye (programa en su PC, skill nueva o conector MCP) en vez de rendirse.
- **Holograma de la PC (`ui/hologram`)**: cuando MUR trabaja en su PC, el estudio proyecta su pantalla como un **holograma** —panel de luz con scanlines, partículas, corchetes HUD, teclado de luz que se enciende con cada pulsación y onda de toque: MUR interactúa con él (su actividad se proyecta en vivo) y la persona puede tocarlo para abrir la ventana PC. Se fija/libera con el botón **Holo** del panel y tiene **interruptor de apagado** en la ventana PC (preferencia persistida): todas las emisiones van en `runCatching` y el paquete es aislado, así que desactivarlo (o `git revert` del commit, o el tag `pre-holograma`) deja la app intacta.
- **Sistema de avatares (`capabilities/avatars` + `avatar3d`)**: MUR puede **cambiar su cuerpo**: avatares personalizados **GLB o VRM** con esqueleto (VRM = GLB + extensiones, detectado por el inspector) que se cargan desde la persona (*+ Cargar avatar…* en el panel) o desde MUR misma (`avatar_load` descarga y valida desde una URL; los **ZIP** de Rocketbox/VTubeMe se desencajetan solos). **Catálogo libre integrado** (`avatar_search` / `avatar_details` sobre shapeweld.com, +1500 VRM CC0/MIT/CC-BY): búsqueda por colección (vroid, rocketbox con caras ARKit, grifter, voxel, kaykit…) o por nombre, ficha exacta con descarga directa y **visor web para ver el avatar moverse antes de cargarlo**. El **BoneMapper** traduce convenciones ajenas (Mixamo, Blender, **VRoid estándar `J_Bip_*`** con Chest→Spine1/UpperChest→Spine2, **VRoid custom** con perfil piernas/pulgar, Little→Pinky, ToeBase) al naming del rig de MUR para que las **poses aprendidas muevan al avatar nuevo**; `AvatarMorphAliases` traduce expresiones VRM/VRoid (Blink/Joy/AA…, capa facial `Face.M_F*_Fcl_*` con sus vocales para lipsync) a los morphs globales de MUR. **Esqueleto completo expuesto**: las poses usan los 54 huesos reales (22 centrales + 30 de dedos + 2 toes) con hasta **30 huesos por pose**. Incorporados: **avaturn, avaturn2, rin (VRM) y sendagaya (VRoid)**. El renderer carga desde `filesDir`/assets con el mismo pipeline Filament. **Rollback en runtime**: si un avatar falla al renderizar, MUR vuelve sola a `avaturn` (tags `pre-avatar-system` / `pre-vrm-bones`). Tools `avatar_list` / `avatar_set` / `avatar_load` / `avatar_search` / `avatar_details`.
- **Identidad y cuenta de Google (`capabilities/identity`)**: MUR tiene su **ficha personal** —nombre, fecha de nacimiento (semilla: cumple 22 el 19/12/2026) y datos que ella misma designa una vez— con la **edad calculada sola desde la fecha actual** (envejece sin que nadie actualice nada). Tools `identity_read` / `identity_update` (ella la edita por chat) y su cuenta de Google propia: credenciales solo en el disco privado de la app, y `gmail_login` entra a accounts.google.com con **su navegador real** escribiendo usuario y contraseña directamente (la contraseña nunca pasa por el modelo ni el chat); si Google pide verificación extra, pasa el control con la tarjeta **TU TURNO**. Todo se gestiona desde el botón **MUR** del panel (tag `pre-mur-identity`).
- **MCP (`capabilities/mcp`)**: cliente JSON-RPC 2.0 sobre streamable HTTP (JSON y SSE), descubrimiento de tools, nombres locales `servidor__tool`, riesgo por servidor y **catálogo de conectores**.
- **Rutinas y feed diario (`capabilities/background`)**: cadencia `daily 08:00` / `weekdays 07:30` / `weekly mon 09:00` / `monthly 1 09:00`, **outbox durable at-least-once**, reprogramación al reiniciar y brief matutino sin tools con evidencia citada.
- **Ejecución con la app cerrada (`HeadlessBrain`)**: el worker reconstruye el pipeline completo (store, guard, MCP, tools, cerebro) y aplica App Check por su cuenta; las herramientas que exigen pantalla se posponen con mensaje claro.
- **Manos (`capabilities/hands`)**: servicio de accesibilidad que lee la estructura de la ventana como elementos numerados y ejecuta `tap` / `type` / `swipe` / `back` / `home`, con límite de pasos, detección de bucles y reglas duras contra contraseñas y pagos.
- **Navegador con `hand_over` (`MurBrowserController`)**: traspaso del control a la persona para logins, CAPTCHA o pagos, con tarjeta "TU TURNO" y expiración automática. **Conciencia real del navegador**: cada turno MUR sabe si está abierto o cerrado, dónde se muestra (su estudio o la hoja de la persona), si está cargando y quién tiene el control; la tool `browser_status` consulta el estado en vivo bajo demanda.
- **Shell acotado (`capabilities/shell`)**: comandos bajo el UID de la app con patrones destructivos bloqueados, entorno saneado sin credenciales y aprobación siempre requerida.
- **Puente de notificaciones**, búsqueda web con fuentes, acciones de Android, tareas, programas y aprendizaje del usuario.

## Estructura

```
app/src/main/java/com/example/
├── avatar3d/          renderer Filament y física táctil del avatar
├── audio/             dictado y síntesis de voz
├── browser/           navegador en vivo, estudio de video y correo
├── capabilities/      ← capacidades del agente (integradas)
│   ├── agent/         AgentRuntime + HeadlessBrain
│   ├── avatars/       biblioteca GLB + inspector + BoneMapper + AvatarControl
│   ├── background/    cadencia, rutinas, outbox durable, scheduler
│   ├── config/        MurConfigStore (configuración unificada)
│   ├── guard/         Sentinel: riesgo, aprobaciones y permisos
│   ├── hands/         servicio de accesibilidad y operador de pantalla
│   ├── mcp/           cliente MCP, managers y catálogos
│   ├── memory/        documentos vivos SOUL/USER/MEMORY
│   ├── pc/            la PC de MUR: disco, runner JS/shell, Word/PDF
│   ├── providers/     catálogo de proveedores y slots de modelo
│   └── shell/         shell acotado
├── data/              cerebro, persistencia y cliente OpenAI-compatible
├── domain/            tools, esquemas, ánimo, director, lipsync
├── notifications/     puente de notificaciones del sistema
└── ui/                Compose: avatar, paneles, sheets y theme
```

## Compilar

```bash
./gradlew assembleDebug          # APK de depuración
./gradlew assembleRelease        # APK de release (firmado con debug.keystore)
./gradlew testDebugUnitTest      # pruebas unitarias
```

Requiere **JDK 21** y el SDK de Android con `platform-36` y `build-tools 36.0.0` (ruta en `local.properties`).

En el teléfono, activa en *Ajustes*: micrófono, notificaciones, **accesibilidad → MUR Manos** (solo si vas a usar las Manos) y desactiva la optimización de batería para que las rutinas puntualicen.

## Atribución

Las capacidades de agente de MUR están inspiradas en el diseño de [nanoMuse](https://github.com/nano-muse/nanoMuse) (GPL-3.0-or-later): Sentinel y aprobaciones, skills en formato Agent Skills, memoria viva en Markdown, outbox durable at-least-once, catálogo de proveedores con slots, hand_over del navegador y operador de pantalla. **No se copió código**: cada pieza fue reescrita desde cero en Kotlin dentro de la arquitectura de MUR; las menciones a nanoMuse quedan solo en los comentarios del código como referencia de diseño.

Presencia digital original: avatar, voz, ánimo y estética propios de `DevMaker-face/MUR`.
