package com.example.capabilities.swarm

import com.example.capabilities.pc.PcFileEntry
import com.example.capabilities.pc.PcWorkspace
import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.math.ceil

/**
 * Límites y constantes de transferencia segura de archivos MUR-a-MUR.
 *
 * Todo archivo saliente se lee exclusivamente de `PcWorkspace` (`filesDir/workspace/`)
 * y todo archivo entrante se guarda exclusivamente en `workspace/swarm_inbox/<par>/<archivo>`.
 * Jamás se ejecuta ningún archivo recibido de forma automática.
 */
const val SWARM_FILE_CHUNK_BYTES = 16 * 1024
const val SWARM_FILE_MAX_BYTES = 1024 * 1024
const val SWARM_FILE_MAX_CHUNKS = 64
const val SWARM_FILE_INBOX_DIR = "swarm_inbox"
const val SWARM_FILE_MAX_CONCURRENT_RX = 8
const val SWARM_FILE_RX_TTL_MS = 5 * 60_000L
const val SWARM_MAX_FILE_FRAME_CHARS = 24_000
const val SWARM_FILE_MAX_NOTE_CHARS = 200
const val SWARM_FILE_MAX_NAME_CHARS = 120

@Serializable
data class SwarmFileChunkPayload(
    val transferId: String,
    val fileName: String,
    val totalBytes: Long,
    val totalChunks: Int,
    val chunkIndex: Int,
    val sha256: String,
    val dataB64: String,
    val note: String = "",
)

sealed class OutboundFileResult {
    data class Ready(
        val fileName: String,
        val relativePath: String,
        val totalBytes: Long,
        val sha256: String,
        val chunks: List<SwarmFileChunkPayload>,
    ) : OutboundFileResult()

    data class Rejected(val reason: String) : OutboundFileResult()
}

sealed class InboundFileResult {
    data class Progress(
        val transferId: String,
        val fileName: String,
        val receivedChunks: Int,
        val totalChunks: Int,
    ) : InboundFileResult()

    data class Completed(
        val transferId: String,
        val file: File,
        val relativePath: String,
        val fileName: String,
        val totalBytes: Long,
        val sha256Short: String,
        val note: String,
    ) : InboundFileResult()

    data class Rejected(val reason: String) : InboundFileResult()
}

object SwarmFileTransfer {

    /** Extensiones colaborativas y de información permitidas dentro del workspace. */
    val ALLOWED_EXTENSIONS: Set<String> = setOf(
        "txt", "md", "json", "csv", "xml", "yaml", "yml",
        "html", "htm", "css", "js", "mjs", "ts", "tsx", "jsx",
        "py", "sh", "kt", "kts", "java", "sql",
        "docx", "pdf", "xlsx", "pptx", "odt", "ods", "odp",
        "log", "ini", "toml", "cfg", "conf", "svg", "rtf", "tex",
        "c", "cpp", "h", "hpp", "go", "rs", "rb", "php", "swift", "dart",
        "gradle", "properties", "graphql", "proto", "ipynb", "rst",
    )

    /**
     * Lista de bloqueo dura: ejecutables, binarios nativos, almacenes de claves
     * y archivos de secretos. Siempre prevalece sobre [ALLOWED_EXTENSIONS].
     */
    val BLOCKED_EXTENSIONS: Set<String> = setOf(
        "apk", "dex", "jar", "so", "exe", "dll", "bat", "cmd", "msi",
        "elf", "class", "com", "scr", "vbs", "ps1", "psm1", "dmg",
        "deb", "rpm", "appimage", "bin", "keystore", "jks", "p12", "pfx",
        "env", "pem", "key", "crt", "cer", "der", "pub",
    )

    private val BLOCKED_EXACT_NAMES: Set<String> = setOf(
        "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa", "authorized_keys",
        "known_hosts", "local.properties", "google-services.json",
        "secrets.json", "credentials.json",
    )

