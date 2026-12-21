package com.example.capabilities.pc

import android.content.Context
import com.example.capabilities.config.MurConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val TERMUX_PACKAGE = "com.termux"
const val TERMUX_SSH_PORT = 8022

/**
 * Las máquinas Linux (SSH) de la PC de MUR: Termux en el propio teléfono y
 * los servidores que la persona configure. La configuración vive en el store
 * unificado ([MurConfigStore.pcTargets], JSON), igual que los servidores MCP.
 */
class PcMachines(context: Context) {

    private val config = MurConfigStore(context)
    private val packageManager = context.packageManager

    suspend fun list(): List<PcTarget> = PcTargetsJson.decode(config.current().pcTargets)

    suspend fun add(
        name: String,
        host: String,
        port: Int,
        username: String,
        password: String,
        privateKey: String = "",
        kind: String = "server",
    ): PcTarget {
        val target = buildPcTarget(name, host, port, username, password, privateKey, kind)
        config.update { current ->
            val targets = PcTargetsJson.decode(current.pcTargets) + target
            current.copy(pcTargets = PcTargetsJson.encode(targets))
        }
        return target
    }

    suspend fun remove(idOrName: String) {
        config.update { current ->
            val targets = PcTargetsJson.decode(current.pcTargets)
                .filterNot { it.id.equals(idOrName, true) || it.name.equals(idOrName, true) }
            current.copy(pcTargets = PcTargetsJson.encode(targets))
        }
    }

    /** ¿Termux está instalado? (requiere <queries> en el manifest). */
    fun isTermuxInstalled(): Boolean = runCatching {
        packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** ¿El sshd de Termux responde en 127.0.0.1:8022? */
    suspend fun termuxSshdReachable(): Boolean = withContext(Dispatchers.IO) {
        PcSsh.portOpen("127.0.0.1", TERMUX_SSH_PORT)
    }

    /** Prueba una máquina con un comando mínimo y devuelve un mensaje legible. */
    suspend fun test(idOrName: String): String {
        val target = list().firstOrNull { it.id.equals(idOrName, true) || it.name.equals(idOrName, true) }
            ?: return "No encontré esa máquina."
        if (target.username.isBlank()) return "Falta el usuario de \"${target.name}\"."
        if (target.password.isBlank() && target.privateKey.isBlank()) {
            return "Falta la contraseña o clave privada de \"${target.name}\"."
        }
        val result = PcSsh.exec(target, "echo CONEXION_OK && uname -sr", 12_000L)
        return if (result.exitCode == 0 && result.output.contains("CONEXION_OK")) {
            val kernel = result.output.lineSequence().firstOrNull { it.contains("Linux", ignoreCase = true) }
            "Conexión exitosa.${if (kernel != null) " $kernel" else ""}"
        } else {
            "Falló la conexión: ${result.output.ifBlank { "sin detalles" }}"
        }
    }
}