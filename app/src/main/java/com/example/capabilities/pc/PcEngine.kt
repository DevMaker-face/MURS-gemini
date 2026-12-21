package com.example.capabilities.pc

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64

private const val MAX_REMOTE_SCRIPT_BYTES = 64 * 1024
private val REMOTE_SCRIPT_EXTENSIONS = setOf("py", "sh", "js")

/** Salida legible de una ejecución (local o remota). */
internal fun formatRun(result: PcRunResult): String = buildString {
    append(result.output.ifBlank { "(sin salida)" })
    when {
        result.timedOut -> append("\n[cancelado por tiempo]")
        result.exitCode != 0 -> append("\n[código de salida: ${result.exitCode}]")
    }
}

/**
 * Comando SSH que transfiere el script en base64 y lo ejecuta: sin problemas
 * de comillas ni saltos de línea, y limpia el temporal al terminar.
 */
internal fun remoteScriptCommand(ext: String, base64Script: String): String {
    val interpreter = when (ext) {
        "py" -> "python3"
        "sh" -> "sh"
        "js" -> "node"
        else -> return ""
    }
    return "T=\$(mktemp) && printf '%s' '$base64Script' | base64 -d > \"\$T\" && " +
        "$interpreter \"\$T\"; rc=\$?; rm -f \"\$T\"; exit \$rc"
}

/** Pistas accionables cuando a la máquina le falta el intérprete. */
internal fun remoteInterpreterHint(ext: String, output: String): String {
    val lower = output.lowercase()
    if ("not found" !in lower && "no such file" !in lower && "command not found" !in lower) return ""
    return when {
        ext == "js" && "node" in lower -> "\nPista: la máquina no tiene node. En Termux: pkg install nodejs-lts."
        ext == "py" && "python" in lower -> "\nPista: la máquina no tiene python. En Termux: pkg install python."
        "base64" in lower || "mktemp" in lower -> "\nPista: a la máquina le faltan utilidades básicas (coreutils)."
        else -> ""
    }
}

/**
 * Estado global de la ventana "PC de MUR": la abre la persona desde el panel
 * o MUR con la tool `pc_open` cuando quiere mostrar su trabajo (archivos,
 * programas ejecutándose, documentos creados).
 */
object PcWindow {
    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open.asStateFlow()
    fun show() {
        _open.value = true
    }

    fun hide() {
        _open.value = false
    }
}

/**
 * La computadora de MUR (PC): disco propio, intérpretes de programas y fábrica
 * de documentos. Lo usan las tools `pc_file` / `pc_run` / `pc_doc` / `pc_open`
 * y la ventana [PcSheet] de la UI.
 */
class PcEngine(private val context: Context) {

    val workspace: PcWorkspace by lazy { PcWorkspace(File(context.filesDir, "workspace")) }

    suspend fun file(action: String, path: String, content: String): String = withContext(Dispatchers.IO) {
        val act = action.trim().lowercase()
        when (act) {
            "list" -> {
                val files = workspace.listFiles()
                if (files.isEmpty()) {
                    "Tu PC está vacía. Crea archivos con pc_file (action=write)."
                } else {
                    "Archivos en tu PC (${workspace.rootPath}):\n" +
                        files.joinToString("\n") { entry ->
                            "- ${entry.relativePath}${if (entry.isDirectory) "/" else ""} (${humanSize(entry.size)})"
                        }
                }
            }

            "read" -> {
                if (path.isBlank()) return@withContext "Indica la ruta del archivo (path)."
                if (!workspace.exists(path)) return@withContext "No existe el archivo \"$path\"."
                val (text, truncated) = workspace.readText(path).getOrNull() ?: return@withContext "No se pudo leer \"$path\"."
                "Contenido de $path:\n$text${if (truncated) "\n[recortado]" else ""}"
            }

            "write" -> {
                if (path.isBlank()) return@withContext "Indica la ruta del archivo (path)."
                if (content.isEmpty()) return@withContext "No hay contenido que escribir."
                workspace.writeText(path, content).fold(
                    onSuccess = { file ->
                        "Archivo escrito: ${file.name} (${humanSize(file.length())}) en tu PC."
                    },
                    onFailure = { "No se pudo escribir: ${it.message}" },
                )
            }

            "delete" -> {
                if (path.isBlank()) return@withContext "Indica la ruta del archivo (path)."
                workspace.delete(path).fold(
                    onSuccess = { "Archivo borrado: $path." },
                    onFailure = { "No se pudo borrar: ${it.message}" },
                )
            }

            else -> "Acción desconocida ($action). Usa read, write, list o delete."
        }
    }

