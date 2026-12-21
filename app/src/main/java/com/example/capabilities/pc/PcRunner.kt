package com.example.capabilities.pc

import com.example.capabilities.shell.MurShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.Undefined
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Resultado de ejecutar un programa de la PC. */
data class PcRunResult(
    val exitCode: Int,
    val output: String,
    val timedOut: Boolean,
)

/**
 * Ejecuta los programas del disco de MUR:
 *  - `.sh`  → `sh <archivo>` con el UID de la app, entorno sin credenciales
 *    (mismo saneado que [MurShell]) y cwd en el workspace.
 *  - `.js`  → motor JavaScript Rhino en modo sandbox: sin acceso a clases Java
 *    (ClassShutter), solo con el puente `console` / `readFile` / `writeFile` /
 *    `listFiles` / `sleep` limitado al workspace. Sin red y sin sistema de
 *    archivos: para eso MUR ya tiene web_fetch, shell_exec y pc_file.
 */
object PcRunner {

    const val MAX_OUTPUT_CHARS = 8_000

    fun isRunnable(fileName: String): Boolean =
        fileName.endsWith(".sh", ignoreCase = true) || fileName.endsWith(".js", ignoreCase = true)

    suspend fun run(file: File, workspace: PcWorkspace, timeoutMs: Long = 20_000L): PcRunResult =
        withContext(Dispatchers.IO) {
            when {
                file.name.endsWith(".sh", ignoreCase = true) -> runShell(file, workspace, timeoutMs)
                file.name.endsWith(".js", ignoreCase = true) -> runJs(file, workspace, timeoutMs)
                else -> PcRunResult(
                    exitCode = -1,
                    output = "Solo se ejecutan programas .sh (shell) o .js (JavaScript); recibido: ${file.name}.",
                    timedOut = false,
                )
            }
        }

    private suspend fun runShell(file: File, workspace: PcWorkspace, timeoutMs: Long): PcRunResult {
        val process = runCatching {
            val builder = ProcessBuilder("sh", file.absolutePath)
            builder.redirectErrorStream(true)
            builder.directory(workspace.root)
            builder.environment().clear()
            builder.environment().putAll(MurShell.sanitizeEnvironment(System.getenv()))
            builder.start()
        }.getOrElse { err ->
            return PcRunResult(-1, "No se pudo iniciar el shell: ${err.message ?: "error inesperado"}", false)
        }

        return coroutineScope {
            val output = StringBuilder()
            var truncated = false
            val readerJob = launch(Dispatchers.IO) {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read == -1) break
                            if (output.length < MAX_OUTPUT_CHARS) output.append(buffer, 0, read) else truncated = true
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
            PcRunResult(code, finalize(output.toString().trim(), truncated), timedOut)
        }
    }

    private suspend fun runJs(file: File, workspace: PcWorkspace, timeoutMs: Long): PcRunResult =
        withContext(Dispatchers.IO) {
            val source = runCatching { file.readText() }.getOrElse { err ->
                return@withContext PcRunResult(-1, "No se pudo leer el programa: ${err.message}", false)
            }
            val output = StringBuilder()
            val truncatedFlag = AtomicReference(false)
            val failure = AtomicReference<Throwable?>()

            val worker = Thread {
                val cx = Context.enter()
                try {
                    cx.setOptimizationLevel(-1) // modo intérprete: el shutter ve todo
                    cx.setClassShutter(PcClassShutter)
                    val scope = cx.initSafeStandardObjects()
                    installJsBridge(cx, scope, workspace, output, truncatedFlag)
                    cx.evaluateString(scope, source, file.name, 1, null)
                } catch (err: Throwable) {
                    failure.set(err)
                } finally {
                    Context.exit()
                }
            }
            worker.start()
            worker.join(timeoutMs)

            if (worker.isAlive) {
                // Mejor esfuerzo: se interrumpe la hebra; el intérprete de Rhino
                // corta en los siguientes puntos de control del programa.
                worker.interrupt()
                return@withContext PcRunResult(
                    exitCode = -1,
                    output = "El programa tardó más de ${timeoutMs / 1000}s y se canceló.${partial(output.toString())}",
                    timedOut = true,
                )
            }

            val err = failure.get()
            val base = output.toString().trim()
            val text = if (err == null) {
                base
            } else {
                val errorMsg = "[error] ${describeJsError(err)}"
                if (base.isEmpty()) errorMsg else "$base\n$errorMsg"
            }
            PcRunResult(
                exitCode = if (err == null) 0 else 1,
                output = finalize(text, truncatedFlag.get()),
                timedOut = false,
            )
        }

