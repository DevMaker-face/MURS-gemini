package com.example.capabilities.config

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.data.murDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Configuración unificada de las capacidades absorbidas (enfoque: una sola base).
 *
 * Convención estilo nanoMuse "app-settings layer": la UI escribe aquí y este store
 * es la única fuente de verdad; nunca se editan ficheros a mano.
 *
 * Los campos son los que irán usando las siguientes fases:
 *  - [guardMode]        → Fase 3.0 Sentinel (aprobaciones): cautious | balanced | unattended
 *  - [proactiveLevel]   → Fase 3.5 rutinas: off | low | default | high
 *  - [quietHours*]      → Fase 3.5 rutinas: silencio nocturno
 *  - [providerSlots]    → Fase 3.4 catálogo de proveedores (JSON: chat/hands/image/video)
 *  - [mcpServers]       → Fase 3.3 cliente MCP (JSON: lista de servidores)
 *  - [pcTargets]        → PC de MUR: máquinas Linux por SSH (JSON: lista de PcTarget)
 *  - [modelRegistry]    → agencia de modelos: registro persistente con capacidades (JSON)
 *  - [hologramEnabled]  → pantalla holográfica de la PC en el estudio (rollback en runtime)
 *  - [customAvatars]    → sistema de avatares: GLB personalizados con esqueleto (JSON)
 *  - [murIdentity]      → ficha de identidad de MUR (nombre, nacimiento, datos designados)
 *  - [googleAccount]    → cuenta de Google de MUR (correo + contraseña de aplicación)
 */
