# MUR · presencia digital (Android)

![MUR — Estudio digital 3D con avatar expresivo, voz y panel de control](docs/images/mur-hero-studio.jpg)

> **MUR** es una aplicación nativa para Android (Kotlin + Jetpack Compose) que reúne en un solo lugar a **tu compañero digital 3D con voz y estado de ánimo propios** y a un **agente personal con herramientas reales** que vive en tu teléfono y puede comunicarse de forma cifrada con otros MUR.

> **Nota sobre las imágenes:** las imágenes incluidas en `docs/images/` son **vistas ilustrativas** diseñadas a partir de la estética real de la app (tema oscuro, acentos aqua y cobre). Si deseas usar capturas directas de tu teléfono, solo tienes que guardarlas con los mismos nombres dentro de `docs/images/`.

---

## Índice

1. [¿Qué es MUR y para qué sirve?](#qué-es-mur-y-para-qué-sirve)
2. [Funcionalidades y aplicaciones incluidas](#funcionalidades-y-aplicaciones-incluidas)
3. [Guía rápida para usuarios (sin conocimientos técnicos)](#guía-rápida-para-usuarios-sin-conocimientos-técnicos)
   - [Paso 1 · Instalar y dar permisos básicos](#paso-1--instalar-y-dar-permisos-básicos)
   - [Paso 2 · Crear tu perfil de usuario](#paso-2--crear-tu-perfil-de-usuario)
   - [Paso 3 · Crear el perfil y la identidad de tu MUR](#paso-3--crear-el-perfil-y-la-identidad-de-tu-mur)
   - [Paso 4 · Elegir el cerebro (IA)](#paso-4--elegir-el-cerebro-ia)
   - [Paso 5 · Personalizar avatar, encuadre y voz](#paso-5--personalizar-avatar-encuadre-y-voz)
   - [Paso 6 · Conectar varios MUR (Enjambre)](#paso-6--conectar-varios-mur-enjambre)
   - [Paso 7 · Dejar a MUR trabajando sola en segundo plano](#paso-7--dejar-a-mur-trabajando-sola-en-segundo-plano)
4. [Seguridad, privacidad y términos de uso](#seguridad-privacidad-y-términos-de-uso)
5. [Solución rápida de problemas comunes](#solución-rápida-de-problemas-comunes)
6. [Estructura del proyecto y compilación (desarrolladores)](#estructura-del-proyecto-y-compilación-desarrolladores)
7. [Licencia y atribución](#licencia-y-atribución)

---

## ¿Qué es MUR y para qué sirve?

La mayoría de los asistentes de IA son una pantalla de texto fría que olvida quién eres cuando cierras la app. **MUR** está pensado para sentirse y trabajar como una **presencia digital personal**:

- **Tiene rostro, cuerpo y voz:** un avatar 3D expresivo en tiempo real que respira, parpadea, te sigue con la mirada, mueve los labios al hablar y cambia de ánimo contigo.
- **Te conoce y se acuerda de ti:** guarda en archivos simples y editables quién eres tú (`USER.md`), quién es ella (`SOUL.md`) y los hechos importantes que le vas contando (`MEMORY.md`).
- **Actúa con tu permiso:** puede navegar la web, leer y responder notificaciones (como WhatsApp), programar documentos Word/PDF o scripts en su propia PC virtual, controlar la pantalla si tú activas las *Manos* y ejecutar rutinas diarias incluso con la app cerrada.
- **Habla con otros MUR de forma privada:** mediante el **Enjambre**, dos o más teléfonos con MUR pueden encontrarse por WiFi, Bluetooth o a distancia (datos móviles / otra ciudad) con **cifrado extremo a extremo** y aprobación mutua.

### Usos cotidianos

- Asistente diario con **resumen matutino**, recordatorios y rutinas automáticas.
- Compañero de conversación por **voz en español** (`es-CL`, `es-AR`, `es-ES`, `es-MX`) o texto.
- **Puente de notificaciones** para saber qué llegó a WhatsApp y responder rápido sin cambiar de app.
- **Pequeño estudio de trabajo** para redactar `.docx` / `.pdf`, buscar en la web o ejecutar scripts en Termux / servidores SSH propios.
- **Comunicación segura entre dispositivos propios o de confianza** (tu teléfono + tu tablet, o tu MUR con el MUR de un familiar o socio).

---

## Funcionalidades y aplicaciones incluidas

| Área | Qué incluye en la app |
| --- | --- |
| **Estudio 3D y voz** | Avatares incluidos (`avaturn.glb`, `avaturn2.glb`, `vDroid.vrm`) y soporte para cargar modelos GLB/VRM propios o del catálogo integrado. Encuadres **Rostro / Medio / Completo**, zoom táctil, **Modo TV**, motor emocional PAD, sincronización labial en español, voz local o Gemini con estilo emocional. |
| **Cerebro e IA** | Funciona con **Firebase AI Logic (Gemini)**, con tu propio proveedor **compatible con OpenAI** (18 proveedores precargados en `providers.json`) o en modo **Local** (sin API). Incluye panel **Salud de modelos** para detectar modelos activos u obsoletos. |
| **Perfil y memoria viva** | Ficha de identidad de MUR (`Apps` → **MUR**), cuenta de Google opcional para ella, y tres documentos legibles en `Apps` → **Estado** → **Memoria**: `SOUL.md` (quién es MUR), `USER.md` (quién eres tú) y `MEMORY.md` (hechos y agenda). |
| **Enjambre MUR-MUR** | Conexión por **WiFi/LAN** (mDNS + UDP), **Bluetooth** (BLE + L2CAP/RFCOMM) y **comunicación a distancia** seleccionable entre **Firebase (con Google Sign-In)**, **MQTT (TLS)** o **HTTPS Relay**. Cifrado **AES-256-GCM**, código de verificación de 6 dígitos, tarjetas `mur-card://v1/…`, canales grupales, bloqueo local y **hora de recepción en cada mensaje** (`HH:mm` o `dd/MM HH:mm`). |
| **Navegador en vivo** | Navegador integrado dentro del estudio. Cuando una web pide contraseña, CAPTCHA o verificación en 2 pasos, MUR te cede el control con la tarjeta **TU TURNO**. |
| **Puente de notificaciones** | Lee tus notificaciones entrantes (con prioridad opcional para WhatsApp), permite leerlas en voz alta, responder desde el panel o silenciar remitentes. |
| **PC de MUR y Holograma** | Espacio privado donde MUR crea y ejecuta scripts (**JavaScript** y **shell** `.sh`), genera **Word (`.docx`)** y **PDF**, y puede conectarse por **SSH** a **Termux** o servidores Linux propios. Incluye el botón **Holo** para proyectar su actividad como holograma. |
| **Manos (Accesibilidad)** | Servicio opcional que permite a MUR ver elementos de la pantalla y tocar/escribir/deslizar por ti con reglas duras contra contraseñas y pagos. |
| **Sentidos y cámara** | Sensores del dispositivo (movimiento, entorno, pulso si está disponible) y **Conciencia visual** opcional que analiza un fotograma puntual en memoria **sin guardar fotos en el teléfono**. |
| **MCP y Skills** | Conectores externos vía **MCP** (JSON-RPC 2.0) y habilidades reutilizables en formato `SKILL.md`. |
| **Rutinas y 2º plano** | Cadencias diarias, entre semana, semanales o mensuales con entrega durable y ejecución en bajo consumo incluso con la app cerrada (`HeadlessBrain`). |

---

## Guía rápida para usuarios (sin conocimientos técnicos)

Sigue estos pasos en orden la primera vez. No necesitas saber programar.

### Paso 1 · Instalar y dar permisos básicos

1. Instala el APK de **MUR** en tu teléfono Android y ábrela.
2. Cuando Android pregunte, concede:
   - **Micrófono:** para poder hablarle con tu voz.
   - **Notificaciones:** para recibir sus avisos y rutinas.
3. *(Opcional pero recomendado)* En **Ajustes de Android → Aplicaciones → MUR → Batería**, elige **Sin restricciones** para que las rutinas y el Enjambre funcionen puntual aunque apagues la pantalla.

---

### Paso 2 · Crear tu perfil de usuario

![Configuración del perfil de MUR y documentos de memoria USER.md / SOUL.md / MEMORY.md](docs/images/mur-profile-setup.jpg)

Para que MUR sepa cómo llamarte, tus gustos, tu trabajo y tus horarios:

1. Abre el panel inferior y toca la pestaña **`Apps`**.
2. En *Herramientas y dispositivos*, entra en **`Estado`**.
3. Selecciona la pestaña **`Memoria`**.
4. Toca el chip **`Quién eres` (`USER.md`)**.
5. Escribe información simple en líneas cortas, por ejemplo:
   ```markdown
   # Quién eres
   - Nombre: Carlos
   - Me gusta que me respondas directo y en español sencillo.
   - Trabajo de lunes a viernes de 09:00 a 18:00.
   - Prefiero avisos importantes por la mañana.
   ```
6. Pulsa **Guardar**.
7. *(Tip)* También puedes decirle cosas directamente por voz o texto —por ejemplo: *"Recuerda que los martes tengo reunión a las 10"*— y MUR irá añadiéndolas a **`MEMORY.md`** automáticamente.

> **Importante:** nunca escribas contraseñas, números de tarjeta ni claves API en `USER.md`, `SOUL.md` o `MEMORY.md`. La app bloquea automáticamente patrones de credenciales para protegerte.

---

### Paso 3 · Crear el perfil y la identidad de tu MUR

Tu MUR tiene su propia ficha personal (y si quieres, su propia personalidad y correo):

1. Abre la pestaña **`Apps`** y en *Presencia y perfil* toca **`MUR`** (*Perfil*).
2. En **`Su ficha personal`**, completa:
   - **Nombre:** cómo se llama tu MUR (por ejemplo, `MUR`, `Luna`, `Aria`, etc.).
   - **Nacimiento (`aaaa-mm-dd`):** por ejemplo `2004-12-19`. Su edad se calcula sola cada año.
   - **Datos personales que ella designa:** breve descripción de su rol, intereses o estilo.
3. Toca **`Guardar ficha`**.
4. *(Opcional · Personalidad)* Si quieres ajustar cómo habla y actúa, ve a **`Apps` → `Estado` → `Memoria` → `Quién es MUR` (`SOUL.md`)**, edita su personalidad y guarda.
5. *(Opcional · Cuenta de Google propia)* En la misma ventana **`MUR`**, si deseas que tu MUR revise o gestione un correo propio, introduce **Correo de MUR** y una **contraseña de aplicación** (con verificación en 2 pasos activada en Google). La contraseña se guarda solo en el almacenamiento privado de tu teléfono y nunca pasa por el chat ni por el modelo de IA.

---

### Paso 4 · Elegir el cerebro (IA)

Abre la pestaña **`Modelo`** del panel inferior y elige una opción:

- **Gemini (Firebase AI Logic):** la opción más directa si tu compilación ya tiene Firebase configurado.
- **Proveedor compatible con OpenAI:** pega tu **URL base**, tu **API Key**, pulsa **Cargar modelos** y elige el modelo que quieras.
- **Local:** usa respuestas básicas integradas y la voz del teléfono, **sin gastar ninguna API**.

Debajo verás **`Salud de modelos`** (para comprobar que el modelo responde) y **`Seguridad de acciones`** (te recomendamos dejarlo en **`Equilibrado`**).

---

### Paso 5 · Personalizar avatar, encuadre y voz

Abre la pestaña **`Estudio`** del panel inferior:

- **Avatar:** elige entre los incluidos (`avaturn`, `avaturn2`, `vDroid`) o carga un archivo `.glb` / `.vrm` propio.
- **Encuadre y distancia:** alterna entre **`Rostro`**, **`Medio`** y **`Completo`**, o acerca/aleja la cámara.
- **Voz:** elige la variante de español que prefieras y toca el botón para **probar la voz**.
- **Modo TV:** deja a MUR a pantalla completa en tu escritorio; toca la pantalla para salir.

---

### Paso 6 · Conectar varios MUR (Enjambre)

![Red cifrada del Enjambre MUR-MUR por WiFi, Bluetooth y enlace remoto](docs/images/mur-swarm-network.jpg)

Puedes conectar tu teléfono con una tablet o con el MUR de otra persona de confianza.

1. Abre **`Apps` → `Enjambre`**.
2. Enciende **`Activar Enjambre`**.
3. Elige cómo se van a encontrar:
   - **En la misma casa / oficina:** basta con que ambos estén en la misma **WiFi**.
   - **Cerca sin WiFi:** enciende **`Descubrimiento y enlace Bluetooth`**.
   - **A distancia (datos móviles / otra ciudad):** enciende **`Comunicación a distancia (fuera de LAN)`** y elige **una** de las opciones:
     - **Firebase *(recomendado)*:** toca **`Iniciar sesión con Google`**. Si ambos teléfonos usan la misma cuenta de Google, **se descubren solos**. Si son personas distintas, comparte tu tarjeta **`mur-card://v1/…`** y pídele que la pegue en el cuadro *Pegar tarjeta `mur-card://v1/…`*.
     - **MQTT:** configura tu *Broker MQTT* (host, puerto TLS, usuario/contraseña opcionales y prefijo de tópico) y pulsa **`Guardar y conectar MQTT`**.
     - **HTTPS Relay:** usa una URL de relay si ya tienes una configurada.
4. Cuando el otro MUR aparezca en **`MUR cercanos`**, comprueba que el **código de verificación de 6 dígitos** coincida exactamente en las dos pantallas.
5. Pulsa **`Aprobar`** en ambos teléfonos.
6. Una vez aprobados ya puedes usar **`Ping`**, **`Compartir perfil`**, **`Mensaje`** (o crear canales). Cada mensaje recibido aparece en **`Bandeja del Enjambre`** con su **hora exacta de recepción** (`HH:mm` si llegó hoy, o `dd/MM HH:mm` si es de un día anterior).

> **Reglas útiles del Enjambre:**
> - **Silencio inteligente:** las conversaciones entre MURs ocurren en segundo plano **sin hablar en voz alta**, para no interrumpirte (solo hablan en voz alta si tú lo autorizas expresamente o cuando hay un aviso dirigido a ti).
> - **Lista de espera de 6 turnos:** si un MUR envía 6 mensajes seguidos sin respuesta del otro, entra en espera automáticamente hasta que el otro conteste (evita bucles infinitos).

---

### Paso 7 · Dejar a MUR trabajando sola en segundo plano

Para que MUR siga atenta cuando cierras la app o bloqueas el teléfono:

1. En **`Apps` → `Presencia y perfil`**, activa **`2º plano`** (modo de bajo consumo con notificación persistente y botón *Pausar*).
2. En **`Apps` → `Estado` → `Rutinas`**, añade tus tareas periódicas (por ejemplo, resumen matutino diario a las `08:00`).
3. Si quieres avisos de WhatsApp, entra a **`Apps` → `Puente`** y toca **`Activar acceso`**.
4. *(Opcional)* Activa **`Sentidos`** o **`Conciencia visual (cámara)`** desde **`Apps` → `Estado`** si deseas que perciba movimiento o mire su entorno bajo demanda.
5. *(Opcional)* Si quieres que MUR toque botones en pantalla por ti, entra a **`Apps` → `Manos`** y habilita el servicio de accesibilidad **MUR Manos**.

Con esos pasos ya puedes cerrar el panel y dejar a MUR trabajando normalmente.

---

## Seguridad, privacidad y términos de uso

![Tarjeta de aprobación de Sentinel y los tres modos de seguridad](docs/images/mur-security-sentinel.jpg)

### Control total con Sentinel

Cada herramienta que usa MUR declara su nivel de riesgo (**seguro**, **moderado** o **sensible**). Cuando una acción requiere permiso aparece la tarjeta **`Permiso requerido`** con tres botones:

- **`Denegar`:** cancela la acción.
- **`Permitir una vez`:** autoriza solo esta vez.
- **`Permitir siempre`:** recuerda tu decisión para esa acción concreta.

En la pestaña **`Modelo` → `Seguridad de acciones`** tienes tres modos:

| Modo | Qué hace | Recomendado para |
| --- | --- | --- |
| **Cauteloso** | Pide confirmación casi para cualquier acción que cambie datos o salga del chat. | Primeros días o dispositivos con datos muy sensibles. |
| **Equilibrado** *(por defecto)* | Permite acciones seguras y pide permiso para acciones moderadas/sensibles (enviar, borrar, ejecutar scripts, SSH). | Uso diario normal. |
| **Allow all** | Desactiva todas las confirmaciones de Sentinel. | **Solo usuarios avanzados** en entornos controlados y bajo su exclusiva responsabilidad. |

### Garantías clave de privacidad y seguridad

- **Tus datos son tuyos y locales por defecto:** la memoria (`SOUL.md`, `USER.md`, `MEMORY.md`), la ficha de identidad, la bandeja y los archivos de la PC de MUR viven en el almacenamiento privado de tu Android.
- **Sin servidores propios de telemetría:** el autor de MUR no opera servidores que recopilen tus chats o archivos. Solo hay tráfico en la nube cuando **tú** activas un servicio opcional (Gemini/Firebase, tu broker MQTT, un proveedor OpenAI o una conexión SSH/MCP).
- **Credenciales protegidas:** las contraseñas nunca pasan por el modelo de IA ni por el chat. En el navegador integrado, los logins, CAPTCHA y pagos siempre te ceden el control (**`TU TURNO`**).
- **Cámara sin almacenamiento:** la *Conciencia visual* analiza una imagen puntual en memoria y la descarta al instante; no guarda fotos en la galería ni en el disco.
- **Enjambre cifrado extremo a extremo:** todos los mensajes MUR-MUR viajan cifrados con **AES-256-GCM**, exigen verificar un código de 6 dígitos en ambos dispositivos y pasan por un filtro de seguridad antes de entrar al modelo. Además, puedes **bloquear localmente** a cualquier par sin avisar ni difundir la lista.
- **Aislamiento en Firebase:** si activas el Enjambre remoto con Firebase, cada cuenta requiere **Google Sign-In** y las reglas (`firestore.rules`) restringen la lectura y el borrado de cada buzón exclusivamente a su propietario autenticado.
- **Uso responsable:** consulta los términos completos de propiedad, prohibiciones y limitación de responsabilidad en el archivo [`LICENSE`](LICENSE).

---

## Solución rápida de problemas comunes

| Problema | Qué hacer |
| --- | --- |
| **No me aparece el otro MUR** | Verifica que ambos tengan **`Activar Enjambre`** encendido. En casa deben estar en la misma WiFi (algunos routers "invitados" bloquean la comunicación entre equipos). Si están en redes distintas, activa **Bluetooth** (cerca) o **Comunicación a distancia** (Firebase/MQTT). |
| **Con datos móviles Firebase no conecta** | Entra a **`Apps` → `Enjambre`**, confirma que iniciaste sesión con Google y espera unos segundos a que el estado cambie de *Firebase esperando red…* / *caché local* a **`Firebase activo`**. Si usas cuentas distintas, vuelve a compartir e importar la tarjeta **`mur-card://v1/…`**. |
| **No puedo hacer `Ping` a un par por Firebase** | Si la app te indica que falta el UID de Firebase, pide a la otra persona que inicie sesión con Google en su Enjambre, genere una nueva tarjeta **`mur-card://v1/…`** y vuelve a importarla. |
| **MUR no habla en voz alta cuando recibe mensajes de otro MUR** | Es el comportamiento normal para no mezclar conversaciones ni interrumpirte. Solo lee en voz alta las respuestas dirigidas a ti o los avisos importantes. |
| **Las rutinas no llegan a la hora exacta** | En Ajustes de Android desactiva la **optimización de batería** para MUR y mantén activo **`2º plano`**. |
| **MUR no puede tocar botones en otra app** | Activa el servicio de accesibilidad **MUR Manos** en Ajustes de Android. Por seguridad nunca escribirá contraseñas ni confirmará pagos. |

---

## Estructura del proyecto y compilación (desarrolladores)

```text
app/src/main/java/com/example/
├── avatar3d/          Renderer Filament, calibración y física táctil
├── audio/             Reconocimiento de voz y síntesis (local + Gemini)
├── browser/           Navegador en vivo con hand_over (TU TURNO)
├── capabilities/
│   ├── agent/         AgentRuntime, orquestador y HeadlessBrain
│   ├── avatars/       Catálogo GLB/VRM, BoneMapper y alias faciales
│   ├── background/    Rutinas, outbox durable y servicio en 2º plano
│   ├── config/        Configuración unificada persistida
│   ├── guard/         Sentinel: niveles de riesgo y aprobaciones
│   ├── hands/         Servicio de accesibilidad (Manos)
│   ├── identity/      Ficha de identidad y cuenta propia de MUR
│   ├── mcp/           Cliente MCP (JSON-RPC 2.0) y catálogo
│   ├── memory/        Documentos vivos SOUL.md / USER.md / MEMORY.md
│   ├── models/        Registro multi-modelo y salud del clúster
│   ├── pc/            PC de MUR (JS, shell, .docx, .pdf, SSH/Termux)
│   ├── providers/     Catálogo de proveedores y slots de modelo
│   ├── sensors/       Sensores del estudio y conciencia visual
│   ├── shell/         Shell acotado con aprobación requerida
│   └── swarm/         Enjambre cifrado (LAN, BT, Firebase, MQTT, HTTPS)
├── data/              Cerebro Gemini / OpenAI-compatible y persistencia
├── domain/            Herramientas, ánimo PAD, director y lipsync
├── notifications/     Puente de notificaciones y respuestas rápidas
└── ui/                Interfaz Jetpack Compose (Material 3)
```

### Requisitos y comandos

- **JDK 21** y Android SDK (`compileSdk 36`, `build-tools 36.0.0`).
- Configura tus claves o secretos mediante variables de entorno / panel **Secrets** (`BuildConfig`), nunca directamente en el código fuente.

```bash
./gradlew assembleDebug          # Generar APK de depuración
./gradlew testDebugUnitTest      # Ejecutar pruebas unitarias JVM
```

---

## Licencia y atribución

- **Licencia:** uso propietario — revisa todos los términos en [`LICENSE`](LICENSE). `Copyright (c) 2026 DevMaker-face. Todos los derechos reservados.`
- **Atribución:** el diseño de varias capacidades de agente (Sentinel, skills `SKILL.md`, memoria viva en Markdown, outbox durable, catálogo de proveedores, `hand_over` del navegador y operador de pantalla) está inspirado en [nanoMuse](https://github.com/nano-muse/nanoMuse) (`GPL-3.0-or-later`). No se copió código de ese proyecto: cada pieza fue reescrita desde cero en Kotlin dentro de la arquitectura de MUR.
