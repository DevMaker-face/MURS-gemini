package com.example.capabilities.pc

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference

/**
 * Cliente SSH de la PC de MUR (fork mantenido de JSch): ejecuta comandos en
 * máquinas Linux reales — Termux en el propio teléfono (localhost:8022) o
 * servidores configurados por la persona. Nunca lanza: cada fallo vuelve como
 * [PcRunResult] con un mensaje que MUR puede explicar.
 *
 * Seguridad: `StrictHostKeyChecking=no` (MVP sin verificación de huella; el
 * aviso vive en la ventana PC). Credenciales en el store privado de la app.
 */
object PcSsh {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val MAX_OUTPUT_CHARS = PcRunner.MAX_OUTPUT_CHARS

    /** ¿Hay un listener SSH en host:port? (sondeo rápido para detectar Termux). */
    fun portOpen(host: String, port: Int, timeoutMs: Int = 900): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    suspend fun exec(target: PcTarget, command: String, timeoutMs: Long = 30_000L): PcRunResult =
        withContext(Dispatchers.IO) {
            val clean = command.trim()
            if (clean.isEmpty()) {
                return@withContext PcRunResult(-1, "No hay comando que ejecutar.", false)
            }
            if (target.host.isBlank() || target.username.isBlank()) {
                return@withContext PcRunResult(
                    -1,
                    "La máquina \"${target.name}\" está mal configurada (falta host o usuario).",
                    false,
                )
            }

            val jsch = JSch()
            if (target.privateKey.isNotBlank()) {
                val loaded = runCatching {
                    jsch.addIdentity(target.id, target.privateKey.toByteArray(Charsets.UTF_8), null, null)
                }
                loaded.getOrElse {
                    return@withContext PcRunResult(
                        -1,
                        "No se pudo cargar la clave privada de \"${target.name}\": ${it.message ?: "formato inválido"}",
                        false,
                    )
                }
            }

            val session = jsch.getSession(target.username, target.host, target.port)
            if (target.password.isNotBlank()) session.setPassword(target.password)
            session.setConfig("StrictHostKeyChecking", "no")
            session.setConfig(
                "PreferredAuthentications",
                if (target.privateKey.isNotBlank()) "publickey" else "password,publickey",
            )

            try {
                session.connect(CONNECT_TIMEOUT_MS)
            } catch (err: Exception) {
                return@withContext PcRunResult(-1, connectionErrorMessage(target, err), false)
            }

            var channel: ChannelExec? = null
            try {
                channel = session.openChannel("exec") as ChannelExec
                val exec = channel
                exec.setCommand(clean)
                exec.setInputStream(null) // sin stdin: los comandos de MUR no interactúan
                exec.connect(CONNECT_TIMEOUT_MS)

                val stdout = StringBuilder()
                val stderr = StringBuilder()
                val truncated = AtomicReference(false)

                val work = launch(Dispatchers.IO) {
                    runCatching {
                        exec.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            readCapped(reader, stdout, truncated)
                        }
                        exec.errStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            readCapped(reader, stderr, truncated)
                        }
                    }
                }

                val finishedInTime = withTimeoutOrNull(timeoutMs) { work.join() } != null
                if (!finishedInTime) {
                    runCatching { exec.disconnect() }
                    work.join()
                    val partial = stdout.toString().trim().take(400)
                    return@withContext PcRunResult(
                        -1,
                        buildString {
                            append("El comando tardó más de ${timeoutMs / 1000}s en \"${target.name}\" y se canceló.")
                            if (partial.isNotBlank()) append("\nSalida parcial: $partial")
                        },
                        true,
                    )
                }

                val exit = exec.exitStatus
                val output = buildString {
                    append(stdout.toString().trim())
                    val errText = stderr.toString().trim()
                    if (errText.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(errText)
                    }
                    if (truncated.get()) {
                        if (isNotEmpty()) append('\n')
                        append("[salida recortada]")
                    }
                }
                PcRunResult(if (exit >= 0) exit else 1, output, false)
            } catch (err: Exception) {
                PcRunResult(
                    -1,
                    "Error en la sesión SSH con \"${target.name}\": ${err.message ?: err.javaClass.simpleName}",
                    false,
                )
            } finally {
                runCatching { channel?.disconnect() }
                runCatching { session.disconnect() }
            }
        }

    private fun readCapped(reader: java.io.BufferedReader, sink: StringBuilder, truncated: AtomicReference<Boolean>) {
        val buffer = CharArray(4096)
        while (true) {
            val read = reader.read(buffer)
            if (read == -1) break
            if (sink.length < MAX_OUTPUT_CHARS) {
                sink.append(buffer, 0, read)
            } else {
                truncated.set(true)
            }
        }
    }

    /** Convierte el fallo de conexión en algo que MUR puede explicar (y la persona, arreglar). */
    internal fun connectionErrorMessage(target: PcTarget, err: Exception): String {
        val chain = buildString {
            var current: Throwable? = err
            var depth = 0
            while (current != null && depth < 6) {
                append(current.javaClass.simpleName).append(": ").append(current.message).append(" | ")
                current = current.cause
                depth++
            }
        }.lowercase()

        val termuxHint = if (target.kind == "termux" || target.host == "127.0.0.1" || target.host == "localhost") {
            " En Termux ejecuta: pkg install openssh, luego passwd y sshd."
        } else {
            ""
        }

        return when {
            err is UnknownHostException || "unknown host" in chain || "name or service not known" in chain ->
                "No encontré el servidor \"${target.host}\" (revisa el host)."

            err is ConnectException || "connection refused" in chain || "refused" in chain ->
                "Nada escucha en ${target.host}:${target.port} (conexión rechazada). ¿Está corriendo el servidor SSH?$termuxHint"

            err is SocketTimeoutException || "timeout" in chain || "timed out" in chain ->
                "El servidor ${target.host}:${target.port} no respondió a tiempo.$termuxHint"

            "auth fail" in chain || "auth cancel" in chain ->
                "Usuario, contraseña o clave incorrectos para \"${target.username}@${target.host}\"."

            "reject" in chain && "algorithm" in chain ->
                "No hay algoritmos SSH en común con ${target.host} (¿servidor muy viejo o muy nuevo?)."

            else ->
                "No pude conectar a \"${target.name}\": ${err.message ?: err.javaClass.simpleName}.$termuxHint"
        }
    }
}