package com.example.capabilities.config

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Utilidad centralizada de escritura atómica en disco para todos los almacenes JSON de MUR.
 * Escribe primero en un archivo temporal en el mismo directorio, sincroniza el descriptor (`fsync`)
 * y realiza un reemplazo atómico, evitando JSON truncados/corruptos si el sistema cierra la app.
 */
object AtomicFileStore {

    fun writeTextAtomic(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent ?: File("."), ".${target.name}.tmp.${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            val moved = runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                true
            }.getOrDefault(false)
            if (!moved) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }
}