@Serializable
data class MurCapabilitiesConfig(
    val guardMode: String = "balanced",
    val proactiveLevel: String = "default",
    val quietHoursStart: String = "22:00",
    val quietHoursEnd: String = "08:00",
    val providerSlots: String = "",
    val mcpServers: String = "",
    /** Proveedor elegido en el catálogo (id); vacío = sin elegir. */
    val providerId: String = "",
    /** Máquinas Linux (SSH) de la PC de MUR: Termux local y servidores. */
    val pcTargets: String = "",
    /** Registro persistente de modelos con capacidades clasificadas (JSON). */
    val modelRegistry: String = "",
    /** Holograma de la PC en el estudio (interruptor de apagado en runtime). */
    val hologramEnabled: Boolean = true,
    /** Biblioteca de avatares GLB personalizados de MUR (JSON). */
    val customAvatars: String = "",
    /** Ficha de identidad de MUR: nombre, nacimiento y datos designados (JSON). */
    val murIdentity: String = "",
    /** Cuenta de Google de MUR (JSON; solo en el disco privado de la app). */
    val googleAccount: String = "",
    /** Correcciones de orientación por avatar incorporado (JSON {id: grados}). */
    val avatarYaw: String = "",
    /** Mantener a MUR viva en segundo plano en modo bajo consumo. */
    val backgroundPresenceEnabled: Boolean = false,
    /** Percepción física mediante los sensores reales disponibles del móvil. */
    val sensorsEnabled: Boolean = true,
    /** Mirada visual periódica con la cámara (se activa al conceder permiso CAMERA salvo opt-out). */
    val cameraAwarenessEnabled: Boolean = false,
    /** Indica si la persona desactivó manualmente la conciencia visual por cámara. */
    val cameraUserExplicitlyDisabled: Boolean = false,
    /** Intervalo en minutos entre capturas visuales periódicas (5, 15, 30, 60). */
    val cameraIntervalMinutes: Int = 15,
    /** Cadencia en segundos del seguimiento de mirada inteligente (configurable entre 15s y 45s). */
    val cameraGazeIntervalSec: Int = 20,
    /** Preferencia de cámara: AUTO | FRONT | BACK. */
    val cameraLensPreference: String = "AUTO",
    /** Enjambre MUR-MUR en red local (opt-in; Fase 1). */
    val swarmEnabled: Boolean = false,
    /** Conversación autónoma entre MUR aprobados (con límite de turnos y prioridad del usuario). */
    val swarmDialogueEnabled: Boolean = true,
    /** Leer en voz alta los mensajes entrantes del otro MUR (además de la propia voz). */
    val swarmReadPeerAloud: Boolean = false,
    /** Mantener la conversación MUR-MUR en segundo plano aunque el usuario use el móvil. */
    val swarmBackgroundContinue: Boolean = false,
    /** Modo silencioso del Enjambre (anula solo la viva voz de conversaciones MUR-MUR; no afecta al usuario). */
    val voiceSilentMode: Boolean = false,
    /** Descubrimiento y comunicación MUR-MUR por Bluetooth (BLE + L2CAP/RFCOMM). */
    val swarmBluetoothEnabled: Boolean = false,
    /** Comunicación MUR-MUR a distancia fuera de la LAN (Firebase con login o MQTT/HTTPS). */
    val swarmRemoteEnabled: Boolean = false,
    /** Proveedor remoto seleccionado: firebase | mqtt | https. */
    val swarmRemoteProvider: String = com.example.capabilities.swarm.SwarmRemoteProvider.FIREBASE.id,
    /** URL del servidor relay para comunicación remota HTTPS (por defecto https://ntfy.sh). */
    val swarmRelayUrl: String = com.example.capabilities.swarm.SWARM_DEFAULT_RELAY_URL,
    /** Configuración de broker MQTT para comunicación a distancia. */
    val swarmMqttHost: String = com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_HOST,
    val swarmMqttPort: Int = com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_PORT,
    val swarmMqttTls: Boolean = true,
    val swarmMqttUsername: String = "",
    val swarmMqttPassword: String = "",
    val swarmMqttTopicPrefix: String = com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_TOPIC_PREFIX,
    /** Repositorio GitHub (usuario/repositorio) para buscar nuevas versiones de MUR. */
    val githubUpdateRepo: String = com.example.capabilities.updates.DEFAULT_GITHUB_REPO,
    /** Comprobar automáticamente cada 24 h si existe una nueva versión en GitHub. */
    val autoCheckGithubUpdates: Boolean = true,
    /** Timestamp de la última comprobación de actualizaciones en GitHub. */
    val lastGithubUpdateCheckAtMs: Long = 0L,
    /** Versión descartada manualmente por el usuario para no mostrar banner repetido. */
    val dismissedGithubVersion: String = "",
    /** Autogestión inteligente: MUR optimiza batería, memoria y caché sin tocar reglas de seguridad. */
    val autonomousManagementEnabled: Boolean = true,
    /** Modo sencillo / Lectura fácil para personas mayores o sin experiencia: subtítulos grandes y voz pausada. */
    val accessibleCareMode: Boolean = false,
    /** Perfil de recursos: auto | eco | balanced | active. */
    val powerProfile: String = "auto",
    /** Velocidad de la voz hablada (0.75 a 1.15). */
    val speechSpeedScale: Float = 1.0f,
    /** Escala de tamaño de los subtítulos (0.90 a 1.45). */
    val subtitleSizeScale: Float = 1.0f,
)

class MurConfigStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val keyCapabilities = stringPreferencesKey("capabilities_config")

    val flow: Flow<MurCapabilitiesConfig> = context.murDataStore.data.map { prefs ->
        prefs[keyCapabilities]?.let { raw ->
            runCatching { json.decodeFromString<MurCapabilitiesConfig>(raw) }.getOrNull()
        } ?: MurCapabilitiesConfig()
    }

    suspend fun current(): MurCapabilitiesConfig = flow.first()

    suspend fun update(transform: (MurCapabilitiesConfig) -> MurCapabilitiesConfig) {
        context.murDataStore.edit { prefs ->
            val current = prefs[keyCapabilities]?.let { raw ->
                runCatching { json.decodeFromString<MurCapabilitiesConfig>(raw) }.getOrNull()
            } ?: MurCapabilitiesConfig()
            prefs[keyCapabilities] = json.encodeToString(transform(current))
        }
    }

    /** Guarda un valor genérico (para claves que aún no tienen campo tipado). */
    suspend fun putString(keyName: String, value: String) {
        context.murDataStore.edit { it[stringPreferencesKey(keyName)] = value }
    }

    suspend fun getString(keyName: String, default: String = ""): String {
        return context.murDataStore.data.first()[stringPreferencesKey(keyName)] ?: default
    }
}
