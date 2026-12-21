package com.example.capabilities.pc

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Una máquina Linux conectable por SSH desde la PC de MUR:
 * Termux en el propio teléfono (`kind = "termux"`, localhost:8022) o un
 * servidor que la persona configure (`kind = "server"`).
 */
@Serializable
data class PcTarget(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 22,
    val username: String,
    val password: String = "",
    /** Clave privada PEM opcional; si existe se prefiere sobre la contraseña. */
    val privateKey: String = "",
    val kind: String = "server",
)

object PcTargetsJson {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(targets: List<PcTarget>): String = json.encodeToString<List<PcTarget>>(targets)

    fun decode(raw: String): List<PcTarget> =
        runCatching { json.decodeFromString<List<PcTarget>>(raw) }.getOrDefault(emptyList())
}

/** Construye un destino normalizado (nombre por defecto, puerto válido, etc.). */
fun buildPcTarget(
    name: String,
    host: String,
    port: Int,
    username: String,
    password: String,
    privateKey: String,
    kind: String,
    id: String = UUID.randomUUID().toString().take(8),
): PcTarget {
    val cleanKind = if (kind == "termux") "termux" else "server"
    val cleanHost = host.trim().ifBlank { if (cleanKind == "termux") "127.0.0.1" else "" }
    val effectiveKind = if (cleanKind == "termux" || (cleanHost == "127.0.0.1" && port == 8022)) "termux" else "server"
    return PcTarget(
        id = id,
        name = name.trim().ifBlank { if (effectiveKind == "termux") "Termux" else "servidor" },
        host = cleanHost,
        port = if (port in 1..65535) port else 22,
        username = username.trim(),
        password = password,
        privateKey = privateKey.trim(),
        kind = effectiveKind,
    )
}

/** Resultado de buscar una máquina por nombre o id. */
sealed class TargetResolution {
    data class Found(val target: PcTarget) : TargetResolution()
    data class NeedChoice(val targets: List<PcTarget>) : TargetResolution()
    data class NotFound(val query: String, val targets: List<PcTarget>) : TargetResolution()
    object NoneConfigured : TargetResolution()
}

/**
 * Resuelve [query] (nombre, id o texto suelto) contra las máquinas configuradas.
 * Vacío + una sola máquina → esa; vacío + varias → hay que elegir.
 */
fun resolveTarget(targets: List<PcTarget>, query: String): TargetResolution {
    if (targets.isEmpty()) return TargetResolution.NoneConfigured
    val clean = query.trim()
    if (clean.isEmpty()) {
        return if (targets.size == 1) {
            TargetResolution.Found(targets.first())
        } else {
            TargetResolution.NeedChoice(targets)
        }
    }
    val match = targets.firstOrNull {
        it.name.equals(clean, ignoreCase = true) ||
            it.id.equals(clean, ignoreCase = true) ||
            it.name.contains(clean, ignoreCase = true) ||
            it.host.contains(clean, ignoreCase = true)
    }
    return if (match != null) TargetResolution.Found(match) else TargetResolution.NotFound(clean, targets)
}