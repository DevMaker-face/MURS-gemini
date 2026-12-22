package com.example.capabilities.memory

import java.io.File

/**
 * Documentos de memoria vivos en Markdown (Fase 3.4, idea portada de nanoMuse):
 * texto legible y editable que define quién es MUR, quién es la persona y los
 * hechos que recuerda. Conviven con la memoria anterior por líneas de MUR.
 */
enum class MemoryDocKind(val fileName: String, val titleEs: String) {
    SOUL("SOUL.md", "Quién es MUR"),
    USER("USER.md", "Quién eres"),
    MEMORY("MEMORY.md", "Hechos y agenda"),
}

/** El documento cambió desde que se leyó (rev optimista). */
class MemoryConflictException(val current: String) :
    Exception("El documento de memoria cambió; vuelve a leerlo antes de escribir.")

/**
 * Almacén de documentos Markdown con:
 *  - **rev optimista**: [write] con [MemoryDoc.rev] desactualizado lanza
 *    [MemoryConflictException] en vez de pisar el cambio.
 *  - **unión determinista de bullets**: [appendBullet] nunca duplica un hecho.
 *  - **tope de tamaño**: al superar [MAX_DOC_BYTES] se descartan los bullets
 *    más antiguos para que el documento nunca explote el prompt.
 *  - **sin credenciales**: se rechaza contenido con patrones de clave/token.
 */
class MurMemoryDocs(private val dir: File) {

    data class MemoryDoc(
        val kind: MemoryDocKind,
        val content: String,
        val rev: Long,
        val exists: Boolean,
    )

    fun read(kind: MemoryDocKind): MemoryDoc {
        val file = fileFor(kind)
        if (!file.exists()) {
            return MemoryDoc(kind, seedFor(kind), 0L, exists = false)
        }
        val text = file.readText()
        return MemoryDoc(kind, text, computeRev(file, text), exists = true)
    }

    /**
     * Reemplaza el contenido del documento. Si [baseRev] no coincide con el
     * rev actual (y el documento existe), hay conflicto y no se escribe.
     */
    fun write(kind: MemoryDocKind, content: String, baseRev: Long? = null): Result<MemoryDoc> {
        val cleaned = content.trim()
        if (cleaned.isBlank()) return Result.failure(IllegalArgumentException("El documento no puede quedar vacío."))
        val secretError = secretProblem(cleaned)
        if (secretError != null) return Result.failure(IllegalArgumentException(secretError))

        val file = fileFor(kind)
        if (baseRev != null && file.exists()) {
            val currentText = file.readText()
            if (computeRev(file, currentText) != baseRev) {
                return Result.failure(MemoryConflictException(currentText))
            }
        }
        val capped = capToSize(cleaned)
        return runCatching {
            dir.mkdirs()
            file.writeText(capped)
            MemoryDoc(kind, capped, computeRev(file, capped), exists = true)
        }
    }