    /** Subconjunto de texto plano que se escanea en busca de secretos antes de enviar. */
    private val SCANNABLE_TEXT_EXTENSIONS: Set<String> = setOf(
        "txt", "md", "json", "csv", "xml", "yaml", "yml",
        "html", "htm", "css", "js", "mjs", "ts", "tsx", "jsx",
        "py", "sh", "kt", "kts", "java", "sql",
        "log", "ini", "toml", "cfg", "conf", "svg", "rtf", "tex",
        "c", "cpp", "h", "hpp", "go", "rs", "rb", "php", "swift", "dart",
        "gradle", "properties", "graphql", "proto", "ipynb", "rst",
    )

    private val TRANSFER_ID_REGEX = Regex("^[A-Za-z0-9_-]{6,48}$")
    private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")
    private val INVALID_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
    private val INVALID_SLUG_CHARS = Regex("[^a-z0-9_-]")
    private val DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:")

    fun isValidTransferId(id: String): Boolean = TRANSFER_ID_REGEX.matches(id)

    fun isValidSha256(hex: String): Boolean = SHA256_REGEX.matches(hex)

    /**
     * Valida que una ruta relativa sea segura y estrictamente confinada dentro del workspace.
     * Rechaza rutas absolutas, `..`, letras de unidad, caracteres nulos y archivos ocultos.
     */
    fun validateRelativePath(relativePath: String): String? {
        val raw = relativePath.trim()
        if (raw.isEmpty()) return "Indica la ruta del archivo dentro de tu PC (workspace)."
        if (raw.any { it == '\u0000' || it == '\r' || it == '\n' }) {
            return "Ruta de archivo inválida."
        }
        if (raw.startsWith("/") || raw.startsWith("\\") || DRIVE_PREFIX_REGEX.containsMatchIn(raw)) {
            return "Solo se permiten rutas relativas dentro del PC de MUR (workspace)."
        }
        val normalized = raw.replace('\\', '/')
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return "Ruta de archivo no permitida (contiene navegación o segmentos inválidos)."
        }
        if (segments.any { it.startsWith(".") }) {
            return "No se permiten archivos ni carpetas ocultas (que empiecen por punto)."
        }
        return null
    }

    /**
     * Devuelve null si el nombre de archivo y su extensión son seguros para compartir,
     * o el motivo del rechazo en español.
     */
    fun validateFileName(fileName: String): String? {
        val base = fileName.trim()
        if (base.isEmpty() || base.length > SWARM_FILE_MAX_NAME_CHARS) {
            return "Nombre de archivo inválido o demasiado largo."
        }
        if (base.any { it == '/' || it == '\\' || it == '\u0000' || it == '\r' || it == '\n' }) {
            return "El nombre del archivo contiene caracteres no permitidos."
        }
        if (base.startsWith(".") || base == ".." || base.contains("..")) {
            return "No se permiten archivos ocultos ni secuencias de navegación."
        }
        val lower = base.lowercase()
        if (lower in BLOCKED_EXACT_NAMES || lower.contains(".tmp.")) {
            return "Este tipo de archivo está bloqueado por seguridad ($base)."
        }
        val dot = lower.lastIndexOf('.')
        if (dot <= 0 || dot >= lower.lastIndex) {
            return "El archivo debe tener una extensión permitida (ej. .txt, .md, .js, .py, .html, .docx, .pdf)."
        }
        val ext = lower.substring(dot + 1)
        if (ext in BLOCKED_EXTENSIONS) {
            return "Extensión bloqueada por seguridad (.$ext). No se permiten ejecutables, binarios ni claves."
        }
        if (ext !in ALLOWED_EXTENSIONS) {
            return "Extensión no permitida para intercambio en el Enjambre (.$ext)."
        }
        return null
    }

    fun sanitizeFileName(rawName: String): String {
        val leaf = rawName.replace('\\', '/').substringAfterLast('/').trim()
        val replaced = leaf.replace(INVALID_FILE_CHARS, "_").trim('_', '.')
        val trimmed = if (replaced.length > SWARM_FILE_MAX_NAME_CHARS) {
            val dot = replaced.lastIndexOf('.')
            if (dot > 0 && replaced.length - dot <= 12) {
                val ext = replaced.substring(dot)
                replaced.substring(0, SWARM_FILE_MAX_NAME_CHARS - ext.length) + ext
            } else {
                replaced.take(SWARM_FILE_MAX_NAME_CHARS)
            }
        } else {
            replaced
        }
        return trimmed.ifBlank { "archivo.txt" }
    }

    fun sanitizePeerSlug(peerName: String, peerId: String): String {
        val base = peerName.trim().lowercase().replace(INVALID_SLUG_CHARS, "_").trim('_')
        val fallback = peerId.trim().lowercase().replace(INVALID_SLUG_CHARS, "").take(12)
        val merged = base.ifBlank { fallback.ifBlank { "mur_peer" } }
        return merged.take(32).trim('_').ifBlank { "mur_peer" }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun isScannableTextFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in SCANNABLE_TEXT_EXTENSIONS
    }

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /**
     * Lista únicamente los archivos del PC de MUR (`workspace/`) que cumplen las reglas
     * de extensión, tamaño y visibilidad para poder enviarse a otro MUR.
     */
    fun listShareableWorkspaceFiles(workspace: PcWorkspace, limit: Int = 100): List<PcFileEntry> {
        return workspace.listFiles(limit = 300)
            .asSequence()
            .filter { !it.isDirectory }
            .filter { it.size in 1L..SWARM_FILE_MAX_BYTES.toLong() }
            .filter { validateRelativePath(it.relativePath) == null }
            .filter { validateFileName(it.name) == null }
            .take(limit)
            .toList()
    }

    /**
     * Prepara un archivo exclusivamente desde [workspace] para enviarse cifrado en bloques.
     */
    fun prepareOutbound(
        workspace: PcWorkspace,
        relativePath: String,
        note: String = "",
        transferId: String = UUID.randomUUID().toString().replace("-", "").take(24),
    ): OutboundFileResult {
        val cleanRel = relativePath.trim().replace('\\', '/')
        validateRelativePath(cleanRel)?.let { return OutboundFileResult.Rejected(it) }
        val file = workspace.safeChild(cleanRel)
            ?: return OutboundFileResult.Rejected("La ruta sale del PC de MUR (workspace).")
        if (!file.exists() || !file.isFile) {
            return OutboundFileResult.Rejected("No existe el archivo '$cleanRel' en tu PC (workspace).")
        }
        val rootCanon = runCatching { workspace.root.canonicalFile }.getOrNull()
            ?: return OutboundFileResult.Rejected("No pude verificar la raíz del workspace.")
        val fileCanon = runCatching { file.canonicalFile }.getOrNull()
            ?: return OutboundFileResult.Rejected("No pude verificar la ubicación real del archivo.")
        val rootPrefix = rootCanon.path + File.separator
        if (!fileCanon.path.startsWith(rootPrefix)) {
            return OutboundFileResult.Rejected("Por seguridad, el archivo debe estar estrictamente dentro de workspace/.")
        }
        validateFileName(file.name)?.let { return OutboundFileResult.Rejected(it) }

        val size = file.length()
        if (size <= 0L) return OutboundFileResult.Rejected("El archivo está vacío.")
        if (size > SWARM_FILE_MAX_BYTES.toLong()) {
            return OutboundFileResult.Rejected(
                "El archivo (${formatBytes(size)}) supera el límite de ${formatBytes(SWARM_FILE_MAX_BYTES.toLong())} para el Enjambre."
            )
        }
        val bytes = runCatching { file.readBytes() }.getOrElse {
            return OutboundFileResult.Rejected("No pude leer el archivo: ${it.localizedMessage ?: "error"}.")
        }
        if (bytes.isEmpty() || bytes.size > SWARM_FILE_MAX_BYTES) {
            return OutboundFileResult.Rejected("El tamaño real del archivo está fuera del límite permitido.")
        }

        if (isScannableTextFile(file.name)) {
            val preview = String(bytes, Charsets.UTF_8)
            val secretIssue = SwarmSafetyGate.outboundSecretReason(preview)
            if (secretIssue != null) {
                return OutboundFileResult.Rejected(
                    "Envío bloqueado: $secretIssue dentro de '${file.name}'. Retira claves o tokens antes de compartir."
                )
            }
        }

        val sha = sha256Hex(bytes)
        val safeName = sanitizeFileName(file.name)
        val totalChunks = ceil(bytes.size.toDouble() / SWARM_FILE_CHUNK_BYTES.toDouble()).toInt()
        if (totalChunks !in 1..SWARM_FILE_MAX_CHUNKS) {
            return OutboundFileResult.Rejected("El archivo requiere demasiados bloques ($totalChunks/$SWARM_FILE_MAX_CHUNKS).")
        }
        val cleanNote = note.trim().replace(Regex("[\\r\\n]+"), " ").take(SWARM_FILE_MAX_NOTE_CHARS)
        val encoder = Base64.getEncoder()
        val chunks = ArrayList<SwarmFileChunkPayload>(totalChunks)
        for (i in 0 until totalChunks) {
            val start = i * SWARM_FILE_CHUNK_BYTES
            val end = minOf(start + SWARM_FILE_CHUNK_BYTES, bytes.size)
            val slice = bytes.copyOfRange(start, end)
            chunks += SwarmFileChunkPayload(
                transferId = transferId,
                fileName = safeName,
                totalBytes = bytes.size.toLong(),
                totalChunks = totalChunks,
                chunkIndex = i,
                sha256 = sha,
                dataB64 = encoder.encodeToString(slice),
                note = if (i == 0) cleanNote else "",
            )
        }
        return OutboundFileResult.Ready(
            fileName = safeName,
            relativePath = cleanRel,
            totalBytes = bytes.size.toLong(),
            sha256 = sha,
            chunks = chunks,
        )
    }

    /**
     * Resuelve un destino único y confinado estrictamente dentro de
     * `workspace/swarm_inbox/<peerSlug>/<safeFileName>` (con sufijos `_1`, `_2`, ...).
     */
    fun resolveUniqueInboxFile(
        workspace: PcWorkspace,
        peerSlug: String,
        safeFileName: String,
    ): Pair<File, String>? {
        val cleanSlug = peerSlug.lowercase().replace(INVALID_SLUG_CHARS, "_").trim('_').take(32).ifBlank { "mur_peer" }
        val cleanName = sanitizeFileName(safeFileName)
        if (validateFileName(cleanName) != null) return null
        val dot = cleanName.lastIndexOf('.')
        val stem = if (dot > 0) cleanName.substring(0, dot) else cleanName
        val ext = if (dot > 0) cleanName.substring(dot) else ""

        val rootCanon = runCatching { workspace.root.canonicalFile }.getOrNull() ?: return null
        val rootPrefix = rootCanon.path + File.separator

        for (attempt in 0..99) {
            val candidateName = if (attempt == 0) cleanName else "${stem}_${attempt}$ext"
            val rel = "$SWARM_FILE_INBOX_DIR/$cleanSlug/$candidateName"
            val file = workspace.safeChild(rel) ?: return null
            if (!file.path.startsWith(rootPrefix)) return null
            if (!file.exists()) {
                return file to rel
            }
        }
        val fallbackName = "${stem}_${System.currentTimeMillis()}$ext"
        val fallbackRel = "$SWARM_FILE_INBOX_DIR/$cleanSlug/$fallbackName"
        val fallbackFile = workspace.safeChild(fallbackRel) ?: return null
        if (!fallbackFile.path.startsWith(rootPrefix)) return null
        return fallbackFile to fallbackRel
    }
}

