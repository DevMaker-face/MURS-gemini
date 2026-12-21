package com.example.capabilities.shell

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shell mínimo para Android (Fase 3.9): ejecuta comandos con el UID de la app
 * vía `sh -c`. No hay sandbox PRoot (como en nanoMuse desktop) porque pesa
 * demasiado para un MVP, así que la seguridad vive en tres capas:
 *
 *  1. [blockedReason]: patrones destructivos se rechazan antes de ejecutar.
 *  2. [sanitizeEnvironment]: se eliminan del entorno las variables con aspecto
 *     de credencial (idea de nanoMuse: no heredar claves al proceso hijo).
 *  3. Guard: la tool es SENSITIVE, así que pide aprobación salvo "permitir siempre".
 */
object MurShell {

    private const val MAX_OUTPUT_CHARS = 8_000

    private val BLOCKED_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("""\brm\s+(-[A-Za-z]*[rf][A-Za-z]*\s+)+/(\s|$)""") to "rm sobre la raíz del sistema",
        Regex("""\bmkfs(\.|\s)""") to "mkfs (reformateo de particiones)",
        Regex("""\bdd\b[^|]*\bof=/dev/""") to "dd escribiendo en dispositivos de bloque",
        Regex("""\b(shutdown|reboot|halt|poweroff)\b""") to "apagado o reinicio del sistema",
        Regex(""":\s*\(\s*\)\s*\{""") to "bomba fork",
        Regex("""\bchmod\s+-R\s+[0-7]{3,4}\s+/(\s|$)""") to "chmod recursivo sobre la raíz",
        Regex("""\bchown\s+-R\s+\S+\s+/(\s|$)""") to "chown recursivo sobre la raíz",
        Regex(""">\s*/dev/(sd|mmc|nvme|loop)""") to "escritura directa en discos",
        Regex("""\bformat\s+[A-Za-z]:""") to "formateo de unidades",
        Regex("""\bpm\s+clear\s+--user\s+all""") to "borrado masivo de datos de apps",
    )

    private val CREDENTIAL_LIKE =
        Regex("(?i)(KEY|TOKEN|SECRET|PASSWORD|PASSWD|CREDENTIAL|AWS_|GH_|GITLAB_|OPENAI|ANTHROPIC)")

    /** Motivo por el que el comando se rechaza, o null si está permitido. */
    fun blockedReason(command: String): String? {
        val clean = command.trim()
        if (clean.isEmpty()) return "Comando vacío."
        return BLOCKED_PATTERNS.firstOrNull { it.first.containsMatchIn(clean) }?.second
    }

    /** Entorno del proceso hijo sin variables con aspecto de credencial. */
    fun sanitizeEnvironment(env: Map<String, String>): Map<String, String> =
        env.filterKeys { key -> !CREDENTIAL_LIKE.containsMatchIn(key) }

    /**
     * Ejecuta [command] y devuelve su salida (stdout+stderr) recortada, o un
     * mensaje de error legible. Nunca lanza.
     */
    suspend fun exec(command: String, timeoutMs: Long = 20_000L): String = withContext(Dispatchers.IO) {
        blockedReason(command)?.let { reason ->
            return@withContext "Comando rechazado por seguridad ($reason). No lo ejecutes."
        }

        val process = runCatching {
            val builder = ProcessBuilder("sh", "-c", command)
            builder.redirectErrorStream(true)
            builder.environment().clear()
            builder.environment().putAll(sanitizeEnvironment(System.getenv()))
            builder.start()
        }.getOrElse { err ->
            return@withContext "No se pudo iniciar el shell: ${err.message ?: "error inesperado"}"
        }

        coroutineScope {
            val output = StringBuilder()
            var truncated = false

            // Lectura en su propia corrutina: un read bloqueante no es cancelable,
            // así que el timeout se resuelve matando el proceso (ver abajo).
            val readerJob = launch(Dispatchers.IO) {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read == -1) break
                            if (output.length < MAX_OUTPUT_CHARS) {
                                output.append(buffer, 0, read)
                            } else {
                                truncated = true
                            }
                        }
                    }
                }
            }

            val exitJob = launch(Dispatchers.IO) { runCatching { process.waitFor() } }
            val exitedInTime = withTimeoutOrNull(timeoutMs) { exitJob.join() } != null

            var timedOut = false
            if (!exitedInTime) {
                timedOut = true
                runCatching { process.destroyForcibly() }
                exitJob.join()
            }
            readerJob.join()

            val code = runCatching { process.exitValue() }.getOrDefault(-1)
            val text = output.toString().trim()

            when {
                timedOut -> "El comando tardó más de ${timeoutMs / 1000}s y se canceló.${partial(text)}"
                text.isBlank() && code == 0 -> "Comando ejecutado sin salida (código 0)."
                text.isBlank() -> "Comando terminado con código $code sin salida."
                else -> buildString {
                    append(text.take(MAX_OUTPUT_CHARS))
                    if (truncated) append("\n[salida recortada]")
                    if (code != 0) append("\n[código de salida: $code]")
                }
            }
        }
    }

    private fun partial(text: String): String =
        if (text.isBlank()) "" else "\nSalida parcial: ${text.take(400)}"
}
