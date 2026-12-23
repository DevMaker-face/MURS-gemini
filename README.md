<div align="center">

<img src="docs/images/mur-icon.jpg" alt="Logo oficial de MUR" width="96" style="border-radius: 22px;" />

# MUR · presencia digital (Android)

**Compañero digital 3D con voz, memoria viva, herramientas reales y Enjambre cifrado MUR↔MUR.**

![Versión](https://img.shields.io/badge/versi%C3%B3n-v1.5.0-7CC9C1?style=flat-square&labelColor=0B161A)
![Android](https://img.shields.io/badge/Android-API%2026%2B-D99A6C?style=flat-square&labelColor=0B161A)
![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7CC9C1?style=flat-square&labelColor=0B161A)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-D99A6C?style=flat-square&labelColor=0B161A)
![Cifrado](https://img.shields.io/badge/Enjambre-AES--256--GCM-7CC9C1?style=flat-square&labelColor=0B161A)

[Características](#-funcionalidades-principales) · [Interfaz real](#-galería-de-la-interfaz-real) · [Almacenamiento y compactación](#-conciencia-de-almacenamiento-y-compactación) · [Guía rápida](#-guía-rápida-para-usuarios) · [Seguridad](#-seguridad-privacidad-y-sentinel) · [Desarrollo](#-estructura-del-proyecto-y-compilación)

</div>

---

> **Sobre las capturas:** todas las imágenes de `docs/images/` fueron **renderizadas directamente desde los componentes reales de Jetpack Compose** de la aplicación (`MurTheme`, tipografías integradas *Playfair Display* y *Plus Jakarta Sans*, íconos Material 3 y textos reales en español) sin maquetas externas. La escena del avatar 3D (Filament / OpenGL ES) se ejecuta en vivo sobre el dispositivo Android.

---

## ¿Qué es MUR y para qué sirve?

La mayoría de los asistentes de IA son una pantalla de texto fría que olvida quién eres cuando cierras la app. **MUR** está diseñado como una **presencia digital personal nativa en Android**:

- **Rostro, cuerpo y voz propios:** avatar 3D en tiempo real (GLB/VRM) que respira, parpadea, sigue tu mirada, sincroniza labios en español y refleja emociones según el motor PAD.
- **Memoria viva y consciente del espacio:** guarda quién eres (`USER.md`), quién es ella (`SOUL.md`) y los hechos importantes (`MEMORY.md`), y **compacta/resume automáticamente** registros antiguos para cuidar el almacenamiento del teléfono.
- **Agente con herramientas reales bajo tu permiso:** navega la web, lee y analiza documentos compartidos sin abrir instancias duplicadas, gestiona notificaciones (como WhatsApp), redacta `.docx`/`.pdf`, corre scripts en su PC virtual o por SSH, y ejecuta rutinas en segundo plano.
- **Enjambre cifrado y Tablón público del círculo:** conecta varios MUR por WiFi/LAN, Bluetooth o enlace remoto (Firebase, MQTT TLS o HTTPS Relay) con cifrado extremo a extremo **AES-256-GCM**, filtros por categoría en el buzón y **Networking** con autorización explícita entre personas.

---

## 🖼️ Galería de la interfaz real

### Estudio, centro de Apps y motor de IA

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/mur-studio-panel.png" alt="Panel Estudio real de MUR" width="100%" /><br/>
      <sub><b>Estudio · v1.5.0</b><br/>Encuadre (Rostro / Medio / Completo), zoom, avatar GLB/VRM, emoción, voz, Autogestión, Lectura fácil y Modo TV.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mur-apps-hub.png" alt="Panel Apps real de MUR" width="100%" /><br/>
      <sub><b>Centro de Apps</b><br/>Aviso de nueva versión en GitHub, Navegador, Puente, Documentos, Estado, PC, Manos, MCP, Enjambre, Networking, 2º plano y Sentidos.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mur-model-security.png" alt="Panel Modelo y Seguridad real de MUR" width="100%" /><br/>
      <sub><b>Modelo y seguridad</b><br/>Selector Gemini / Otro API / Local, API Key local, Salud de modelos (ping-pong) y Seguridad de acciones.</sub>
    </td>
  </tr>
</table>

### Memoria con compactación, Enjambre, Networking y actualizaciones

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/mur-memory-storage.png" alt="Panel real de Almacenamiento y compactación en Memoria" width="100%" /><br/>
      <sub><b>Memoria y almacenamiento</b><br/>Nivel de presión, barra de uso, áreas protegidas 🔒, <i>Compactar y resumir</i>, <i>Limpieza profunda</i> y editor <code>SOUL.md</code> / <code>USER.md</code> / <code>MEMORY.md</code>.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mur-swarm-sheet.png" alt="Hoja real del Enjambre de MURs" width="100%" /><br/>
      <sub><b>Enjambre de MURs</b><br/>WiFi/LAN, Bluetooth y remoto (Firebase, MQTT, HTTPS Relay), tarjetas <code>mur-card://v1/…</code> y charla autónoma.</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/mur-networking-sheet.png" alt="Hoja real de Networking del círculo y Tablón" width="100%" /><br/>
      <sub><b>Networking y Tablón del círculo</b><br/>Solicitudes, Tablón público, Contactos autorizados, Mi perfil y búsqueda de servicios u oportunidades.</sub>
    </td>
  </tr>
</table>

### Ficha de identidad, actualizaciones en GitHub y control Sentinel

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/mur-identity-updates.png" alt="Ficha de MUR y comprobador real de actualizaciones en GitHub" width="80%" /><br/>
      <sub><b>Actualizaciones desde GitHub</b><br/>Muestra la versión instalada (<code>v1.5.0</code>, build <code>6</code>), novedades de la última release, descarga directa del APK y repositorio configurable.</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/mur-sentinel-approval.png" alt="Tarjeta real de permiso requerido de Sentinel" width="95%" /><br/>
      <sub><b>Aprobación Sentinel</b><br/>Las acciones sensibles (como una limpieza profunda) exigen autorización explícita: <i>Denegar</i>, <i>Permitir una vez</i> o <i>Permitir siempre</i>.</sub>
    </td>
  </tr>
</table>

---

## ✨ Funcionalidades principales

| Área | Qué incluye la app |
| --- | --- |
| **Estudio 3D y voz** | Avatares integrados (`avaturn.glb`, `avaturn2.glb`, `vDroid.vrm`) y soporte para cargar modelos `.glb`/`.vrm` propios. Encuadres **Rostro / Medio / Completo**, zoom táctil, **Modo TV**, motor emocional PAD, sincronización labial en español (`es-CL`, `es-AR`, `es-ES`, `es-MX`) y voz local o Gemini. |
| **Cerebro e IA** | **Gemini (Firebase AI Logic / API Key propia)**, proveedores **compatibles con OpenAI** (18 precargados en `providers.json`) o modo **Local** sin API. Incluye **Salud de modelos** con detección de latencia y modelos obsoletos. |
| **Almacenamiento y compactación** | Auditoría real de disco (`StatFs` + `StorageManager.getAllocatableBytes`), clasificación de presión (*Óptimo / Moderado / Alto / Crítico*), compactación en 3 niveles (*Poda segura*, *Compactar y resumir*, *Limpieza profunda*) y ejecución automática durante la rutina de sueño. |
| **Enjambre MUR↔MUR** | Transporte por **WiFi/LAN** (mDNS + UDP), **Bluetooth** (BLE + L2CAP/RFCOMM) y **remoto** (**Firebase con Google Sign-In**, **MQTT TLS** o **HTTPS Relay**). Cifrado **AES-256-GCM**, código de verificación de 6 dígitos, tarjetas `mur-card://v1/…`, canales grupales, bloqueo local y **buzón filtrable** (*Todos*, *Mensajes*, *Tablón*, *Networking*). |
| **Networking y Tablón público** | Separa los nodos MUR de los contactos humanos reales. Permite publicar búsquedas de trabajo o servicios en el **Tablón público del círculo**, recibir coincidencias y **pedir contacto directo** con autorización explícita de ambas personas. |
| **Documentos compartidos** | Recibe archivos y documentos compartidos desde otras apps en segundo plano sin colgar la interfaz y en modo **`singleTask`** para evitar instancias duplicadas de MUR. |
| **Autogestión y Lectura fácil** | Optimización automática de CPU/GPU, sensores (`SENSOR_DELAY_NORMAL` con throttling), WebView en pausa, Enjambre de bajo consumo y bloqueos condicionales según batería, RAM y temperatura. Incluye perfiles (*Auto / Ahorro / Equilibrado / Máximo*), **Modo sencillo (Lectura fácil)** para principiantes y adultos mayores (subtítulos grandes, voz pausada y guías claras de un toque) y herramienta `mur_settings` respetando Sentinel. |
| **Actualizaciones desde GitHub** | Comprobación automática o manual de releases en GitHub desde `Apps` → `MUR` (con versión semántica visible `v1.5.0` y build `6`), aviso en `Apps`, notas de versión y acceso directo al APK. |
| **Navegador en vivo** | WebView integrado en el estudio; ante contraseñas, CAPTCHA o verificación en 2 pasos te cede el control con **TU TURNO**. |
| **Puente de notificaciones** | Compatible con WhatsApp, Telegram, X, TikTok, YouTube, Instagram, Threads, Messenger, Discord, Signal, Snapchat, LinkedIn, Slack, Teams, Reddit, Bluesky, SMS, Gmail, Outlook y cualquier app que exponga `RemoteInput` (incluyendo `WearableExtender`); incluye filtros `messaging` / `replyable`, reglas por remitente y respaldo a abrir la app si no hay respuesta directa. |
| **PC de MUR y Holograma** | Sandbox para scripts (**JavaScript** con Rhino y **shell** `.sh`), generación de **Word (`.docx`)** y **PDF**, SSH hacia **Termux** o servidores Linux propios y vista **Holo**. |
| **Manos (Accesibilidad)** | Operador opcional de pantalla con reglas estrictas que bloquean contraseñas y pagos. |
| **Sentidos y cámara** | Sensores de movimiento/entorno y **Conciencia visual** opcional que procesa fotogramas en memoria **sin guardar fotos en el dispositivo**. |
| **MCP, Skills y Rutinas** | Conectores externos vía **MCP** (JSON-RPC 2.0), habilidades `SKILL.md`, y rutinas periódicas con outbox durable y ejecución en 2º plano. |

---

## 🧠 Conciencia de almacenamiento y compactación

Como MUR genera programas, tareas, resúmenes de documentos, sesiones de sub-agentes y caché temporal, incorpora un motor de compactación inspirado en cuatro referencias de la industria:

- **Memoria jerárquica con herramientas (MemGPT / Letta):** MUR conoce en su contexto cuánto ocupa, cuánto espacio libre/asignable queda y qué elementos son compactables, además de contar con las herramientas `storage_status` (`SAFE`) y `storage_compact` (`MODERATE`, elevada a `SENSITIVE` en modo agresivo).
- **Compactación determinista por etapas (Hermes Agent):** primero poda barato (archivos `.tmp` huérfanos, caché vencida, mensajes procesados del buzón), luego protege límites críticos y por último agrupa y resume registros antiguos.
- **Presupuestos Markdown con deduplicación (OpenClaw):** `MEMORY.md` elimina bullets duplicados preservando encabezados y hechos recientes, y se acota por tamaño en bytes.
- **Medición real en Android:** combina `StatFs` (espacio físico libre) con `StorageManager.getAllocatableBytes()` (API 26+, incluye caché purgable por el sistema).

### Modos y datos protegidos

| Modo | Riesgo Sentinel | Qué hace |
| --- | --- | --- |
| **Poda segura** | `SAFE` / `MODERATE` | Elimina `.tmp` huérfanos (`> 10 min`), limpia caché expirada (respetando `*.lock`), migra `data/memory.md` antiguo a `MEMORY.md` y poda mensajes ya procesados del buzón. |
| **Compactar y resumir** *(auto al dormir)* | `MODERATE` | Todo lo anterior más archivo resumido de tareas `done` antiguas, deduplicación de programas y `MEMORY.md`, recorte de notas largas, resúmenes viejos, rasgos de baja prioridad y sesiones finalizadas. |
| **Limpieza profunda** | `SENSITIVE` *(pide permiso)* | Todo lo anterior con umbrales más estrictos y eliminación de temporales antiguos del workspace (`*.tmp`, `*.bak`, `*.old`, `*.log` `> 24 h`). |

> **Nunca se eliminan ni sobrescriben:** `SOUL.md`, `USER.md`, reglas de notificaciones/documentos, identidad/pares/bloqueos del Enjambre, perfiles y contactos de Networking, avatares 3D, tareas abiertas ni sesiones activas de sub-agentes.

---

## Guía rápida para usuarios

Sigue estos pasos en orden la primera vez; no necesitas conocimientos técnicos.

### 1. Instalar y conceder permisos básicos
1. Instala el APK de **MUR** y ábrela.
2. Concede **Micrófono** (voz) y **Notificaciones** (avisos y rutinas).
3. *(Recomendado)* En **Ajustes de Android → Aplicaciones → MUR → Batería**, elige **Sin restricciones** para que las rutinas y el Enjambre funcionen puntuales.

### 2. Crear tu perfil y la memoria viva
1. Ve a **`Apps` → `Estado` → `Memoria`**.
2. Selecciona **`Quién eres` (`USER.md`)**, añade tu nombre, horarios y preferencias en líneas cortas y pulsa **Guardar**.
3. También puedes decirle cosas por voz o texto (*"Recuerda que los martes tengo reunión a las 10"*) para que las anote en **`MEMORY.md`**.
4. Desde esta misma pestaña puedes vigilar el uso de disco en **Almacenamiento y compactación** y ejecutar compactación manual cuando quieras.

### 3. Configurar la ficha de MUR y actualizaciones
1. Ve a **`Apps` → `MUR`**.
2. Completa **Nombre**, **Nacimiento (`aaaa-mm-dd`)** y descripción en **Su ficha personal**, luego pulsa **Guardar ficha**.
3. *(Opcional)* Configura su **cuenta de Google** con contraseña de aplicación (con verificación en 2 pasos).
4. En **Actualizaciones en GitHub**, verifica tu versión actual (`v1.5.0`) y pulsa comprobar cuando quieras revisar nuevas releases.

### 4. Elegir el cerebro (IA) y personalizar el estudio
1. En **`Modelo`**, elige **Gemini**, **Otro API** (OpenAI-compatible) o **Local**, y mantén **Seguridad de acciones** en **`Equilibrado`**.
2. En **`Estudio`**, selecciona tu avatar (`.glb`/`.vrm`), encuadre, distancia de cámara y voz en español.

### 5. Conectar varios MUR (Enjambre) y usar el Tablón
1. Abre **`Apps` → `Enjambre`** y activa **`Activar Enjambre`**.
2. Usa **WiFi** (misma red), **Bluetooth** (cerca sin WiFi) o **Comunicación a distancia** (**Firebase** con Google Sign-In, **MQTT** o **HTTPS Relay**).
3. Comprueba que el **código de verificación de 6 dígitos** coincida en ambos teléfonos y pulsa **`Aprobar`**.
4. Usa los filtros de la **Bandeja del Enjambre** (*Todos*, *Mensajes*, *Tablón*, *Networking*) para no mezclar charlas con eventos del círculo.
5. Para oportunidades laborales o servicios, abre **`Apps` → `Networking` → `Tablón`** y pide contacto directo desde cada coincidencia que te interese.

### 6. Segundo plano y permisos opcionales
- **`Apps` → `2º plano`:** mantiene rutinas y Enjambre activos con bajo consumo.
- **`Apps` → `Puente`:** habilita acceso a notificaciones (p. ej. WhatsApp).
- **`Apps` → `Manos`:** habilita el servicio de accesibilidad **MUR Manos** si quieres que toque la pantalla por ti.

---

## 🛡️ Seguridad, privacidad y Sentinel

| Modo Sentinel | Comportamiento | Recomendado para |
| --- | --- | --- |
| **Cauteloso** | Pide confirmación casi para cualquier acción que modifique datos o salga del chat. | Primeros días o datos muy sensibles. |
| **Equilibrado** *(por defecto)* | Permite acciones seguras y exige permiso en acciones sensibles (envíos, borrados, scripts, SSH, limpieza profunda). | Uso diario. |
| **Allow all** | Desactiva confirmaciones de Sentinel. | Solo usuarios avanzados en entornos controlados. |

- **Local por defecto:** memoria, ficha, tareas, bandeja y archivos de la PC de MUR viven en el almacenamiento privado del teléfono.
- **Sin telemetría propia:** solo hay tráfico externo cuando activas un servicio (Gemini/Firebase, proveedor OpenAI, MQTT, GitHub Releases o SSH/MCP).
- **Sin credenciales en memoria ni cámara en disco:** `SOUL.md`, `USER.md` y `MEMORY.md` bloquean patrones de claves/tokens; la *Conciencia visual* descarta cada fotograma tras analizarlo en memoria.
- **Enjambre cifrado y aislado:** mensajes **AES-256-GCM**, verificación mutua de 6 dígitos, bloqueo local silencioso y reglas `firestore.rules` vinculadas a tu sesión de Google.

---

## Solución rápida de problemas

| Problema | Solución |
| --- | --- |
| **No aparece el otro MUR** | Verifica que ambos tengan **`Activar Enjambre`** encendido y estén en la misma WiFi (sin aislamiento de invitados), o activa **Bluetooth** / **Comunicación a distancia** (Firebase/MQTT). |
| **Al compartir un archivo se abría otra pantalla de MUR** | Corregido en la versión actual usando `singleTask` y cola de documentos en segundo plano. |
| **MUR no habla en voz alta cuando recibe mensajes del Enjambre** | Es intencional para no interrumpirte; las charlas entre MUR ocurren en segundo plano salvo avisos prioritarios. |
| **El almacenamiento está subiendo** | Abre **`Apps` → `Estado` → `Memoria`** y pulsa **Compactar y resumir** (o deja que la rutina de sueño compacte automáticamente). |
| **Las rutinas no llegan a la hora exacta** | Desactiva la optimización de batería para MUR en Ajustes de Android y mantén activo **`2º plano`**. |

---

## 🛠️ Estructura del proyecto y compilación

```text
app/src/main/java/com/example/
├── audio/             Reconocimiento de voz y síntesis (local + Gemini)
├── avatar3d/          Renderer Filament, calibración y física táctil
├── browser/           Navegador en vivo con hand_over (TU TURNO)
├── capabilities/
│   ├── agent/         Orquestador, AgentMailbox y sesiones de sub-agentes
│   ├── avatars/       Catálogo GLB/VRM, BoneMapper y alias faciales
│   ├── background/    Rutinas, outbox durable, SleepRoutineManager y presencia
│   ├── config/        Configuración unificada (DataStore / JSON)
│   ├── context/       Contexto operativo y estado del entorno
│   ├── documents/     Bandeja compartida, extracción y análisis sin bloqueos
│   ├── guard/         Sentinel: niveles de riesgo y aprobaciones dinámicas
│   ├── hands/         Servicio de accesibilidad (Manos)
│   ├── identity/      Ficha personal y cuenta de Google opcional de MUR
│   ├── mcp/           Cliente MCP (JSON-RPC 2.0) y catálogo
│   ├── memory/        SOUL.md / USER.md / MEMORY.md y StorageCompactionEngine
│   ├── models/        Registro multi-modelo y salud del clúster
│   ├── networking/    Perfil público, contactos autorizados y Tablón del círculo
│   ├── pc/            PC virtual (JS Rhino, shell, .docx, .pdf, SSH/Termux)
│   ├── providers/     Catálogo de proveedores y slots de modelo
│   ├── sensors/       Sensores del estudio
│   ├── shell/         Shell acotado con aprobación Sentinel
│   ├── swarm/         Enjambre cifrado (LAN, BT, Firebase, MQTT, HTTPS Relay)
│   ├── updates/       Comprobador de versiones/releases en GitHub
│   └── vision/        Conciencia visual puntual en memoria
├── data/              Clientes Gemini / OpenAI-compatible y MurLocalStore
├── domain/            Herramientas, esquemas, ánimo PAD y lipsync
├── notifications/     Puente de notificaciones y respuestas rápidas
└── ui/                Interfaz Jetpack Compose (Material 3) y tema oscuro
```

### Requisitos y comandos

- **JDK 21** y Android SDK (`compileSdk 36`, `minSdk 26`, `targetSdk 36`, `build-tools 36.0.0`).
- Versión actual: `versionName = "1.5.0"` · `versionCode = 6` (mostrada como `V 1.5.0`).
- **Regla de versionado (`V X.Y.Z`):**
  - **`+1.0.0` (Mayor):** implementación mayor o cambio de funcionamiento base.
  - **`+0.1.0` (Menor):** nueva implementación o mejora en funciones avanzadas.
  - **`+0.0.1` (Parche):** ajustes menores, interfaz o correcciones puntuales.
- Configura claves privadas vía variables de entorno / panel **Secrets** (`BuildConfig`), nunca en el código fuente.

```bash
./gradlew assembleDebug          # Generar APK de depuración
./gradlew testDebugUnitTest      # Ejecutar pruebas unitarias JVM y Robolectric
```

Para regenerar las capturas reales de la interfaz dentro de `docs/images/` sin emulador:

```bash
./gradlew :app:testDebugUnitTest --tests "com.example.UiScreenshotGeneratorTest"
```

---

## Licencia y atribución

- **Licencia:** uso propietario — revisa todos los términos en [`LICENSE`](LICENSE). `Copyright (c) 2026 DevMaker-face. Todos los derechos reservados.`
- **Atribución:** el diseño de varias capacidades de agente (Sentinel, skills `SKILL.md`, memoria viva en Markdown, outbox durable, catálogo de proveedores, `hand_over` del navegador y operador de pantalla) está inspirado en [nanoMuse](https://github.com/nano-muse/nanoMuse) (`GPL-3.0-or-later`). No se copió código de ese proyecto: cada componente fue implementado en Kotlin dentro de la arquitectura propia de MUR.