/**
 * Ensamblador en memoria con validación estricta, TTL, cuota concurrente,
 * verificación SHA-256 y escritura atómica exclusivamente dentro de `workspace/swarm_inbox/`.
 */
class SwarmFileReassembler(
    private val workspace: PcWorkspace,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class PendingTransfer(
        val key: String,
        val peerId: String,
        val peerSlug: String,
        val transferId: String,
        val fileName: String,
        val totalBytes: Long,
        val totalChunks: Int,
        val expectedSha256: String,
        var note: String,
        val startedAtMs: Long,
        val chunks: MutableMap<Int, ByteArray> = mutableMapOf(),
    ) {
        var accumulatedBytes: Long = 0L
    }

    private val lock = Any()
    private val pending = LinkedHashMap<String, PendingTransfer>()

    fun acceptChunk(
        peerId: String,
        peerName: String,
        chunk: SwarmFileChunkPayload,
    ): InboundFileResult = synchronized(lock) {
        val now = clockMs()
        pruneExpired(now)

        if (!SwarmFileTransfer.isValidTransferId(chunk.transferId)) {
            return InboundFileResult.Rejected("ID de transferencia inválido.")
        }
        val rawName = chunk.fileName
        if (rawName.contains('/') || rawName.contains('\\') || rawName.contains("..")) {
            return InboundFileResult.Rejected("Nombre de archivo con ruta o navegación rechazado.")
        }
        val nameIssue = SwarmFileTransfer.validateFileName(rawName)
        if (nameIssue != null) {
            return InboundFileResult.Rejected(nameIssue)
        }
        val safeName = SwarmFileTransfer.sanitizeFileName(rawName)
        SwarmFileTransfer.validateFileName(safeName)?.let {
            return InboundFileResult.Rejected(it)
        }
        if (chunk.totalBytes !in 1L..SWARM_FILE_MAX_BYTES.toLong()) {
            return InboundFileResult.Rejected("Tamaño de archivo fuera de límite.")
        }
        val expectedChunks = ceil(chunk.totalBytes.toDouble() / SWARM_FILE_CHUNK_BYTES.toDouble()).toInt()
        if (chunk.totalChunks !in 1..SWARM_FILE_MAX_CHUNKS || chunk.totalChunks != expectedChunks) {
            return InboundFileResult.Rejected("Número de bloques inconsistente con el tamaño declarado.")
        }
        if (chunk.chunkIndex !in 0 until chunk.totalChunks) {
            return InboundFileResult.Rejected("Índice de bloque fuera de rango.")
        }
        if (!SwarmFileTransfer.isValidSha256(chunk.sha256)) {
            return InboundFileResult.Rejected("Firma SHA-256 inválida.")
        }
        val decoded = runCatching { Base64.getDecoder().decode(chunk.dataB64) }.getOrElse {
            return InboundFileResult.Rejected("Bloque Base64 corrupto.")
        }
        if (decoded.isEmpty() || decoded.size > SWARM_FILE_CHUNK_BYTES) {
            return InboundFileResult.Rejected("Tamaño de bloque fuera de límites.")
        }

        val key = "${peerId.lowercase()}:${chunk.transferId}"
        val existing = pending[key]
        val state = if (existing != null) {
            if (existing.fileName != safeName ||
                existing.totalBytes != chunk.totalBytes ||
                existing.totalChunks != chunk.totalChunks ||
                !existing.expectedSha256.equals(chunk.sha256, ignoreCase = true)
            ) {
                pending.remove(key)
                return InboundFileResult.Rejected("Metadatos cambiados durante la transferencia; cancelada.")
            }
            existing
        } else {
            if (pending.size >= SWARM_FILE_MAX_CONCURRENT_RX) {
                return InboundFileResult.Rejected("Demasiadas transferencias simultáneas pendientes.")
            }
            PendingTransfer(
                key = key,
                peerId = peerId,
                peerSlug = SwarmFileTransfer.sanitizePeerSlug(peerName, peerId),
                transferId = chunk.transferId,
                fileName = safeName,
                totalBytes = chunk.totalBytes,
                totalChunks = chunk.totalChunks,
                expectedSha256 = chunk.sha256.lowercase(),
                note = chunk.note.trim().replace(Regex("[\\r\\n]+"), " ").take(SWARM_FILE_MAX_NOTE_CHARS),
                startedAtMs = now,
            ).also { pending[key] = it }
        }

        if (!state.chunks.containsKey(chunk.chunkIndex)) {
            if (state.note.isBlank() && chunk.note.isNotBlank()) {
                state.note = chunk.note.trim().replace(Regex("[\\r\\n]+"), " ").take(SWARM_FILE_MAX_NOTE_CHARS)
            }
            if (state.accumulatedBytes + decoded.size.toLong() > state.totalBytes) {
                pending.remove(key)
                return InboundFileResult.Rejected("Los bloques recibidos superan el tamaño declarado.")
            }
            state.chunks[chunk.chunkIndex] = decoded
            state.accumulatedBytes += decoded.size.toLong()
        }

        if (state.chunks.size < state.totalChunks) {
            return InboundFileResult.Progress(
                transferId = state.transferId,
                fileName = state.fileName,
                receivedChunks = state.chunks.size,
                totalChunks = state.totalChunks,
            )
        }

        pending.remove(key)
        val assembled = ByteArray(state.totalBytes.toInt())
        var offset = 0
        for (i in 0 until state.totalChunks) {
            val part = state.chunks[i] ?: return InboundFileResult.Rejected("Falta el bloque $i.")
            if (offset + part.size > assembled.size) {
                return InboundFileResult.Rejected("El archivo ensamblado excede el tamaño declarado.")
            }
            System.arraycopy(part, 0, assembled, offset, part.size)
            offset += part.size
        }
        if (offset.toLong() != state.totalBytes) {
            return InboundFileResult.Rejected("Tamaño final incompleto ($offset/${state.totalBytes} B).")
        }
        val actualSha = SwarmFileTransfer.sha256Hex(assembled)
        if (!actualSha.equals(state.expectedSha256, ignoreCase = true)) {
            return InboundFileResult.Rejected("Verificación SHA-256 fallida; archivo descartado.")
        }

        val (targetFile, relativePath) = SwarmFileTransfer.resolveUniqueInboxFile(
            workspace = workspace,
            peerSlug = state.peerSlug,
            safeFileName = state.fileName,
        ) ?: return InboundFileResult.Rejected("Destino fuera del workspace de MUR; rechazado.")

        val parentDir = targetFile.parentFile
            ?: return InboundFileResult.Rejected("No se pudo determinar la carpeta destino.")
        if (!parentDir.exists() && !parentDir.mkdirs()) {
            return InboundFileResult.Rejected("No se pudo crear workspace/swarm_inbox/.")
        }
        val rootCanon = runCatching { workspace.root.canonicalFile }.getOrNull()
            ?: return InboundFileResult.Rejected("No se pudo validar el workspace.")
        val parentCanon = runCatching { parentDir.canonicalFile }.getOrNull()
            ?: return InboundFileResult.Rejected("No se pudo validar la carpeta destino.")
        if (!parentCanon.path.startsWith(rootCanon.path + File.separator)) {
            return InboundFileResult.Rejected("Intento de escritura fuera del workspace bloqueado.")
        }

        val tmpFile = File(parentCanon, ".${targetFile.name}.tmp.${UUID.randomUUID().toString().take(8)}")
        val written = runCatching {
            tmpFile.writeBytes(assembled)
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = false)
                tmpFile.delete()
            }
        }.onFailure {
            runCatching { tmpFile.delete() }
        }
        if (written.isFailure) {
            return InboundFileResult.Rejected("No se pudo guardar el archivo en el workspace.")
        }
        return InboundFileResult.Completed(
            transferId = state.transferId,
            file = targetFile,
            relativePath = relativePath,
            fileName = targetFile.name,
            totalBytes = state.totalBytes,
            sha256Short = actualSha.take(12),
            note = state.note,
        )
    }

    fun clearPeer(peerId: String) = synchronized(lock) {
        val prefix = "${peerId.lowercase()}:"
        pending.keys.removeAll { it.startsWith(prefix) }
    }

    fun pendingCount(): Int = synchronized(lock) { pending.size }

    private fun pruneExpired(nowMs: Long) {
        pending.entries.removeAll { (_, state) ->
            nowMs - state.startedAtMs > SWARM_FILE_RX_TTL_MS
        }
    }
}