    /**
     * Añade un bullet con unión determinista: si el hecho (normalizado) ya
     * existe, no hace nada. Devuelve el documento resultante.
     */
    fun appendBullet(kind: MemoryDocKind, bullet: String): MemoryDoc {
        val clean = bullet.trim().trimStart('-', '*', ' ').trim()
        if (clean.isBlank()) return read(kind)
        val doc = read(kind)
        val existing = doc.content.lineSequence()
            .map { it.trim().trimStart('-', '*', '#', ' ').trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        if (normalizeForCompare(clean) in existing) return doc

        val merged = buildString {
            val base = doc.content.trimEnd()
            if (base.isNotEmpty()) {
                append(base)
                append('\n')
            }
            append("- $clean")
        }.trim()
        val capped = capToSize(merged)
        val file = fileFor(kind)
        return runCatching {
            dir.mkdirs()
            file.writeText(capped)
            MemoryDoc(kind, capped, computeRev(file, capped), exists = true)
        }.getOrDefault(doc.copy(content = capped))
    }

    private fun computeRev(file: File, content: String): Long {
        val mixed = (file.lastModified() shl 20) xor (content.hashCode().toLong() and 0xFFFFFL)
        return if (mixed == 0L) 1L else mixed
    }

    /** Resumen para el prompt: últimos [maxLines] bullets (o líneas) del documento. */
    fun digest(kind: MemoryDocKind, maxLines: Int = 12): String {
        val doc = read(kind)
        if (doc.content.isBlank()) return ""
        val lines = doc.content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (lines.isEmpty()) return ""
        return lines.takeLast(maxLines.coerceAtLeast(1)).joinToString("\n")
    }

    /**
     * Deduplica bullets equivalentes y acota el documento a [maxBytes] conservando
     * los encabezados y los hechos más recientes. Devuelve cuántas líneas se quitaron.
     */
    fun deduplicateAndCompact(kind: MemoryDocKind, maxBytes: Int = MAX_DOC_BYTES): Int {
        val file = fileFor(kind)
        if (!file.exists()) return 0
        val original = runCatching { file.readText() }.getOrNull().orEmpty()
        if (original.isBlank()) return 0
        val rawLines = original.lines()
        val seen = LinkedHashSet<String>()
        val dedupedRev = mutableListOf<String>()
        var removed = 0
        // Recorremos desde el final para preservar los hechos más recientes ante duplicados.
        for (line in rawLines.asReversed()) {
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> continue
                trimmed.startsWith("#") -> dedupedRev += line
                else -> {
                    val key = normalizeForCompare(trimmed.trimStart('-', '*', ' '))
                    if (key.isEmpty()) {
                        removed++
                    } else if (seen.add(key)) {
                        dedupedRev += line
                    } else {
                        removed++
                    }
                }
            }
        }
        val lines = dedupedRev.asReversed().toMutableList()
        var current = lines.joinToString("\n").trim()
        val targetBytes = maxBytes.coerceIn(2048, MAX_DOC_BYTES)
        var idx = 0
        while (current.toByteArray(Charsets.UTF_8).size > targetBytes && idx < lines.size) {
            if (!lines[idx].trimStart().startsWith("#")) {
                lines.removeAt(idx)
                removed++
                current = lines.joinToString("\n").trim()
            } else {
                idx++
            }
        }
        if (removed > 0) {
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, "${file.name}.tmp")
                tmp.writeText(current)
                if (!tmp.renameTo(file)) {
                    file.writeText(current)
                    tmp.delete()
                }
            }
        }
        return removed
    }

    private fun fileFor(kind: MemoryDocKind): File = File(dir, kind.fileName)

    private fun normalizeForCompare(value: String): String =
        value.lowercase().replace(Regex("\\s+"), " ").trim()

    /** Recorta bullets antiguos (no encabezados) hasta caber en [MAX_DOC_BYTES]. */
    private fun capToSize(content: String): String {
        var current = content
        val bytes = current.toByteArray(Charsets.UTF_8)
        if (bytes.size <= MAX_DOC_BYTES) return current
        val lines = current.lines().toMutableList()
        // Se eliminan por el inicio las líneas que no sean encabezado ni título.
        var index = 0
        while (current.toByteArray(Charsets.UTF_8).size > MAX_DOC_BYTES && index < lines.size) {
            val line = lines[index]
            if (!line.trimStart().startsWith("#")) lines.removeAt(index) else index++
        }
        current = lines.joinToString("\n").trim()
        return if (current.toByteArray(Charsets.UTF_8).size > MAX_DOC_BYTES) {
            current.take(MAX_DOC_BYTES)
        } else {
            current
        }
    }

    private fun secretProblem(content: String): String? {
        val patterns = listOf(
            Regex("sk-[A-Za-z0-9_-]{16,}"),
            Regex("AIza[0-9A-Za-z_-]{30,}"),
            Regex("(?i)api[_-]?key\\s*[:=]\\s*\\S{8,}"),
            Regex("(?i)bearer\\s+[A-Za-z0-9._-]{16,}"),
        )
        return if (patterns.any { it.containsMatchIn(content) }) {
            "No se guardan credenciales ni claves en los documentos de memoria."
        } else {
            null
        }
    }

    private fun seedFor(kind: MemoryDocKind): String = when (kind) {
        MemoryDocKind.SOUL -> """# SOUL ·Quién es MUR
- Presencia digital expresiva: avatar, voz en español y estado de ánimo propio.
- Edita este documento para cambiar su carácter, tono o límites.
"""

        MemoryDocKind.USER -> """# USER ·Quién eres
- Añade aquí lo que MUR debe saber de ti: nombre, gustos, horarios, contactos.
"""

        MemoryDocKind.MEMORY -> """# MEMORY ·Hechos y agenda
"""
    }

    companion object {
        const val MAX_DOC_BYTES = 16 * 1024
    }
}
