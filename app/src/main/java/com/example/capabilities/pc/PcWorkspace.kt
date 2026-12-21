package com.example.capabilities.pc

import java.io.File

/** Un archivo o carpeta del disco de MUR, con su ruta relativa al workspace. */
data class PcFileEntry(
    val name: String,
    val relativePath: String,
    val size: Long,
    val isDirectory: Boolean,
    val lastModified: Long,
)

/**
 * El "disco" de MUR (PC): un workspace privado dentro de `filesDir` donde la
 * persona y MUR crean, leen y borran archivos. Toda ruta se resuelve contra la
 * raíz y cualquier intento de escape (`..`, rutas absolutas, symlinks) se
 * rechaza: el disco de MUR no puede tocar el resto del almacenamiento.
 */
class PcWorkspace(rootDir: File) {

    /** Raíz del disco de MUR (se crea si no existe). */
    val root: File = rootDir.also { it.mkdirs() }

    val rootPath: String get() = root.absolutePath

    /**
     * Resuelve [relativePath] dentro del workspace o devuelve null si se sale
     * de la raíz (path traversal, rutas absolutas o escapes vía symlink).
     */
    fun safeChild(relativePath: String): File? {
        val clean = relativePath.trim().replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return root
        if (clean.any { it == '\u0000' }) return null
        if (clean.split('/').any { it == ".." }) return null
        val rootCanon = root.canonicalFile
        val candidate = runCatching { root.resolve(clean).canonicalFile }.getOrNull() ?: return null
        val rootPrefix = rootCanon.path + File.separator
        return when {
            candidate == rootCanon -> candidate
            candidate.path.startsWith(rootPrefix) -> candidate
            else -> null
        }
    }

    /** Listado recursivo (directorios primero, luego alfabético), con tope de entradas. */
    fun listFiles(limit: Int = 300): List<PcFileEntry> {
        val base = root.canonicalFile
        if (!base.isDirectory) return emptyList()
        val out = mutableListOf<PcFileEntry>()
        fun walk(dir: File, prefix: String, depth: Int) {
            if (depth > 6 || out.size >= limit) return
            val children = runCatching { dir.listFiles()?.toList() }.getOrNull().orEmpty()
            children.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .forEach { child ->
                    if (out.size >= limit) return
                    val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                    out += PcFileEntry(
                        name = child.name,
                        relativePath = rel,
                        size = if (child.isDirectory) 0L else child.length(),
                        isDirectory = child.isDirectory,
                        lastModified = child.lastModified(),
                    )
                    if (child.isDirectory) walk(child, rel, depth + 1)
                }
        }
        walk(base, "", 0)
        return out
    }

    /** Lee un archivo de texto; el segundo valor indica si el contenido fue recortado. */
    fun readText(relativePath: String, maxChars: Int = 16_000): Result<Pair<String, Boolean>> {
        val target = safeChild(relativePath) ?: return Result.failure(IllegalArgumentException("Ruta fuera del workspace: $relativePath"))
        if (!target.isFile) return Result.failure(IllegalArgumentException("No existe el archivo: $relativePath"))
        return runCatching {
            val raw = target.readText()
            if (raw.length <= maxChars) raw to false else raw.take(maxChars) to true
        }
    }

    /** Escribe (o sobreescribe) un archivo de texto, creando carpetas padre. */
    fun writeText(relativePath: String, content: String, maxSizeBytes: Long = 512 * 1024): Result<File> {
        val target = safeChild(relativePath) ?: return Result.failure(IllegalArgumentException("Ruta fuera del workspace: $relativePath"))
        if (target.isDirectory) return Result.failure(IllegalArgumentException("$relativePath es una carpeta."))
        val bytes = content.toByteArray(Charsets.UTF_8).size.toLong()
        if (bytes > maxSizeBytes) {
            return Result.failure(IllegalArgumentException("El archivo supera el límite de ${maxSizeBytes / 1024} KB."))
        }
        return runCatching {
            target.parentFile?.mkdirs()
            target.writeText(content)
            target
        }
    }

    /** Borra un archivo o una carpeta completa (siempre dentro del workspace). */
    fun delete(relativePath: String): Result<Unit> {
        val target = safeChild(relativePath) ?: return Result.failure(IllegalArgumentException("Ruta fuera del workspace: $relativePath"))
        if (target == root.canonicalFile) return Result.failure(IllegalArgumentException("No se puede borrar el disco completo."))
        if (!target.exists()) return Result.failure(IllegalArgumentException("No existe: $relativePath"))
        return runCatching {
            target.deleteRecursively()
        }
    }

    fun exists(relativePath: String): Boolean = safeChild(relativePath)?.exists() == true
}