    /**
     * Ejecuta un programa del disco. Sin [machine], .js y .sh corren localmente
     * (y .py pide una máquina). Con [machine], el script se transfiere en
     * base64 y se ejecuta en la máquina Linux real: .py con python3, .sh con sh
     * y .js con node — programar y ejecutar como una persona.
     */
    suspend fun run(path: String, timeoutMs: Int, machine: String = ""): String = withContext(Dispatchers.IO) {
        if (path.isBlank()) return@withContext "Indica el programa a ejecutar (path)."
        val file = workspace.safeChild(path) ?: return@withContext "Ruta inválida: se sale del workspace."
        if (!file.isFile) return@withContext "No existe el programa \"$path\". Escríbelo primero con pc_file."
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val timeout = timeoutMs.coerceIn(1_000, 60_000).toLong()

        if (machine.isBlank()) {
            if (ext == "py") {
                return@withContext "Python (.py) necesita Linux: pasa machine= con una de tus máquinas (p. ej. \"Termux\") y lo ejecuto allí con python3. En tu PC local corro .js y .sh."
            }
            if (!PcRunner.isRunnable(file.name)) {
                return@withContext "Solo se ejecutan programas .sh o .js en tu PC local (recibí: ${file.name})."
            }
            return@withContext formatRun(PcRunner.run(file, workspace, timeout))
        }

        if (ext !in REMOTE_SCRIPT_EXTENSIONS) {
            return@withContext "En máquinas Linux corro .py (python3), .sh (sh) o .js (node); recibí: ${file.name}."
        }
        val resolution = resolveTarget(PcMachines(context).list(), machine)
        when (resolution) {
            is TargetResolution.Found -> {
                val target = resolution.target
                if (target.username.isBlank()) {
                    return@withContext "La máquina \"${target.name}\" no tiene usuario configurado."
                }
                if (target.password.isBlank() && target.privateKey.isBlank()) {
                    return@withContext "La máquina \"${target.name}\" no tiene contraseña ni clave privada. Configúrala en la ventana PC."
                }
                val script = runCatching { file.readText() }.getOrElse {
                    return@withContext "No se pudo leer el programa: ${it.message}"
                }
                if (script.toByteArray(Charsets.UTF_8).size > MAX_REMOTE_SCRIPT_BYTES) {
                    return@withContext "El programa supera ${MAX_REMOTE_SCRIPT_BYTES / 1024} KB: divídelo en partes más chicas."
                }
                val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_8))
                val result = PcSsh.exec(target, remoteScriptCommand(ext, encoded), timeout)
                formatRun(result) + remoteInterpreterHint(ext, result.output)
            }

            is TargetResolution.NeedChoice ->
                "Tengo varias máquinas: ${resolution.targets.joinToString { it.name }}. Indica cuál con machine=."

            is TargetResolution.NotFound ->
                "No existe la máquina \"$machine\". Configuradas: ${resolution.targets.joinToString { it.name }} (pc_machines las lista)."

            TargetResolution.NoneConfigured ->
                "No hay máquinas Linux configuradas para ejecutar ${file.name}. Agrega Termux o un servidor SSH en la ventana PC."
        }
    }

    suspend fun doc(format: String, filename: String, content: String, title: String): String =
        withContext(Dispatchers.IO) {
            val fmt = format.trim().lowercase().let { if (it == "word") "docx" else it }
            if (fmt !in setOf("docx", "pdf")) {
                return@withContext "Formato desconocido ($format). Usa docx (Word) o pdf."
            }
            if (content.isBlank()) return@withContext "El documento no tiene contenido."
            val name = sanitizeDocName(filename, fmt)
            val target = workspace.safeChild(name) ?: return@withContext "Nombre de archivo inválido."
            val blocks = MarkdownLite.parse(content)
            val finalTitle = title.ifBlank {
                blocks.filterIsInstance<MdBlock.Heading>().firstOrNull()?.text
                    ?: name.removeSuffix(".$fmt")
            }
            runCatching {
                when (fmt) {
                    "docx" -> PcDocx.build(target, finalTitle, blocks)
                    else -> PcPdf.build(target, finalTitle, blocks)
                }
            }.fold(
                onSuccess = {
                    "Documento creado: ${target.name} (${humanSize(target.length())}) en tu PC. " +
                        "Abre tu ventana PC (pc_open) para que la persona lo vea, lo abra o lo comparta."
                },
                onFailure = { "No se pudo crear el documento: ${it.message}" },
            )
        }

    fun openWindow(): String {
        PcWindow.show()
        return "Ventana de PC abierta en pantalla."
    }

    suspend fun install(packageManager: String, packageName: String, machine: String = ""): String = withContext(Dispatchers.IO) {
        val pm = packageManager.trim().lowercase()
        val pkg = packageName.trim()
        if (pkg.isBlank()) return@withContext "Indica el paquete a instalar (package_name)."
        val command = when (pm) {
            "pip" -> "pip install $pkg"
            "pkg" -> "pkg install -y $pkg"
            else -> "npm install $pkg"
        }
        if (machine.isBlank()) {
            val res = PcRunner.runCommandLocal(command, 45_000L)
            formatRun(res)
        } else {
            val resolution = resolveTarget(PcMachines(context).list(), machine)
            when (resolution) {
                is TargetResolution.Found -> {
                    val target = resolution.target
                    if (target.username.isBlank()) return@withContext "La máquina \"${target.name}\" no tiene usuario configurado."
                    val result = PcSsh.exec(target, command, 60_000L)
                    formatRun(result)
                }
                is TargetResolution.NeedChoice ->
                    "Tengo varias máquinas: ${resolution.targets.joinToString { it.name }}. Indica cuál con machine=."
                is TargetResolution.NotFound ->
                    "No existe la máquina \"$machine\"."
                TargetResolution.NoneConfigured ->
                    "No hay máquinas Linux configuradas. Instalaré localmente o en Termux."
            }
        }
    }
}

internal fun humanSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes} B"
    bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/** Nombre de documento seguro: sin separadores, solo caracteres válidos. */
internal fun sanitizeDocName(raw: String, ext: String): String {
    val base = raw.trim()
        .replace('\\', '/')
        .substringAfterLast('/')
        .replace(Regex("[^A-Za-z0-9._\\- ]"), "_")
        .removeSuffix(".$ext")
        .trim()
        .ifBlank { "documento" }
    return "$base.$ext"
}