    /** Puente JS: solo lo necesario para programar contra el disco de MUR. */
    private fun installJsBridge(
        cx: Context,
        scope: Scriptable,
        workspace: PcWorkspace,
        output: StringBuilder,
        truncated: AtomicReference<Boolean>,
    ) {
        fun emit(text: String) {
            if (output.length < MAX_OUTPUT_CHARS) {
                output.append(text).append('\n')
            } else {
                truncated.set(true)
            }
        }

        fun jsString(value: Any?): String = when {
            value == null || Undefined.isUndefined(value) -> "undefined"
            value is String -> value
            value is Double -> if (value.isFinite() && value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
            value is Number -> value.toString()
            value is Boolean -> value.toString()
            else -> value.toString()
        }

        fun logFunction(): BaseFunction = object : BaseFunction() {
            override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                emit(args.joinToString(" ") { jsString(it) })
                return null
            }
        }

        // evaluateString de una declaración var devuelve Undefined en Rhino:
        // el objeto se recupera por nombre desde el scope, no por el retorno.
        cx.evaluateString(scope, "var console = {};", "pc-console", 1, null)
        val console = scope.get("console", scope) as? Scriptable
            ?: return // nunca debería pasar; sin console el programa falla solo
        listOf("log", "info", "warn", "error").forEach { level ->
            console.put(level, console, logFunction())
        }
        scope.put("console", scope, console)
        scope.put("log", scope, logFunction())
        scope.put("print", scope, logFunction())

        scope.put(
            "readFile", scope,
            object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                    val path = jsString(args.getOrNull(0))
                    return workspace.readText(path).fold(
                        onSuccess = { (text, truncatedContent) ->
                            if (truncatedContent) emit("[aviso] readFile recortó $path a $MAX_OUTPUT_CHARS caracteres visibles")
                            text
                        },
                        onFailure = { "[error] ${it.message}" },
                    )
                }
            },
        )

        scope.put(
            "writeFile", scope,
            object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                    val path = jsString(args.getOrNull(0))
                    val content = jsString(args.getOrNull(1))
                    return workspace.writeText(path, content).fold(
                        onSuccess = { "ok" },
                        onFailure = { "[error] ${it.message}" },
                    )
                }
            },
        )

        scope.put(
            "listFiles", scope,
            object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                    val files = workspace.listFiles()
                    if (files.isEmpty()) return ""
                    return files.joinToString("\n") { entry ->
                        "${entry.relativePath}${if (entry.isDirectory) "/" else ""} (${entry.size})"
                    }
                }
            },
        )

        scope.put(
            "sleep", scope,
            object : BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable, args: Array<Any>): Any? {
                    val ms = (jsString(args.getOrNull(0)).toLongOrNull() ?: 0L).coerceIn(0L, 5_000L)
                    runCatching { Thread.sleep(ms) }
                    return null
                }
            },
        )
    }

    /**
     * Shutter de Rhino: el JavaScript solo ve clases de valor. Nada de java.io,
     * java.net, Runtime, ProcessBuilder, System, Thread ni reflejo.
     */
    private object PcClassShutter : ClassShutter {
        private val ALLOWED = setOf(
            "java.lang.Math",
            "java.lang.String",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Double",
            "java.lang.Float",
            "java.lang.Boolean",
            "java.lang.Short",
            "java.lang.Byte",
            "java.lang.Character",
            "java.lang.Number",
            "java.util.Date",
        )

        override fun visibleToScripts(fullClassName: String): Boolean = fullClassName in ALLOWED
    }

    private fun describeJsError(err: Throwable): String {
        val cause = err.cause
        val message = (cause ?: err).message?.takeIf { it.isNotBlank() } ?: err.toString()
        // Rhino envuelve los errores de JS en Earthquake; el mensaje ya es legible.
        return message.replace(Regex("\\s+"), " ").trim().take(600)
    }

    private fun finalize(text: String, truncated: Boolean): String = when {
        truncated && text.isNotEmpty() -> "$text\n[salida recortada]"
        truncated -> "[salida recortada]"
        else -> text
    }

    private fun partial(text: String): String =
        if (text.isBlank()) "" else "\nSalida parcial: ${text.take(400)}"

    suspend fun runCommandLocal(command: String, timeoutMs: Long): PcRunResult = withContext(Dispatchers.IO) {
        val process = runCatching {
            val builder = ProcessBuilder("sh", "-c", command)
            builder.redirectErrorStream(true)
            builder.environment().clear()
            builder.environment().putAll(MurShell.sanitizeEnvironment(System.getenv()))
            builder.start()
        }.getOrElse { err ->
            return@withContext PcRunResult(-1, "No se pudo iniciar el comando local: ${err.message}", false)
        }

        coroutineScope {
            val output = StringBuilder()
            var truncated = false
            val readerJob = launch(Dispatchers.IO) {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read == -1) break
                            if (output.length < MAX_OUTPUT_CHARS) output.append(buffer, 0, read) else truncated = true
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
            PcRunResult(code, finalize(output.toString().trim(), truncated), timedOut)
        }
    }
}